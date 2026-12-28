package antoine.app.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import antoine.app.JobRepository
import antoine.app.JobState
import antoine.app.finished
import antoine.core.Failure
import antoine.core.FailureException
import antoine.core.MediaSource
import antoine.core.flow.Effect
import antoine.core.flow.Event
import antoine.core.flow.FlowState
import antoine.core.flow.Phase
import antoine.core.flow.reduce
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The screen's state (docs/ANDROID-PLAN.md §3.7): core's [reduce] decides, this runs the effects through the ports
 * and feeds their results back as events. Only the main thread calls [onEvent].
 *
 * A download is a job in [jobs]: the screen follows it and does not own it, so it goes on when the screen goes.
 * [saved] keeps the link, the phase and the job's id, so the screen comes back after Android kills the process: a
 * Probing or Picking phase probes again, a Downloading one follows its job, and after an error the link is in the box.
 */
class MainViewModel(
    private val saved: SavedStateHandle,
    private val source: MediaSource,
    private val jobs: JobRepository,
    /** The app's one list of recent links: a link shared from another app can open a second screen, with its own model. */
    private val history: StateFlow<List<String>>,
    private val onHistory: (List<String>) -> Unit,
    /** Starts the job service; false when Android refused (the app is not on screen). */
    private val startWork: () -> Boolean,
    /** The signed-in cookies file, or null. */
    private val cookies: () -> String? = { null },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val state = MutableStateFlow(FlowState(history = history.value))
    val flow: StateFlow<FlowState> = state.asStateFlow()

    private val job = MutableStateFlow<String?>(null)

    /** The id of the job the Downloading or Done screen shows. */
    val jobId: StateFlow<String?> = job.asStateFlow()

    private val shares = Channel<Unit>(Channel.CONFLATED)

    /** Each link shared to the app, so that its screen comes to the front. */
    val shared: Flow<Unit> = shares.receiveAsFlow()

    private val refused = MutableStateFlow(false)

    /** Android did not let the service start: the job waits until the app is opened again. */
    val startRefused: StateFlow<Boolean> = refused.asStateFlow()

    /** Kept here, so a rotation doesn't lose the offer. The link of a download that goes on again leaves the box. */
    val undoable = UndoableJobs(jobs) { resumed ->
        refused.value = !startWork()
        if (state.value.urlInput == resumed.request.url) onInput("")
    }

    private var probe: Job? = null
    private var follow: Job? = null

    init {
        viewModelScope.launch { history.collect { links -> state.value = state.value.copy(history = links) } }
        val url = saved.get<String>(URL)
        state.value = state.value.copy(urlInput = saved.get<String>(INPUT).orEmpty())
        // a fresh start (Back closed the screen, the job went on) shows the job still running
        val restored = saved.get<String>(JOB)?.let(jobs::get)
            ?: if (url == null) jobs.jobs.value.lastOrNull { !it.state.finished } else null
        when {
            restored != null -> {
                val request = restored.request
                state.value = state.value.copy(phase = Phase.Downloading(request.choice, request.playlist), run = 1, url = request.url)
                follow(1, restored.id)
            }
            url != null && saved.get<String>(PHASE) in listOf(PROBING, PICKING) -> onEvent(Event.Submit(url))
        }
    }

    fun onEvent(event: Event) {
        // another screen's change to the links may still be on its way to [state]
        val before = state.value.copy(history = history.value)
        val transition = reduce(before, event)
        state.value = transition.state
        if (transition.state.history != before.history) onHistory(transition.state.history)
        // effects first: Abort needs the job id that leaving for the input screen forgets
        transition.effects.forEach(::run)
        // the effects may have sent events of their own
        remember(state.value)
    }

    /**
     * Try again from the error screen. A failed download runs its job again, so yt-dlp resumes from the `.part`
     * file; a failed probe probes again.
     */
    fun retry() {
        val now = state.value
        val failed = job.value?.let(jobs::get)
        if (now.phase !is Phase.Error) return
        if (failed != null && failed.state is JobState.Failed && jobs.retry(failed.id)) {
            val run = now.run + 1
            state.value = now.copy(phase = Phase.Downloading(failed.request.choice, failed.request.playlist), run = run)
            follow(run, failed.id)
            refused.value = !startWork()
        } else {
            onEvent(Event.Submit(now.url))
        }
    }

    /** Try again from the list of downloads. The error screen beside the list goes with its job. */
    fun retry(id: String) {
        if (id == job.value && state.value.phase is Phase.Error) return retry()
        if (jobs.retry(id)) refused.value = !startWork()
    }

    /**
     * A link shared to the app. A download on screen goes on as a job: the screen lets go of it instead of
     * cancelling it, as Submit would.
     */
    fun share(url: String) {
        if (state.value.phase is Phase.Downloading) letGo()
        onEvent(Event.Submit(url))
        shares.trySend(Unit)
    }

    /** Back to an empty link box from a download, which goes on as a job. */
    fun leave() {
        letGo()
        onEvent(Event.Back)
        onInput("")
    }

    private fun letGo() {
        follow?.cancel()
        job.value = null
        saved.remove<String>(JOB)
    }

    /** The files of an ended download, as when it ended. A download on screen goes on as a job, as with [share]. */
    fun show(id: String) {
        val done = jobs.get(id)?.state as? JobState.Done ?: return
        letGo()
        onEvent(Event.Show(done.files, done.warning))
    }

    /** "Use mobile data" for the job on screen. */
    fun allowMobileData() {
        job.value?.let(jobs::allowMobileData)
    }

    /** The link box's text, before it is submitted. */
    fun onInput(text: String) {
        state.value = state.value.copy(urlInput = text)
        saved[INPUT] = text
    }

    fun clearHistory() = onHistory(emptyList())

    private fun run(effect: Effect) {
        when (effect) {
            is Effect.StartProbe -> probe = viewModelScope.launch { onEvent(probed(effect.run, effect.url)) }
            is Effect.StartDownload -> {
                val submitted = try {
                    jobs.submit(effect.request, state.value.info?.title?.takeIf { it.isNotBlank() } ?: effect.request.url)
                } catch (e: IllegalStateException) {
                    // the queue is full
                    onEvent(Event.Failed(effect.run, Failure.Tool(e.message.orEmpty())))
                    return
                }
                follow(effect.run, submitted.id)
                refused.value = !startWork()
            }
            is Effect.Abort -> {
                probe?.cancel()
                follow?.cancel()
                job.value?.let(jobs::cancel)
                job.value = null
                saved.remove<String>(JOB)
            }
            is Effect.DiscardInfo -> discard(effect.path)
        }
    }

    @Suppress("TooGenericExceptionCaught") // any probe failure becomes a Failed event
    private suspend fun probed(run: Int, url: String): Event = try {
        val result = source.probe(url, cookies()) { status ->
            // the probe reports from yt-dlp's thread
            viewModelScope.launch { onEvent(Event.ProbeStatus(run, status)) }
        }
        Event.Probed(run, result.info, result.infoJsonPath)
    } catch (e: FailureException) {
        Event.Failed(run, e.failure)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Event.Failed(run, Failure.Tool(e.message.orEmpty()))
    }

    /** Waits for the job to end and tells the flow. A cancel from the notification takes the screen back. */
    private fun follow(run: Int, id: String) {
        job.value = id
        saved[JOB] = id
        follow = viewModelScope.launch {
            val end = jobs.jobs.map { list -> list.find { it.id == id }?.state }.first { it == null || it.finished }
            when (end) {
                is JobState.Done -> onEvent(Event.Finished(run, end.files, end.warning))
                is JobState.Failed -> onEvent(Event.Failed(run, end.failure))
                else -> if (state.value.run == run && state.value.phase is Phase.Downloading) onEvent(Event.Back)
            }
        }
    }

    /** The probe's info file, unless a job that may still run (or be retried, as a cancelled one can) reads it. */
    private fun discard(path: String) {
        val used = jobs.jobs.value.any { it.request.infoJsonPath == path && it.state !is JobState.Done }
        if (used) return
        viewModelScope.launch { withContext(io) { File(path).delete() } }
    }

    private fun remember(flow: FlowState) {
        saved[URL] = flow.url
        // an error screen doesn't come back, but its link does
        saved[INPUT] = if (flow.phase is Phase.Error) flow.url else flow.urlInput
        saved[PHASE] = when (flow.phase) {
            is Phase.Probing -> PROBING
            Phase.Picking -> PICKING
            else -> null
        }
        // back on the input screen, the job is no longer this screen's
        if (flow.phase is Phase.Input) {
            job.value = null
            saved.remove<String>(JOB)
        }
    }

    private companion object {
        const val URL = "url"
        const val INPUT = "input"
        const val PHASE = "phase"
        const val JOB = "job"
        const val PROBING = "probing"
        const val PICKING = "picking"
    }
}
