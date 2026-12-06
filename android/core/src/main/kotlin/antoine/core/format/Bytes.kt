package antoine.core.format

import java.util.Locale

/** "5.0 MB", "22 MB", "812 B"; empty when there is no size. Ports `formatBytes` (format.ts). */
fun formatBytes(bytes: Double): String {
    if (!bytes.isFinite() || bytes <= 0) return ""
    val units = listOf("B", "KB", "MB", "GB")
    var value = bytes
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    val number = if (value >= 10 || unit == 0) Math.round(value).toString() else String.format(Locale.ROOT, "%.1f", value)
    return "$number ${units[unit]}"
}
