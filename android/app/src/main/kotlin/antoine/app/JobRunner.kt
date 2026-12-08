package antoine.app

import antoine.core.DownloadEvent
import antoine.core.Failure
import antoine.core.FailureException
import antoine.core.FileStore
import antoine.core.MediaSource
import antoine.core.SavedFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * Runs one job from start to end (docs/ANDROID-PLAN.md §3.6): the space check, the download into the job's own
 * work folder, the stall watchdog, then saving each file. No Android here, so the tests run it on the JVM.
 *
 * A job's work folder is `workRoot/<job id>`. A failed job keeps it, so Retry resumes from the `.part` file and
 * finds the finished files of a playlist again; a done or cancelled job deletes it.
 */
class JobRunner(
    private val jobs: JobRepository,
    private val source: MediaSource,
    private val store: FileStore,
    private val workRoot: File,
    private val freeBytes: (File) -> Long = File::getUsableSpace,
    /** yt-dlp sends progress several times a second while it downloads; this long without an event is a stall. */
    private val stallLimit: Duration = 2.minutes,
) {
    /**
     * Returns when the job is Done, Failed or Cancelled. The job stops early when it leaves Running: the user
     * cancelled it, or Android's time limit failed it. Throws only when the caller is cancelled, and then the job
     * is Failed(Interrupted), so Retry can run it again.
     */
    suspend fun run(job: Job) {
        if (!jobs.start(job.id)) return
        val dir = File(workRoot, job.id)
        val end = try {
            val files = download(job, dir)
            // yt-dlp can succeed with nothing to download, such as playlist items past the end
            if (files.isEmpty()) throw FailureException(Failure.Tool(""))
            // a cancel from here on would leave saved files under a job that says otherwise
            withContext(NonCancellable) {
                val saved = files.map { save(job, it) }
                dir.deleteRecursively()
                jobs.finish(job.id, JobState.Done(saved))
            }
            return
        } catch (e: FailureException) {
            JobState.Failed(e.failure)
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) {
                // our caller stopped (the service went away): a job left Running would never run again
                jobs.finish(job.id, JobState.Failed(Failure.Interrupted))
                throw e
            }
            // the job left Running: a cancel leaves no files; a time limit keeps them for Retry
            if (jobs.get(job.id)?.state is JobState.Cancelled) dir.deleteRecursively()
            return
        } catch (e: Exception) {
            // MediaStore or the file system failed while saving; the job fails instead of the whole app
            JobState.Failed(Failure.Tool(e.message.orEmpty()))
        }
        jobs.finish(job.id, end)
    }

    /** The finished files, still in [dir]. */
    private suspend fun download(job: Job, dir: File): List<String> = coroutineScope {
        dir.mkdirs()
        // a merge briefly holds both parts and the result
        val need = job.request.choice.approxBytes
        if (need != null && freeBytes(dir) < 2 * need) throw FailureException(Failure.NoSpace)

        val files = mutableListOf<String>()
        // System.nanoTime() of the last event; 0 while a postprocessor runs
        val last = AtomicLong(System.nanoTime())
        val work = async {
            val watchdog = launch {
                while (true) {
                    delay(stallLimit / 4)
                    val at = last.get()
                    if (at != 0L && System.nanoTime() - at > stallLimit.inWholeNanoseconds) {
                        throw FailureException(Failure.Stalled(stallLimit.inWholeSeconds.toInt()))
                    }
                }
            }
            try {
                source.download(job.request, dir.path, cookies = null).collect { event ->
                    // a postprocessor (an mp3 encode, a merge) says nothing until it ends, however long it takes
                    last.set(if (event is DownloadEvent.Processing) 0L else System.nanoTime())
                    when (event) {
                        is DownloadEvent.Progress -> jobs.progress(job.id) {
                            JobState.Running(event.downloadedBytes, event.totalBytes, event.bytesPerSecond, event.item, event.items)
                        }
                        is DownloadEvent.Processing -> jobs.progress(job.id) { it.copy(step = event.step) }
                        is DownloadEvent.File -> files += event.path
                        is DownloadEvent.Warning -> Unit
                    }
                }
            } finally {
                watchdog.cancel()
            }
        }
        val watch = launch {
            jobs.jobs.first { list -> list.find { it.id == job.id }?.state !is JobState.Running }
            work.cancel()
        }
        try {
            work.await()
        } finally {
            watch.cancel()
        }
        files
    }

    /** A file a retried playlist reports again is not saved twice. */
    private suspend fun save(job: Job, path: String): SavedFile {
        val name = File(path).name
        jobs.get(job.id)?.saved?.get(name)?.let { return it }
        return store.save(path, job.request.choice.kind).also { jobs.saved(job.id, name, it) }
    }

    /**
     * Deletes what no job owns and nothing touched for a day: work folders of jobs no longer listed, and probe
     * info files no job names. The day keeps it clear of a job submitted while it runs. Call it off the main thread.
     */
    fun sweep(infoDir: File) {
        val listed = jobs.jobs.value
        val ids = listed.map { it.id }.toSet()
        val dayAgo = System.currentTimeMillis() - 24.hours.inWholeMilliseconds
        workRoot.listFiles()?.filter { it.name !in ids && it.lastModified() < dayAgo }?.forEach { it.deleteRecursively() }
        val named = listed.mapNotNull { it.request.infoJsonPath }.toSet()
        infoDir.listFiles()?.filter { it.path !in named && it.lastModified() < dayAgo }?.forEach { it.delete() }
    }
}
