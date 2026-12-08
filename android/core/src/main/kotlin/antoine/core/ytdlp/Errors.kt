package antoine.core.ytdlp

import antoine.core.Failure

private val BOT_CHECK = Regex("""Sign in to confirm you.{1,3}re not a bot""")
private val ERROR_PREFIX = Regex("""^ERROR:\s*(\[[^\]]+\]\s*)?""")
private val EXPIRED_LINK = Regex("""HTTP Error (403|410)\b""")
private val CONTROL_CHARS = Regex("[\u0000-\u001f\u007f-\u009f]")

// the socket's own words, as Python and Android's resolver give them; not every [Errno]: 28 is a full disk
private val NETWORK = Regex(
    "No address associated with hostname|Name or service not known|Temporary failure in name resolution|" +
        "Network is unreachable|Connection (reset|refused|aborted)|Remote end closed connection|timed out",
)

/** The last `ERROR:` line of yt-dlp's stderr, without its prefix and control characters; empty when there is none. */
fun cleanYtDlpError(stderr: String): String {
    val last = lastErrorLine(stderr) ?: return ""
    // the text can carry website-supplied escape sequences; scripted mode prints it raw
    return last.replace(ERROR_PREFIX, "").replace(CONTROL_CHARS, "")
}

/** What yt-dlp's stderr means. Ports `cleanYtDlpError`, `isBotCheck` and `isExpiredLinkError`. */
fun classify(stderr: String): Failure {
    val last = lastErrorLine(stderr)
    // the apostrophe arrives curly or mangled depending on the console code page
    if (last != null && BOT_CHECK.containsMatchIn(last)) return Failure.BotCheck
    val message = cleanYtDlpError(stderr)
    return when {
        EXPIRED_LINK.containsMatchIn(message) -> Failure.ExpiredLink
        NETWORK.containsMatchIn(message) -> Failure.Network(message)
        else -> Failure.Tool(message)
    }
}

private fun lastErrorLine(stderr: String): String? =
    stderr.split('\n').map { it.trim() }.lastOrNull { it.startsWith("ERROR:") }
