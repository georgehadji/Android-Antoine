package antoine.core

import kotlinx.serialization.Serializable

/**
 * Why a probe or a download failed. One type for the whole app; the words shown to the user
 * live in the app's `strings.xml`, so they can be translated.
 * (`NoAudio` and `SttCrashed` come back with transcription; see docs/ANDROID-PLAN.md §3.1.)
 */
@Serializable
sealed interface Failure {
    /** YouTube asks this network to prove it isn't a bot. */
    @Serializable
    data object BotCheck : Failure

    /** A cached media link answered 403 or 410: fetch fresh info and try once more. */
    @Serializable
    data object ExpiredLink : Failure

    /** yt-dlp sent nothing for this long. The `.part` file stays, so a retry resumes. */
    @Serializable
    data class Stalled(val seconds: Int) : Failure

    @Serializable

    data object NoSpace : Failure

    /** Android 15's foreground-service time budget ran out. */
    @Serializable
    data object TimeLimit : Failure

    /** Android killed the app mid-job. Retry resumes from the `.part` file. */
    @Serializable
    data object Interrupted : Failure

    @Serializable

    data class Network(val what: String) : Failure

    /** yt-dlp's or ffmpeg's own words, cleaned. Empty when the tool said nothing useful. */
    @Serializable
    data class Tool(val message: String) : Failure
}
