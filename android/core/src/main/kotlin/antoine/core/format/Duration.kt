package antoine.core.format

/** "3:20" or "1:02:03" for a length in seconds; empty when there is none. Ports `formatDuration` (format.ts). */
fun formatDuration(seconds: Double): String {
    if (!seconds.isFinite() || seconds <= 0) return ""
    val total = Math.round(seconds) // half up, as JavaScript's Math.round does for positive numbers
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val secs = total % 60
    val ss = secs.toString().padStart(2, '0')
    return if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:$ss" else "$minutes:$ss"
}
