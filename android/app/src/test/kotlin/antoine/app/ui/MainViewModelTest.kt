package antoine.app.ui

import androidx.lifecycle.SavedStateHandle
import antoine.app.JobRepository
import antoine.app.JobState
import antoine.core.DownloadEvent
import antoine.core.Failure
import antoine.core.FailureException
import antoine.core.MediaSource
import antoine.core.Probe
import antoine.core.SavedFile
import antoine.core.flow.DownloadRequest
import antoine.core.flow.Event
import antoine.core.flow.Phase
import antoine.core.ytdlp.VideoInfo
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {
    @TempDir
    lateinit var tmp: File

    private lateinit var jobs: JobRepository
    private val source = FakeSource()
    private val saved = SavedStateHandle()
    private val history = MutableStateFlow(emptyList<String>())
    private var starts = 0
    private var cookies: String? = null
    private val link = "https://www.youtube.com/watch?v=abc"
    private val info = VideoInfo(title = "A video")

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        jobs = JobRepository(File(tmp, "jobs.json"), io = Runnable::run)
    }

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private fun model(state: SavedStateHandle = saved) =
        MainViewModel(
            state, source, jobs, history, { history.value = it }, startWork = { starts++; true }, cookies = { cookies },
            io = UnconfinedTestDispatcher(),
        )

    /** What Android hands a new process: the same keys and values. */
    private fun afterDeath() = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })

    private fun picked(model: MainViewModel): String {
        model.onEvent(Event.Submit(link))
        source.answer.complete(Probe(info, File(tmp, "info.json").apply { writeText("{}") }.path))
        model.onEvent(Event.Pick(0))
        return model.jobId.value!!
    }

    @Test
    fun `a link is probed, picked, and becomes a job titled from the probe`() {
        val model = model()
        model.onEvent(Event.Submit(link))
        source.status("Downloading webpage")
        assertEquals(Phase.Probing("Downloading webpage"), model.flow.value.phase)
        source.answer.complete(Probe(info, File(tmp, "info.json").path))
        assertEquals(Phase.Picking, model.flow.value.phase)

        model.onEvent(Event.Pick(0))
        val job = jobs.get(model.jobId.value!!)!!
        assertEquals("A video", job.title)
        assertEquals(link, job.request.url)
        assertEquals(1, starts)
        assertTrue(model.flow.value.phase is Phase.Downloading)
    }

    @Test
    fun `clearing the recent links empties the screen and the saved list`() {
        history.value = listOf(link)
        val model = model()
        model.clearHistory()
        assertEquals(emptyList<String>(), model.flow.value.history)
        assertEquals(emptyList<String>(), history.value)
    }

    @Test
    fun `two open screens share one list of recent links`() {
        val old = "https://vimeo.com/1"
        history.value = listOf(old)
        val first = model()
        val second = model(SavedStateHandle())
        val id = picked(second)
        jobs.start(id)
        first.clearHistory()
        assertEquals(emptyList<String>(), second.flow.value.history)
        jobs.finish(id, JobState.Done(listOf(SavedFile("content://a"))))
        assertEquals(listOf(link), history.value, "a cleared link stays cleared")
        assertEquals(listOf(link), first.flow.value.history)
    }

    @Test
    fun `Try again in the list takes the job's error screen along, and leaves another job's alone`() {
        val model = model()
        val other = picked(model)
        jobs.start(other)
        model.leave()
        jobs.finish(other, JobState.Failed(Failure.Network("gone")))
        val id = picked(model)
        jobs.start(id)
        jobs.finish(id, JobState.Failed(Failure.Network("gone")))
        assertTrue(model.flow.value.phase is Phase.Error)

        model.retry(other)
        assertEquals(JobState.Queued, jobs.get(other)?.state)
        assertTrue(model.flow.value.phase is Phase.Error)
        model.retry(id)
        assertEquals(JobState.Queued, jobs.get(id)?.state)
        assertTrue(model.flow.value.phase is Phase.Downloading)
        assertEquals(id, model.jobId.value)
        assertEquals(4, starts)
    }

    @Test
    fun `a finished job shows Done and goes in the history`() {
        val model = model()
        val id = picked(model)
        jobs.start(id)
        jobs.finish(id, JobState.Done(listOf(SavedFile("content://a"))))
        assertEquals(Phase.Done(listOf(SavedFile("content://a"))), model.flow.value.phase)
        assertEquals(listOf(link), history.value)
    }

    @Test
    fun `a failed job shows its failure, and its info file stays for Retry`() {
        val model = model()
        val id = picked(model)
        jobs.start(id)
        jobs.finish(id, JobState.Failed(Failure.Network("gone")))
        assertEquals(Phase.Error(Failure.Network("gone")), model.flow.value.phase)
        model.onEvent(Event.Back)
        assertTrue(File(tmp, "info.json").exists())
    }

    @Test
    fun `a probe failure shows the error`() {
        val model = model()
        model.onEvent(Event.Submit(link))
        source.answer.completeExceptionally(FailureException(Failure.BotCheck))
        assertEquals(Phase.Error(Failure.BotCheck), model.flow.value.phase)
    }

    @Test
    fun `Back while probing stops the probe, and Back while downloading cancels the job`() {
        val model = model()
        model.onEvent(Event.Submit(link))
        model.onEvent(Event.Back)
        assertTrue(source.cancelled)
        assertEquals(link, model.flow.value.urlInput, "the link goes back in the box")

        source.reset()
        val id = picked(model)
        model.onEvent(Event.Back)
        assertEquals(JobState.Cancelled, jobs.get(id)?.state)
        assertTrue(model.flow.value.phase is Phase.Input)
    }

    @Test
    fun `a cancel from the notification takes the screen back`() {
        val model = model()
        val id = picked(model)
        jobs.cancel(id)
        assertTrue(model.flow.value.phase is Phase.Input)
        assertTrue(File(tmp, "info.json").exists(), "the job list offers Try again, which reads it")
    }

    @Test
    fun `after a process death, a download screen follows its job again`() {
        val id = picked(model())
        val restored = model(afterDeath())
        assertEquals(id, restored.jobId.value)
        assertTrue(restored.flow.value.phase is Phase.Downloading)
        jobs.start(id)
        jobs.finish(id, JobState.Done(listOf(SavedFile("content://a"))))
        assertTrue(restored.flow.value.phase is Phase.Done)
    }

    @Test
    fun `after a process death, a picking screen probes again`() {
        val first = model()
        first.onEvent(Event.Submit(link))
        source.answer.complete(Probe(info, File(tmp, "info.json").path))
        source.reset()
        val restored = model(afterDeath())
        assertEquals(Phase.Probing(), restored.flow.value.phase)
        assertEquals(2, source.probes)
    }

    @Test
    fun `after a process death, a typed link is still in the box`() {
        model().onInput("https://exa")
        val restored = model(afterDeath())
        assertEquals(Phase.Input(), restored.flow.value.phase)
        assertEquals("https://exa", restored.flow.value.urlInput)
    }

    @Test
    fun `after a process death, a failed link is back in the box`() {
        model().onEvent(Event.Submit(link))
        source.answer.completeExceptionally(FailureException(Failure.BotCheck))
        val restored = model(afterDeath())
        assertEquals(Phase.Input(), restored.flow.value.phase)
        assertEquals(link, restored.flow.value.urlInput)
        assertEquals(1, source.probes)
    }

    @Test
    fun `a playlist's failed videos are said on the Done screen`() {
        val model = model()
        val id = picked(model)
        jobs.start(id)
        jobs.finish(id, JobState.Done(listOf(SavedFile("content://a")), Failure.Tool("gone")))
        assertEquals(Phase.Done(listOf(SavedFile("content://a")), Failure.Tool("gone")), model.flow.value.phase)
    }

    @Test
    fun `a cancel offers Undo until it is over or used`() {
        val model = model()
        val id = picked(model)
        model.undoable.cancel(id)
        assertEquals(JobState.Cancelled, jobs.get(id)?.state)
        assertEquals(Undo.Cancelled(id), model.undoable.offer.value)
        model.undoable.end(Undo.Cancelled("another"), takeBack = false)
        assertEquals(Undo.Cancelled(id), model.undoable.offer.value)
        model.undoable.end(Undo.Cancelled(id), takeBack = false)
        assertNull(model.undoable.offer.value)
        model.undoable.cancel(id)
        assertNull(model.undoable.offer.value, "nothing was left to cancel")
    }

    @Test
    fun `ended downloads leave the list, and Undo brings them back`() {
        val model = model()
        val id = picked(model)
        model.undoable.remove(setOf(id))
        assertNull(model.undoable.offer.value, "it has not ended")
        jobs.cancel(id)
        model.undoable.removeFinished()
        assertNull(jobs.get(id))
        model.undoable.end(model.undoable.offer.value!!, takeBack = true)
        assertEquals(JobState.Cancelled, jobs.get(id)?.state)
        assertNull(model.undoable.offer.value)
        assertEquals(1, starts, "nothing runs again")
    }

    @Test
    fun `an earlier playlist's files show, and the download on screen goes on`() {
        val model = model()
        val files = listOf(SavedFile("content://a"), SavedFile("content://b"))
        val earlier = picked(model)
        jobs.start(earlier)
        jobs.finish(earlier, JobState.Done(files, Failure.Tool("gone")))
        val now = picked(model)
        jobs.start(now)
        model.show(earlier)
        assertEquals(Phase.Done(files, Failure.Tool("gone")), model.flow.value.phase)
        assertTrue(jobs.get(now)?.state is JobState.Running)
        // its end is no longer this screen's
        jobs.finish(now, JobState.Done(listOf(SavedFile("content://c"))))
        assertEquals(Phase.Done(files, Failure.Tool("gone")), model.flow.value.phase)
    }

    @Test
    fun `the input screen leaves nothing to restore`() {
        val model = model()
        picked(model)
        model.onEvent(Event.Back)
        val restored = model(afterDeath())
        assertTrue(restored.flow.value.phase is Phase.Input)
        assertNull(restored.jobId.value)
        assertEquals(1, source.probes)
    }

    @Test
    fun `leaving a download lets it go on and empties the link box`() {
        val model = model()
        val id = picked(model)
        jobs.start(id)
        model.leave()
        assertEquals(Phase.Input(), model.flow.value.phase)
        assertEquals("", model.flow.value.urlInput)
        assertTrue(jobs.get(id)?.state is JobState.Running)
        assertTrue(File(tmp, "info.json").exists())
        // its end is no longer this screen's
        jobs.finish(id, JobState.Done(listOf(SavedFile("content://a"))))
        assertEquals(Phase.Input(), model.flow.value.phase)
    }

    @Test
    fun `a shared link asks for its screen, and a typed one does not`() = runBlocking {
        val model = model()
        model.onEvent(Event.Submit(link))
        assertNull(withTimeoutOrNull(100) { model.shared.first() })
        model.share(link)
        assertEquals(Unit, withTimeoutOrNull(1000) { model.shared.first() })
    }

    @Test
    fun `Undo queues a cancelled download again and takes its link out of the box`() {
        val model = model()
        val id = picked(model)
        jobs.cancel(id)
        assertEquals(link, model.flow.value.urlInput)
        model.undoable.end(Undo.Cancelled(id), takeBack = true)
        assertEquals(JobState.Queued, jobs.get(id)?.state)
        assertEquals("", model.flow.value.urlInput)
        assertEquals(2, starts)
    }

    @Test
    fun `a probe reads the cookies file at the time it starts`() {
        val model = model()
        model.onEvent(Event.Submit(link))
        assertNull(source.cookies)
        model.onEvent(Event.Back)
        cookies = "/files/cookies.txt"
        model.onEvent(Event.Submit(link))
        assertEquals("/files/cookies.txt", source.cookies)
    }

    private class FakeSource : MediaSource {
        var answer = CompletableDeferred<Probe>()
        var cancelled = false
        var probes = 0
        var cookies: String? = null
        private var onStatus: ((String) -> Unit)? = null

        fun status(text: String) = onStatus!!(text)

        fun reset() {
            answer = CompletableDeferred()
            cancelled = false
        }

        override suspend fun probe(url: String, cookies: String?, onStatus: (String) -> Unit): Probe {
            probes++
            this.cookies = cookies
            this.onStatus = onStatus
            try {
                return answer.await()
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            }
        }

        override fun download(request: DownloadRequest, outDir: String, cookies: String?): Flow<DownloadEvent> = emptyFlow()
    }
}
