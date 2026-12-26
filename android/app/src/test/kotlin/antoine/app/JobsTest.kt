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
import java.io.File
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class JobsTest {
    @TempDir
    lateinit var tmp: File

    private val request = DownloadRequest("https://example.com/v", BEST_CHOICE, null, playlist = false, items = null, clip = null)
    private var clock = 1_000_000_000L
    private val file get() = File(tmp, "jobs.json")
    private val work get() = File(tmp, "work")
    // saves on the calling thread, so the file is written when a call returns
    private fun repository() = JobRepository(file, { clock }, Runnable::run)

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
    fun `cancelling a running job stops the download, and its files go once Undo is over`() = runBlocking {
        val jobs = repository()
        val job = jobs.submit(request, "a video")
        val source = FakeSource { dir ->
            flow {
                File(dir, "a.mp4.part").writeText("half")
                emit(DownloadEvent.Progress(1, null, null))
                awaitCancellation()
            }
        }
        val runner = JobRunner(jobs, source, FakeStore(), work, undoTime = 300.milliseconds)
        suspend fun cancelled() = coroutineScope {
            val running = launch { runner.run(job) }
            jobs.jobs.first { list -> (list.single().state as? JobState.Running)?.downloaded == 1L }
            jobs.cancel(job.id)
            running.join()
        }
        cancelled()
        assertEquals(JobState.Cancelled, jobs.get(job.id)?.state)
        val part = File(work, "${job.id}/a.mp4.part")
        assertTrue(part.exists())

        // taken back in time, the job keeps them
        jobs.retry(job.id)
        delay(600.milliseconds)
        assertTrue(part.exists())

        cancelled()
        withTimeout(5.seconds) { while (File(work, job.id).exists()) delay(20.milliseconds) }
    }

    @Test
    fun `a second cancel gets its whole Undo, whatever is left of the first`() = runBlocking {
        val jobs = JobRepository(File(work, "jobs.json"))
        val job = jobs.submit(request, "a video")
        val source = FakeSource { dir ->
            flow {
                File(dir, "a.mp4.part").writeText("half")
                emit(DownloadEvent.Progress(1, null, null))
                awaitCancellation()
            }
        }
        val runner = JobRunner(jobs, source, FakeStore(), work, undoTime = 1.seconds)
        suspend fun cancelled() = coroutineScope {
            val running = launch { runner.run(job) }
            jobs.jobs.first { list -> (list.single().state as? JobState.Running)?.downloaded == 1L }
            jobs.cancel(job.id)
            running.join()
        }
        cancelled()
        delay(500.milliseconds)
        jobs.retry(job.id)
        cancelled()
        // past the first cancel's time, within the second's
        delay(700.milliseconds)
        assertTrue(File(work, "${job.id}/a.mp4.part").exists())
        withTimeout(5.seconds) { while (File(work, job.id).exists()) delay(20.milliseconds) }
    }

    @Test
    fun `an entry this version can't read costs only that entry`() {
        val jobs = repository()
        val kept = jobs.submit(request, "kept")
        val text = file.readText()
        file.writeText(text.replaceFirst("[", """[{"id":"x","state":{"type":"from-the-future"}},"""))
        assertEquals(listOf(kept.id), repository().jobs.value.map { it.id })
    }

    @Test
    fun `a long postprocessor is not a stall`() = runBlocking {
        val jobs = repository()
        val job = jobs.submit(request, "a song")
        val source = FakeSource { dir ->
            flow {
                emit(DownloadEvent.Processing("ExtractAudio"))
                delay(300)
                emit(DownloadEvent.File(File(dir, "a.mp3").apply { writeText("audio") }.path))
            }
        }
        JobRunner(jobs, source, FakeStore(), work, stallLimit = 50.milliseconds).run(job)
        assertTrue(jobs.get(job.id)?.state is JobState.Done)
    }

    @Test
    fun `a download that finishes with no file fails`() = runBlocking {
        val jobs = repository()
        val job = jobs.submit(request, "nothing")
        JobRunner(jobs, FakeSource { flow { } }, FakeStore(), work).run(job)
        assertEquals(JobState.Failed(Failure.Tool("")), jobs.get(job.id)?.state)
    }

    @Test
    fun `Retry does not save again what a failed save left saved`() = runBlocking {
        val jobs = repository()
        val job = jobs.submit(request, "a playlist")
        val source = FakeSource { dir ->
            flow {
                for (name in listOf("1.mp4", "2.mp4")) emit(DownloadEvent.File(File(dir, name).apply { writeText(name) }.path))
            }
        }
        val store = FakeStore(failOn = "2.mp4")
        JobRunner(jobs, source, store, work).run(job)
        assertTrue(jobs.get(job.id)?.state is JobState.Failed)

        val reopened = repository()
        reopened.retry(job.id)
        val again = FakeStore()
        JobRunner(reopened, source, again, work).run(reopened.get(job.id)!!)
        assertEquals(listOf("2.mp4" to ChoiceKind.Video), again.saved)
        assertEquals(JobState.Done(listOf(SavedFile("saved:1.mp4"), SavedFile("saved:2.mp4"))), reopened.get(job.id)?.state)
    }

    @Test
    fun `a playlist with a failed video saves the others and says why`() = runBlocking {
        val gone = Failure.Tool("Second: HTTP Error 404")
        val source = FakeSource { dir ->
            flow {
                for (name in listOf("1.mp4", "3.mp4")) emit(DownloadEvent.File(File(dir, name).apply { writeText(name) }.path))
                throw FailureException(gone)
            }
        }
        val jobs = repository()
        val job = jobs.submit(request.copy(playlist = true), "a playlist")
        JobRunner(jobs, source, FakeStore(), work).run(job)
        val done = JobState.Done(listOf(SavedFile("saved:1.mp4"), SavedFile("saved:3.mp4")), gone)
        assertEquals(done, jobs.get(job.id)?.state)
        assertEquals(done, repository().get(job.id)?.state, "the reason is saved too")
        assertFalse(File(work, job.id).exists())
    }

    @Test
    fun `a playlist that loses the network waits for it instead of ending with what it has`() = runBlocking {
        val jobs = repository()
        val net = MutableStateFlow(Connection.Unmetered)
        val job = jobs.submit(request.copy(playlist = true), "a playlist")
        val source = FakeSource { dir ->
            flow {
                emit(DownloadEvent.File(File(dir, "1.mp4").apply { writeText("1") }.path))
                if (File(dir, "2.mp4.part").exists()) {
                    emit(DownloadEvent.File(File(dir, "2.mp4").apply { writeText("2") }.path))
                } else {
                    File(dir, "2.mp4.part").writeText("half")
                    net.value = Connection.None
                    delay(50)
                    throw FailureException(Failure.Network("no address"))
                }
            }
        }
        val running = launch { JobRunner(jobs, source, FakeStore(), work, connection = net).run(job) }
        jobs.jobs.first { (it.single().state as? JobState.Running)?.waiting == Waiting.Network }
        net.value = Connection.Unmetered
        running.join()
        assertEquals(JobState.Done(listOf(SavedFile("saved:1.mp4"), SavedFile("saved:2.mp4"))), jobs.get(job.id)?.state)
    }

    @Test
    fun `a cancel while the files are saved does not hide them`() = runBlocking {
        val jobs = repository()
        val job = jobs.submit(request, "a video")
        val source = FakeSource { dir -> flow { emit(DownloadEvent.File(File(dir, "a.mp4").apply { writeText("v") }.path)) } }
        val store = FakeStore(hold = CompletableDeferred())
        val running = launch { JobRunner(jobs, source, store, work).run(job) }
        store.entered.await()
        jobs.cancel(job.id)
        store.hold!!.complete(Unit)
        running.join()
        assertEquals(JobState.Done(listOf(SavedFile("saved:a.mp4"))), jobs.get(job.id)?.state)
    }

    @Test
    fun `when the caller stops, the job is interrupted, not left running`() = runBlocking {
        val jobs = repository()
        val job = jobs.submit(request, "a video")
        val source = FakeSource { flow { emit(DownloadEvent.Progress(1, null, null)); awaitCancellation() } }
        val running = launch { JobRunner(jobs, source, FakeStore(), work).run(job) }
        jobs.jobs.first { list -> (list.single().state as? JobState.Running)?.downloaded == 1L }
        running.cancel()
        running.join()
        assertEquals(JobState.Failed(Failure.Interrupted), jobs.get(job.id)?.state)
        assertTrue(jobs.retry(job.id))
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

    @Test
    fun `what a resumed job already downloaded counts as space it has`() = runBlocking {
        val jobs = repository()
        val job = jobs.submit(request.copy(choice = BEST_CHOICE.copy(approxBytes = 100.0)), "a big video")
        File(work, job.id).mkdirs()
        File(work, "${job.id}/a.mp4.part").writeText("x".repeat(80))
        val source = FakeSource { dir -> flow { emit(DownloadEvent.File(File(dir, "a.mp4").apply { writeText("v") }.path)) } }
        // 200 were free when it started, and 80 of them are its own .part file now
        JobRunner(jobs, source, FakeStore(), work, freeBytes = { 120 }).run(job)
        assertTrue(jobs.get(job.id)?.state is JobState.Done)

        val short = jobs.submit(request.copy(choice = BEST_CHOICE.copy(approxBytes = 100.0)), "still too big")
        File(work, short.id).mkdirs()
        File(work, "${short.id}/a.mp4.part").writeText("x".repeat(80))
        JobRunner(jobs, source, FakeStore(), work, freeBytes = { 119 }).run(short)
        assertEquals(JobState.Failed(Failure.NoSpace), jobs.get(short.id)?.state)
    }

    @Test
    fun `the sweep takes a cancelled job's old work folder, and leaves a failed one's`() {
        val jobs = repository()
        fun failed(): File {
            val job = jobs.submit(request, "a video")
            jobs.start(job.id)
            jobs.finish(job.id, JobState.Failed(Failure.Network("reset")))
            return File(work, job.id).apply { mkdirs(); setLastModified(System.currentTimeMillis() - 2.days.inWholeMilliseconds) }
        }
        val failed = failed()
        val cancelled = failed()
        // cancelled while it waited for its second run, so the runner never saw the cancel
        jobs.retry(cancelled.name)
        jobs.cancel(cancelled.name)
        JobRunner(jobs, FakeSource { flow { } }, FakeStore(), work).sweep(File(tmp, "info"))
        assertFalse(cancelled.exists())
        assertTrue(failed.exists())
    }

    @Test
    fun `with no network the job waits, then downloads`() = runBlocking {
        val jobs = repository()
        val net = MutableStateFlow(Connection.None)
        val job = jobs.submit(request, "a video")
        val source = FakeSource { dir -> flow { emit(DownloadEvent.File(File(dir, "a.mp4").apply { writeText("v") }.path)) } }
        val running = launch { JobRunner(jobs, source, FakeStore(), work, connection = net).run(job) }
        jobs.jobs.first { (it.single().state as? JobState.Running)?.waiting == Waiting.Network }
        assertEquals(0, source.calls)
        net.value = Connection.Unmetered
        running.join()
        assertTrue(jobs.get(job.id)?.state is JobState.Done)
    }

    @Test
    fun `yt-dlp giving up while the network is gone resumes once it is back`() = runBlocking {
        val jobs = repository()
        val net = MutableStateFlow(Connection.Unmetered)
        val job = jobs.submit(request, "a video")
        val source = FakeSource { dir ->
            flow {
                if (File(dir, "a.mp4.part").exists()) {
                    emit(DownloadEvent.File(File(dir, "a.mp4").apply { writeText("v") }.path))
                } else {
                    File(dir, "a.mp4.part").writeText("half")
                    net.value = Connection.None
                    delay(50)
                    throw FailureException(Failure.Network("no address"))
                }
            }
        }
        val running = launch { JobRunner(jobs, source, FakeStore(), work, connection = net).run(job) }
        jobs.jobs.first { (it.single().state as? JobState.Running)?.waiting == Waiting.Network }
        net.value = Connection.Unmetered
        running.join()
        assertEquals(2, source.calls)
        assertTrue(jobs.get(job.id)?.state is JobState.Done)
    }

    @Test
    fun `no network is not a stall`() = runBlocking {
        val jobs = repository()
        val net = MutableStateFlow(Connection.Unmetered)
        val job = jobs.submit(request, "a video")
        val source = FakeSource { dir ->
            flow {
                net.value = Connection.None
                delay(300)
                net.value = Connection.Unmetered
                emit(DownloadEvent.File(File(dir, "a.mp4").apply { writeText("v") }.path))
            }
        }
        JobRunner(jobs, source, FakeStore(), work, stallLimit = 50.milliseconds, connection = net).run(job)
        assertTrue(jobs.get(job.id)?.state is JobState.Done)
    }

    @Test
    fun `Wi-Fi only waits on mobile data until the user says yes`() = runBlocking {
        val jobs = repository()
        val job = jobs.submit(request, "a video")
        val source = FakeSource { dir -> flow { emit(DownloadEvent.File(File(dir, "a.mp4").apply { writeText("v") }.path)) } }
        val runner = JobRunner(
            jobs, source, FakeStore(), work,
            connection = MutableStateFlow(Connection.Metered), mobileData = MutableStateFlow(MobileData.WifiOnly),
        )
        val running = launch { runner.run(job) }
        jobs.jobs.first { (it.single().state as? JobState.Running)?.waiting == Waiting.Wifi }
        assertEquals(0, source.calls)
        jobs.allowMobileData(job.id)
        running.join()
        assertTrue(jobs.get(job.id)?.state is JobState.Done)
    }

    @Test
    fun `losing Wi-Fi mid-download stops it until Wi-Fi is back`() = runBlocking {
        val jobs = repository()
        val net = MutableStateFlow(Connection.Unmetered)
        val job = jobs.submit(request, "a video")
        val source = FakeSource { dir ->
            flow {
                if (net.value == Connection.Unmetered && File(dir, "a.mp4.part").exists()) {
                    emit(DownloadEvent.File(File(dir, "a.mp4").apply { writeText("v") }.path))
                } else {
                    File(dir, "a.mp4.part").writeText("half")
                    emit(DownloadEvent.Progress(1, null, null))
                    awaitCancellation()
                }
            }
        }
        val runner = JobRunner(jobs, source, FakeStore(), work, connection = net, mobileData = MutableStateFlow(MobileData.WifiOnly))
        val running = launch { runner.run(job) }
        jobs.jobs.first { (it.single().state as? JobState.Running)?.downloaded == 1L }
        net.value = Connection.Metered
        jobs.jobs.first { (it.single().state as? JobState.Running)?.waiting == Waiting.Wifi }
        net.value = Connection.Unmetered
        running.join()
        assertEquals(2, source.calls)
        assertTrue(jobs.get(job.id)?.state is JobState.Done)
    }

    @Test
    fun `Ask lets a small choice use mobile data and holds a big one`() {
        val small = Job("s", request.copy(choice = BEST_CHOICE.copy(approxBytes = 50e6)), "", JobState.Queued, 0)
        val big = Job("b", request.copy(choice = BEST_CHOICE.copy(approxBytes = 500e6)), "", JobState.Queued, 0)
        assertTrue(MobileData.Ask.allows(small))
        assertFalse(MobileData.Ask.allows(big))
        assertTrue(MobileData.Ask.allows(big.copy(allowMetered = true)))
        assertFalse(MobileData.WifiOnly.allows(small))
    }

    private class FakeSource(private val download: (File) -> Flow<DownloadEvent>) : MediaSource {
        @Volatile var calls = 0

        override suspend fun probe(url: String, cookies: String?, onStatus: (String) -> Unit): Probe = error("not used")

        override fun download(request: DownloadRequest, outDir: String, cookies: String?): Flow<DownloadEvent> {
            calls++
            return download(File(outDir))
        }
    }

    /** Fails on [failOn]; with [hold], waits for it before saving. */
    private class FakeStore(val failOn: String? = null, val hold: CompletableDeferred<Unit>? = null) : FileStore {
        val saved = mutableListOf<Pair<String, ChoiceKind>>()
        val entered = CompletableDeferred<Unit>()

        override suspend fun save(path: String, kind: ChoiceKind): SavedFile {
            val name = File(path).name
            entered.complete(Unit)
            hold?.await()
            if (name == failOn) throw java.io.IOException("MediaStore refused $name")
            saved += name to kind
            return SavedFile("saved:$name")
        }
    }
}
