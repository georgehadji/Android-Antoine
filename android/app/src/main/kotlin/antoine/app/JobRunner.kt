package antoine.app

import antoine.core.DownloadEvent
import antoine.core.Failure
import antoine.core.FailureException
import antoine.core.FileStore
import antoine.core.MediaSource
import antoine.core.SavedFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Runs one job from start to end (docs/ANDROID-PLAN.md §3.6): the space check, the download into the job's own
 * work folder, the stall watchdog, then saving each file. No Android here, so the tests run it on the JVM.
 *
 * A job's work folder is `workRoot/<job id>`. A failed job keeps it, so Retry resumes from the `.part` file and
 * finds the finished files of a playlist again. A done job deletes it. A cancelled one does too, but only after
 * [undoTime], so Undo resumes as Retry does.
 */
class JobRunner(
    private val jobs: JobRepository,
    private val source: MediaSource,
    private val store: FileStore,
    private val workRoot: File,
    private val freeBytes: (File) -> Long = File::getUsableSpace,
    /** yt-dlp sends progress several times a second while it downloads; this long without an event is a stall. */
    private val stallLimit: Duration = 2.minutes,
    private val connection: StateFlow<Connection> = MutableStateFlow(Connection.Unmetered),
    private val mobileData: StateFlow<MobileData> = MutableStateFlow(MobileData.Always),
    /** The signed-in cookies file's path, read at each attempt; null when signed out. */
    private val cookies: () -> String? = { null },
    /** Longer than the screen offers Undo (10 s). */
    private val undoTime: Duration = UNDO_TIME,
) {
    /** Outlives the service, which stops when nothing is left to run. */
    private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Returns when the job is Done, Failed or Cancelled. The job stops early when it leaves Running: the user
     * cancelled it, or Android's time limit failed it. Throws only when the caller is cancelled, and then the job
     * is Failed(Interrupted), so Retry can run it again.
     */
    @Suppress("TooGenericExceptionCaught") // a failed save fails its job, not the app
    suspend fun run(job: Job) {
        if (!jobs.start(job.id)) return
        val dir = File(workRoot, job.id)
        val end = try {
            val (files, warning) = untilDone(job, dir)
            // yt-dlp can succeed with nothing to download, such as playlist items past the end
            if (files.isEmpty()) throw FailureException(Failure.Tool(""))
            // a cancel from here on would leave saved files under a job that says otherwise
            withContext(NonCancellable) {
                val saved = files.map { save(job, it) }
                dir.deleteRecursively()
                jobs.finish(job.id, JobState.Done(saved, warning))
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
            // the job left Running: a cancel leaves no files, once Undo is over; a time limit keeps them for Retry
            val left = jobs.get(job.id)
            cleanup.launch {
                delay(undoTime)
                // cancelled again after an Undo, the job has a newer Undo running, and a cleanup of its own
                val now = jobs.get(job.id)
                if (now?.state is JobState.Cancelled && now.since == left?.since) dir.deleteRecursively()
            }
            return
        } catch (e: Exception) {
            // MediaStore or the file system failed while saving; the job fails instead of the whole app
            JobState.Failed(Failure.Tool(e.message.orEmpty()))
        }
        jobs.finish(job.id, end)
    }

    /** The finished files, still in the work folder, and why a playlist's other videos failed. */
    private data class Downloaded(val files: List<String>, val warning: Failure?)

    /** Stops when the job leaves Running. */
    private suspend fun untilDone(job: Job, dir: File): Downloaded = coroutineScope {
        val work = async { attempts(job, dir) }
        val watch = launch {
            jobs.jobs.first { list -> list.find { it.id == job.id }?.state !is JobState.Running }
            work.cancel()
        }
        try {
            work.await()
        } finally {
            watch.cancel()
        }
    }

    /**
     * Downloads once the network allows it, and again from the `.part` file after a network loss: yt-dlp's own
     * retries give up within seconds when there is no network at all.
     */
    private suspend fun attempts(job: Job, dir: File): Downloaded {
        while (true) {
            // the job shows why it waits; null once it can go
            waiting(job.id).first { why -> jobs.progress(job.id) { it.copy(waiting = why) }; why == null }
            val lost = AtomicBoolean(false)
            try {
                return download(job, dir, lost)
            } catch (ignored: OnlyMobileData) {
                // wait for Wi-Fi, a change of setting, or the user's OK
            } catch (e: FailureException) {
                if (!offline(e.failure, lost)) throw e
            }
        }
    }

    /** Whether a download failed for want of a network, and not at the site. */
    private fun offline(failure: Failure, lost: AtomicBoolean) =
        failure is Failure.Network && (lost.get() || connection.value == Connection.None)

    /** Why the job can't download now, or null. */
    private fun waiting(id: String): Flow<Waiting?> = combine(connection, mobileData, jobs.jobs) { net, mode, list ->
        val job = list.find { it.id == id }
        when {
            net == Connection.None -> Waiting.Network
            net == Connection.Metered && job != null && !mode.allows(job) -> Waiting.Wifi
            else -> null
        }
    }.distinctUntilChanged()

    /** [lost] is set if the network went away meanwhile. */
    private suspend fun download(job: Job, dir: File, lost: AtomicBoolean): Downloaded = coroutineScope {
        dir.mkdirs()
        // a merge briefly holds both parts and the result
        val need = job.request.choice.approxBytes
        // a resumed download already has part of that
        val have = dir.walk().filter { it.isFile }.sumOf { it.length() }
        if (need != null && freeBytes(dir) + have < 2 * need) throw FailureException(Failure.NoSpace)

        val files = mutableListOf<String>()
        var warning: Failure? = null
        // System.nanoTime() of the last event; 0 while a postprocessor runs
        val last = AtomicLong(System.nanoTime())
        val watchdog = launch {
            while (true) {
                delay(stallLimit / 4)
                val at = last.get()
                // no network is not a stall: the clock starts again when it comes back
                if (at != 0L && connection.value == Connection.None) last.compareAndSet(at, System.nanoTime())
                else if (at != 0L && System.nanoTime() - at > stallLimit.inWholeNanoseconds) {
                    throw FailureException(Failure.Stalled(stallLimit.inWholeSeconds.toInt()))
                }
            }
        }
        val network = launch {
            waiting(job.id).collect { why ->
                // Wi-Fi went and mobile data is not allowed: stop now, not after the whole file
                if (why == Waiting.Wifi) throw OnlyMobileData()
                if (why == Waiting.Network) lost.set(true)
                jobs.progress(job.id) { it.copy(waiting = why) }
            }
        }
        try {
            source.download(job.request, dir.path, cookies()).collect { event ->
                // a postprocessor (an mp3 encode, a merge) says nothing until it ends, however long it takes
                last.set(if (event is DownloadEvent.Processing) 0L else System.nanoTime())
                when (event) {
                    is DownloadEvent.Progress -> jobs.progress(job.id) {
                        it.copy(
                            downloaded = event.downloadedBytes,
                            total = event.totalBytes,
                            bytesPerSecond = event.bytesPerSecond,
                            item = event.item,
                            items = event.items,
                            step = null,
                        )
                    }
                    is DownloadEvent.Processing -> jobs.progress(job.id) { it.copy(step = event.step) }
                    is DownloadEvent.File -> files += event.path
                    is DownloadEvent.Warning -> Unit
                }
            }
        } catch (e: FailureException) {
            // yt-dlp goes on past a playlist's failed videos and fails at the end: the finished ones still count.
            // With no network the job waits and goes on instead; with no space there is no room to save them.
            val some = job.request.playlist && files.isNotEmpty()
            if (!some || e.failure == Failure.NoSpace || offline(e.failure, lost)) throw e
            warning = e.failure
        } finally {
            watchdog.cancel()
            network.cancel()
        }
        Downloaded(files, warning)
    }

    private class OnlyMobileData : Exception()

    companion object {
        val UNDO_TIME = 15.seconds
    }

    /** A file a retried playlist reports again is not saved twice. */
    private suspend fun save(job: Job, path: String): SavedFile {
        val name = File(path).name
        jobs.get(job.id)?.saved?.get(name)?.let { return it }
        return store.save(path, job.request.choice.kind).also { jobs.saved(job.id, name, it) }
    }

    /**
     * Deletes what no job owns and nothing touched for a day: work folders of cancelled or unlisted jobs, and probe
     * info files no job names. The day keeps it clear of a job submitted while it runs. Call it off the main thread.
     */
    fun sweep(infoDir: File) {
        val listed = jobs.jobs.value
        // a job cancelled while it waited for its second run never reached the runner, which deletes the folder
        val ids = listed.filter { it.state !is JobState.Cancelled }.map { it.id }.toSet()
        val dayAgo = System.currentTimeMillis() - 24.hours.inWholeMilliseconds
        workRoot.listFiles()?.filter { it.name !in ids && it.lastModified() < dayAgo }?.forEach { it.deleteRecursively() }
        val named = listed.mapNotNull { it.request.infoJsonPath }.toSet()
        infoDir.listFiles()?.filter { it.path !in named && it.lastModified() < dayAgo }?.forEach { it.delete() }
    }
}
