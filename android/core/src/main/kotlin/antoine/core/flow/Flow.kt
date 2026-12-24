package antoine.core.flow

import antoine.core.Failure
import antoine.core.SavedFile
import antoine.core.clip.Clip
import antoine.core.url.Platform
import antoine.core.url.detectPlatform
import antoine.core.url.isProbablyUrl
import antoine.core.ytdlp.Choice
import antoine.core.ytdlp.VideoInfo
import antoine.core.ytdlp.buildChoices
import kotlinx.serialization.Serializable

/**
 * The download workflow as a pure state machine (ports `use-download-flow.ts`):
 * input → probing → picking → downloading → done or error.
 *
 * `reduce` only decides the next state and what must be done about it (the [Effect]s).
 * The ViewModel runs the effects and feeds their results back as events.
 * An event from a run that is no longer the current one is dropped here, so a late
 * status or result from a cancelled run can't bring an old screen back.
 */
enum class InputWarning { NotALink }

sealed interface Phase {
    data class Input(val warning: InputWarning? = null) : Phase

    /** `status` is what the setup last reported; null before its first report. */
    data class Probing(val status: String? = null) : Phase

    data object Picking : Phase

    /** Progress lives in the job list, not here. */
    data class Downloading(val choice: Choice, val playlist: Boolean) : Phase

    /** `warning`: yt-dlp's own text, when some videos of a playlist failed and the others landed. */
    data class Done(val files: List<SavedFile>, val warning: String? = null) : Phase

    data class Error(val failure: Failure) : Phase
}

data class FlowState(
    val phase: Phase = Phase.Input(),
    /** Counts the runs (probes and downloads) so far; only events of the current one are heard. */
    val run: Int = 0,
    val url: String = "",
    /** What the link box shows. A cancel puts the link back in it, so cancelling isn't destructive. */
    val urlInput: String = "",
    val history: List<String> = emptyList(),
    val platform: Platform? = null,
    val info: VideoInfo? = null,
    /** The probe's full info, saved to a file so the download can skip extracting again. */
    val infoJsonPath: String? = null,
    val choices: List<Choice> = emptyList(),
)

sealed interface Event {
    /** The user enters a link, or one is shared to the app. */
    data class Submit(val text: String) : Event

    data class ProbeStatus(val run: Int, val status: String) : Event

    data class Probed(val run: Int, val info: VideoInfo, val infoJsonPath: String? = null) : Event

    /** `items`: of a playlist, only these videos (numbered from 1). `clip`: only that part of one video. */
    data class Pick(val index: Int, val clip: Clip? = null, val items: List<Int>? = null) : Event

    data class Finished(val run: Int, val files: List<SavedFile>, val warning: String? = null) : Event

    data class Failed(val run: Int, val failure: Failure) : Event

    data object Back : Event
}

/** What a download needs beyond where to save it (the job knows that). */
@Serializable
data class DownloadRequest(
    val url: String,
    val choice: Choice,
    val infoJsonPath: String?,
    val playlist: Boolean,
    val items: List<Int>?,
    val clip: Clip?,
)

sealed interface Effect {
    data class StartProbe(val run: Int, val url: String) : Effect

    data class StartDownload(val run: Int, val request: DownloadRequest) : Effect

    /** Stop the run's work; yt-dlp removes its partial files. */
    data class Abort(val run: Int) : Effect

    /** Release the probe's info file. */
    data class DiscardInfo(val path: String) : Effect
}

data class Transition(val state: FlowState, val effects: List<Effect> = emptyList())

/** How many recent links are kept. */
const val HISTORY_LIMIT = 10

/** `url` first, once, and at most [HISTORY_LIMIT] links. */
fun remember(history: List<String>, url: String): List<String> =
    (listOf(url) + history.filter { it != url }).take(HISTORY_LIMIT)

