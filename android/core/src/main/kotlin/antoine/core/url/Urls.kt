package antoine.core.url

/** The site a link points at. Its name is shown from the app's `strings.xml`, by `key`. */
sealed interface Platform {
    data class Known(val key: String) : Platform

    /** A site we have no name for, shown by its host. */
    data class Generic(val host: String) : Platform

    /** Not a link at all. */
    data object Unknown : Platform
}

private val PLATFORMS = listOf(
    "youtube" to listOf("youtube.com", "youtu.be", "music.youtube.com"),
    "x" to listOf("x.com", "twitter.com"),
    "instagram" to listOf("instagram.com"),
    "threads" to listOf("threads.net", "threads.com"),
    "tiktok" to listOf("tiktok.com"),
    "vimeo" to listOf("vimeo.com"),
    "twitch" to listOf("twitch.tv"),
    "reddit" to listOf("reddit.com"),
    "facebook" to listOf("facebook.com", "fb.watch"),
)

// scheme://authority, and nothing in the link may be a space or a control character
private val LINK = Regex("""^(?i:https?)://([^/?#]*).*$""", RegexOption.DOT_MATCHES_ALL)
private val BLANK_OR_CONTROL = Regex("""[\s\u0000-\u001f\u007f]""")

/** The lowercase host of an http(s) link, or null when `input` is not one. */
private fun hostOf(input: String): String? {
    val link = input.trim()
    if (BLANK_OR_CONTROL.containsMatchIn(link)) return null
    val authority = LINK.matchEntire(link)?.groupValues?.get(1) ?: return null
    val hostAndPort = authority.substringAfterLast('@')
    // [::1]:8080 keeps its brackets; otherwise the port is what follows the last colon
    val host = if (hostAndPort.startsWith("[")) hostAndPort.substringBefore(']') + "]" else hostAndPort.substringBefore(':')
    return host.lowercase().ifEmpty { null }
}

/** True for an http or https link with a host. `file:`, `content:`, `intent:` and `javascript:` are not. */
fun isProbablyUrl(input: String): Boolean = hostOf(input) != null

/** Which site a link is from, by host: `music.youtube.com` and `youtu.be` are YouTube, `notyoutube.com` is not. */
fun detectPlatform(url: String): Platform {
    val host = hostOf(url) ?: return Platform.Unknown
    for ((key, hosts) in PLATFORMS) {
        if (hosts.any { host == it || host.endsWith(".$it") }) return Platform.Known(key)
    }
    return Platform.Generic(host)
}

/** Shared text is untrusted: only this much of it is read. */
const val MAX_SHARED_TEXT = 4096

private val CANDIDATE = Regex("""(?i)https?://\S+""")
private const val TRAILING_PUNCTUATION = ".,;:!?'\")]}>"

/**
 * The first http(s) link in shared text (a title, a line break, a link: what the YouTube app sends),
 * or null. Reads at most 4 KB; trailing punctuation that belongs to the sentence is dropped.
 */
fun firstUrl(sharedText: String): String? =
    CANDIDATE.findAll(sharedText.take(MAX_SHARED_TEXT))
        .map { it.value.trimEnd { c -> c in TRAILING_PUNCTUATION } }
        .firstOrNull { isProbablyUrl(it) }
