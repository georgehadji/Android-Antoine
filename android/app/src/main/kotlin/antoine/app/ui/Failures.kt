package antoine.app.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import antoine.app.R
import antoine.core.Failure

/** Why a probe or a download failed, in the app's words. */
@Composable
internal fun failureText(failure: Failure): String = when (failure) {
    Failure.BotCheck -> stringResource(R.string.failure_bot_check)
    Failure.ExpiredLink -> stringResource(R.string.failure_expired_link)
    is Failure.Stalled -> stringResource(R.string.failure_stalled, failure.seconds)
    Failure.NoSpace -> stringResource(R.string.failure_no_space)
    Failure.TimeLimit -> stringResource(R.string.failure_time_limit)
    Failure.Interrupted -> stringResource(R.string.failure_interrupted)
    is Failure.Network -> stringResource(R.string.failure_network)
    is Failure.Tool -> stringResource(toolReason(failure.message))
}

/** yt-dlp's commonest errors and the app's words for them. The first match wins, so the surest signs come first. */
private val REASONS = listOf(
    // it quotes the link, which can hold any of the words below
    "Unsupported URL" to R.string.failure_unsupported,
    "No space left on device" to R.string.failure_no_space,
    "the queue is full" to R.string.failure_queue_full,
    "HTTP Error 429|Too Many Requests" to R.string.failure_busy,
    // before "unavailable": 503 is "Service Unavailable"
    "HTTP Error 5\\d\\d" to R.string.failure_site,
    "geo.?restrict|in your (country|location)" to R.string.failure_country,
    "DRM protected" to R.string.failure_drm,
    "live event will begin|live event is scheduled|Premieres in|not started yet" to R.string.failure_not_started,
    "HTTP Error 404|private video|video is private|unavailable|(been|was) (removed|deleted)|no longer available|video (is )?not available" to
        R.string.failure_gone,
    // yt-dlp ends every "sign in first" error with how to pass it cookies
    "--cookies|log ?in required|registered users|confirm your age" to R.string.failure_login,
    "no video" to R.string.failure_no_video,
).map { (pattern, reason) -> Regex(pattern, RegexOption.IGNORE_CASE) to reason }

/** The sentence for a tool's [message]; "Something went wrong" when it says nothing known. */
@StringRes
internal fun toolReason(message: String): Int =
    REASONS.firstOrNull { (pattern, _) -> pattern.containsMatchIn(message) }?.second ?: R.string.failure_tool

/** The tool's own words behind [failure], or null when there are none to show. */
internal fun toolWords(failure: Failure): String? = when (failure) {
    is Failure.Tool -> failure.message
    is Failure.Network -> failure.what
    else -> null
}?.takeIf { it.isNotBlank() }