fun reduce(state: FlowState, event: Event): Transition = when (event) {
    is Event.Submit -> submit(state, event.text)
    is Event.ProbeStatus ->
        if (event.run == state.run && state.phase is Phase.Probing) Transition(state.copy(phase = Phase.Probing(event.status))) else Transition(state)
    is Event.Probed -> probed(state, event)
    is Event.Pick -> pick(state, event)
    is Event.Finished -> finished(state, event)
    is Event.Failed ->
        if (event.run == state.run && (state.phase is Phase.Probing || state.phase is Phase.Downloading)) {
            Transition(state.copy(phase = Phase.Error(event.failure)))
        } else {
            Transition(state)
        }
    Event.Back -> back(state)
}

private fun running(phase: Phase) = phase is Phase.Probing || phase is Phase.Downloading

/** Everything to undo when leaving the current run behind: stop its work, release its info file. */
private fun leave(state: FlowState): List<Effect> = buildList {
    if (running(state.phase)) add(Effect.Abort(state.run))
    state.infoJsonPath?.let { add(Effect.DiscardInfo(it)) }
}

private fun submit(state: FlowState, text: String): Transition {
    val link = text.trim()
    if (!isProbablyUrl(link)) {
        // only the input screen has a place to say so; a bad share while something runs changes nothing
        return if (state.phase is Phase.Input) Transition(state.copy(phase = Phase.Input(InputWarning.NotALink))) else Transition(state)
    }
    val run = state.run + 1
    val next = state.copy(
        phase = Phase.Probing(),
        run = run,
        url = link,
        platform = detectPlatform(link),
        info = null,
        infoJsonPath = null,
        choices = emptyList(),
    )
    return Transition(next, leave(state) + Effect.StartProbe(run, link))
}

private fun probed(state: FlowState, event: Event.Probed): Transition {
    if (event.run != state.run || state.phase !is Phase.Probing) {
        // a result that nobody waits for any more: its info file must still be released
        return Transition(state, listOfNotNull(event.infoJsonPath?.let(Effect::DiscardInfo)))
    }
    val next = state.copy(
        phase = Phase.Picking,
        info = event.info,
        infoJsonPath = event.infoJsonPath,
        choices = buildChoices(event.info),
    )
    return Transition(next)
}

private fun pick(state: FlowState, event: Event.Pick): Transition {
    val choice = state.choices.getOrNull(event.index)
    if (state.phase !is Phase.Picking || choice == null) return Transition(state)
    val playlist = state.info?.type == "playlist"
    val run = state.run + 1
    // a playlist has no single video to cut, so its clip is dropped; video numbers mean nothing outside a playlist
    val request = DownloadRequest(
        url = state.url,
        choice = if (playlist || event.clip == null) choice else cut(choice, event.clip, state.info?.duration),
        infoJsonPath = state.infoJsonPath,
        playlist = playlist,
        items = if (playlist) event.items else null,
        clip = if (playlist) null else event.clip,
    )
    return Transition(
        state.copy(phase = Phase.Downloading(choice, playlist), run = run),
        listOf(Effect.StartDownload(run, request)),
    )
}

/** The choice at the clip's size: the space check and the mobile-data question go by it. Unchanged when the video's length is unknown. */
private fun cut(choice: Choice, clip: Clip, duration: Double?): Choice {
    if (duration == null || duration <= 0) return choice
    val share = ((clip.end ?: duration) - clip.start) / duration
    return choice.copy(approxBytes = choice.approxBytes?.times(share.coerceIn(0.0, 1.0)))
}

private fun finished(state: FlowState, event: Event.Finished): Transition {
    if (event.run != state.run || state.phase !is Phase.Downloading || event.files.isEmpty()) return Transition(state)
    return Transition(
        state.copy(phase = Phase.Done(event.files, event.warning), history = remember(state.history, state.url)),
    )
}

private fun back(state: FlowState): Transition {
    // every way back to the input screen passes through here, so this is the one place the info file is released
    val keepLink = if (running(state.phase)) state.url else ""
    val next = state.copy(
        phase = Phase.Input(),
        run = state.run + 1,
        url = "",
        urlInput = keepLink,
        platform = null,
        info = null,
        infoJsonPath = null,
        choices = emptyList(),
    )
    return Transition(next, leave(state))
}
