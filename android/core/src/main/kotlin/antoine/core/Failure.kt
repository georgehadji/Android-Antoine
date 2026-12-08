package antoine.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Why a probe or a download failed. One type for the whole app; the words shown to the user
 * live in the app's `strings.xml`, so they can be translated.
 * (`NoAudio` and `SttCrashed` come back with transcription; see docs/ANDROID-PLAN.md §3.1.)
 *
 * The app saves failed jobs, so each type has a fixed serial name: renaming a class must not change the file.
 */
@Serializable
sealed interface Failure {
    /** YouTube asks this network to prove it isn't a bot. */
    @Serializable
    @SerialName("bot-check")
    data object BotCheck : Failure

    /** A cached media link answered 403 or 410: fetch fresh info and try once more. */
    @Serializable
    @SerialName("expired-link")
    data object ExpiredLink : Failure

    /** yt-dlp sent nothing for this long. The `.part` file stays, so a retry resumes. */
    @Serializable
    @SerialName("stalled")
    data class Stalled(val seconds: Int) : Failure

    @Serializable
    @SerialName("no-space")
    data object NoSpace : Failure

    /** Android 15's foreground-service time budget ran out. */
    @Serializable
    @SerialName("time-limit")
    data object TimeLimit : Failure

    /** Android killed the app mid-job. Retry resumes from the `.part` file. */
    @Serializable
    @SerialName("interrupted")
    data object Interrupted : Failure

    @Serializable
    @SerialName("network")
    data class Network(val what: String) : Failure

    /** yt-dlp's or ffmpeg's own words, cleaned. Empty when the tool said nothing useful. */
    @Serializable
    @SerialName("tool")
    data class Tool(val message: String) : Failure
}
