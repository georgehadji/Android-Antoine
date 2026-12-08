package antoine.app

import antoine.core.DownloadEvent
import antoine.core.Failure
import antoine.core.FailureException
import antoine.core.FileStore
import antoine.core.MediaSource
import antoine.core.Probe
import antoine.core.SavedFile
import antoine.core.flow.DownloadRequest
import antoine.core.ytdlp.BEST_CHOICE
import antoine.core.ytdlp.ChoiceKind
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds

class JobsTest {
    @TempDir
    lateinit var tmp: File

    private val request = DownloadRequest("https://example.com/v", BEST_CHOICE, null, playlist = false, items = null, clip = null)
    private var clock = 1_000_000_000L
    private val file get() = File(tmp, "jobs.json")
    private val work get() = File(tmp, "work")
    private fun repository() = JobRepository(file) { clock }

    @Test
    fun `a job running when the process died comes back interrupted, and Retry queues it again`() {
        val jobs = repository()
        val job = jobs.submit(request, "a video")
        assertTrue(jobs.start(job.id))

        val reopened = repository()
        assertEquals(JobState.Failed(Failure.Interrupted), reopened.get(job.id)?.state)
        assertTrue(reopened.retry(job.id))
        assertEquals(job.id, reopened.next()?.id)
        assertFalse(reopened.retry(job.id), "only a failed or cancelled job can be retried")
    }

    @Test
    fun `progress is not written to disk, state changes are`() {
        val jobs = repository()
        val job = jobs.submit(request, "a video")
        jobs.start(job.id)
        val saved = file.readText()
        jobs.progress(job.id) { it.copy(downloaded = 500) }
        assertEquals(saved, file.readText())
        assertEquals(500L, (jobs.get(job.id)?.state as JobState.Running).downloaded)
        jobs.finish(job.id, JobState.Done(listOf(SavedFile("content://x"))))
        assertEquals(JobState.Done(listOf(SavedFile("content://x"))), repository().get(job.id)?.state)
    }

    @Test
    fun `finished jobs go after a week, and the oldest finished make room past the bound`() {
        val jobs = repository()
        val old = jobs.submit(request, "old")
        jobs.cancel(old.id)
        clock += 8.days.inWholeMilliseconds
        val queued = repository().submit(request, "still queued")
        assertEquals(listOf(queued.id), repository().jobs.value.map { it.id })

        val full = repository()
        repeat(JobRepository.MAX_JOBS - 1) { clock++; full.cancel(full.submit(request, "done $it").id) }
        assertEquals(JobRepository.MAX_JOBS, full.jobs.value.size)
        full.submit(request, "one more")
        assertEquals(JobRepository.MAX_JOBS, full.jobs.value.size)
        assertTrue(full.jobs.value.none { it.title == "done 0" }, "the oldest finished job made room")
        assertTrue(full.get(queued.id) != null, "a queued job is never dropped")
    }

    @Test
    fun `a download saves each file, then the job is done and its work folder gone`() = runBlocking {
        val jobs = repository()
        val store = FakeStore()
        val job = jobs.submit(request, "a video")
        val source = FakeSource { dir ->
            flow {
                emit(DownloadEvent.Progress(10, 20, 1.0))
                val out = File(dir, "a.mp4").apply { writeText("video") }
                emit(DownloadEvent.File(out.path))
            }
        }
        JobRunner(jobs, source, store, work).run(job)
        assertEquals(JobState.Done(listOf(SavedFile("saved:a.mp4"))), jobs.get(job.id)?.state)
        assertEquals(listOf("a.mp4" to ChoiceKind.Video), store.saved)
        assertFalse(File(work, job.id).exists())
    }

    @Test
    fun `a failure keeps the work folder, so Retry resumes`() = runBlocking {
        val jobs = repository()
        val job = jobs.submit(request, "a video")
        val source = FakeSource { dir ->
            flow {
                File(dir, "a.mp4.part").writeText("half")
                throw FailureException(Failure.Network("reset"))
            }
        }
        JobRunner(jobs, source, FakeStore(), work).run(job)
        assertEquals(JobState.Failed(Failure.Network("reset")), jobs.get(job.id)?.state)
        assertTrue(File(work, "${job.id}/a.mp4.part").exists())
    }

    @Test
    fun `silence past the limit fails the job as stalled`() = runBlocking {
        val jobs = repository()
        val job = jobs.submit(request, "a video")
        val source = FakeSource { flow { awaitCancellation() } }
        JobRunner(jobs, source, FakeStore(), work, stallLimit = 50.milliseconds).run(job)
        assertEquals(JobState.Failed(Failure.Stalled(0)), jobs.get(job.id)?.state)
    }

    @Test
    fun `cancelling a running job stops the download and leaves no files`() = runBlocking {
        val jobs = repository()
        val job = jobs.submit(request, "a video")
        val source = FakeSource { dir ->
            flow {
                File(dir, "a.mp4.part").writeText("half")
                emit(DownloadEvent.Progress(1, null, null))
                awaitCancellation()
            }
        }
        val running = launch { JobRunner(jobs, source, FakeStore(), work).run(job) }
        jobs.jobs.first { list -> (list.single().state as? JobState.Running)?.downloaded == 1L }
        jobs.cancel(job.id)
        running.join()
        assertEquals(JobState.Cancelled, jobs.get(job.id)?.state)
        assertFalse(File(work, job.id).exists())
    }

    @Test
    fun `too little space fails at once, before any download`() = runBlocking {
        val jobs = repository()
        val big = request.copy(choice = BEST_CHOICE.copy(approxBytes = 100.0))
        val job = jobs.submit(big, "a big video")
        val source = FakeSource { error("must not download") }
        JobRunner(jobs, source, FakeStore(), work, freeBytes = { 150 }).run(job)
        assertEquals(JobState.Failed(Failure.NoSpace), jobs.get(job.id)?.state)
    }

    private class FakeSource(private val download: (File) -> Flow<DownloadEvent>) : MediaSource {
        override suspend fun probe(url: String, cookies: String?, onStatus: (String) -> Unit): Probe = error("not used")

        override fun download(request: DownloadRequest, outDir: String, cookies: String?) = download(File(outDir))
    }

    private class FakeStore : FileStore {
        val saved = mutableListOf<Pair<String, ChoiceKind>>()

        override suspend fun save(path: String, kind: ChoiceKind): SavedFile {
            val name = File(path).name
            saved += name to kind
            return SavedFile("saved:$name")
        }
    }
}
