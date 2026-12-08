package antoine.core.clip

import antoine.core.format.formatDuration
import kotlinx.serialization.Serializable

/** A part of a video to save instead of all of it: seconds from the start; no end means to the end. */
@Serializable
data class Clip(val start: Double, val end: Double? = null)

/** What typed start and end times mean. Words for the user live in the app's `strings.xml`, not here. */
sealed interface ClipResult {
    /** Both boxes empty: the whole video. */
    data object All : ClipResult

    data class Cut(val clip: Clip) : ClipResult

    /** A clip that can't be cut, and why. */
    sealed interface Invalid : ClipResult

    data class StartNotATime(val text: String) : Invalid

    data class EndNotATime(val text: String) : Invalid

    data object EndBeforeStart : Invalid

    data class StartPastEnd(val duration: Double) : Invalid
}

private val SECONDS_PART = Regex("""\d+(\.\d+)?""")
private val WHOLE_PART = Regex("""\d+""")

/** "80", "1:20", "1:02:03" or "1:20.5" as seconds; null when it isn't a time. */
fun parseTime(text: String): Double? {
    val parts = text.trim().split(':')
    if (parts.size > 3) return null
    val last = parts.lastIndex
    if (!parts.withIndex().all { (i, part) -> (if (i == last) SECONDS_PART else WHOLE_PART).matches(part) }) return null
    val numbers = parts.map { it.toDouble() }
    // after the first part, minutes and seconds stay under 60
    if (numbers.drop(1).any { it >= 60 }) return null
    return numbers.fold(0.0) { total, n -> total * 60 + n }
}

/**
 * The clip between two typed times. An empty start is the beginning, an empty end the end.
 * `duration`, in seconds, when the site gives it.
 */
fun parseClip(from: String, to: String, duration: Double? = null): ClipResult {
    if (from.isBlank() && to.isBlank()) return ClipResult.All
    // whole seconds, as the file name (clipLabel) shows them: two clips under a second apart would share a name,
    // and yt-dlp would hand back the first one instead of cutting the second
    fun whole(time: Double?): Double? = time?.let { Math.round(it).toDouble() }
    val start = if (from.isBlank()) 0.0 else whole(parseTime(from)) ?: return ClipResult.StartNotATime(from.trim())
    val end = if (to.isBlank()) null else whole(parseTime(to)) ?: return ClipResult.EndNotATime(to.trim())
    if (end != null && end <= start) return ClipResult.EndBeforeStart
    if (duration != null && duration != 0.0 && start >= duration) return ClipResult.StartPastEnd(duration)
    // an end past the video's own end just means to the end
    val toTheEnd = end == null || (duration != null && duration != 0.0 && end >= duration)
    return ClipResult.Cut(if (toTheEnd) Clip(start) else Clip(start, end))
}

private val HOURS = Regex("""^(\d+):(\d+):(\d+)$""")
private val MINUTES = Regex("""^(\d+):(\d+)$""")

/** The clip as it goes into a file name: "clip 1m20s-2m05s", "clip 1m20s-end". Windows allows no colon. */
fun clipLabel(clip: Clip): String {
    fun part(seconds: Double): String =
        formatDuration(seconds).ifEmpty { "0:00" }
            .replace(HOURS, "$1h$2m$3s")
            .replace(MINUTES, "$1m$2s")
    return "clip ${part(clip.start)}-${clip.end?.let(::part) ?: "end"}"
}

/** A clip from outside the program (a saved job, an intent): kept only if its numbers make sense. */
fun isValidClip(start: Double, end: Double?): Boolean =
    start.isFinite() && start >= 0 && (end == null || (end.isFinite() && end > start))
