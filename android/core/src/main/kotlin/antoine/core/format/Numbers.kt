package antoine.core.format

/**
 * A number as JavaScript prints it in a command line: 80, not 80.0. yt-dlp is handed
 * `*80-125` and `height=1080`, and both sides of the app must write them the same way.
 */
fun plainNumber(value: Double): String =
    if (value == Math.rint(value) && Math.abs(value) < 1e15) value.toLong().toString() else value.toString()
