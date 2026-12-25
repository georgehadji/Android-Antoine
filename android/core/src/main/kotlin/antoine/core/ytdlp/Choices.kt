package antoine.core.ytdlp

import antoine.core.format.plainNumber
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What yt-dlp's `-J` prints about a link: only the fields the app reads. */
@Serializable
data class VideoInfo(
    /** "playlist" when the link names a whole list rather than one video. */
    @SerialName("_type") val type: String? = null,
    val title: String = "",
    val uploader: String? = null,
    val duration: Double? = null,
    @SerialName("webpage_url") val webpageUrl: String? = null,
    val thumbnail: String? = null,
    @SerialName("extractor_key") val extractorKey: String? = null,
    val formats: List<RawFormat>? = null,
    /** A playlist's videos, as the probe lists them (flat: title and length, no formats). */
    val entries: List<PlaylistEntry>? = null,
    /** The language spoken, when the site says ("en", "pt-BR"). */
    val language: String? = null,
    /** The uploader's subtitles by language key, each in every format the site has. */
    val subtitles: Map<String, List<SubtitleTrack>>? = null,
    /** The site's own speech recognition, and its machine translations. */
    @SerialName("automatic_captions") val automaticCaptions: Map<String, List<SubtitleTrack>>? = null,
) {
    companion object {
        /** yt-dlp's JSON is large and grows new fields: read what we know, skip the rest. */
        val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }
    }
}

@Serializable
data class PlaylistEntry(val title: String? = null, val duration: Double? = null)

@Serializable
data class SubtitleTrack(val name: String? = null)

@Serializable
data class RawFormat(
    @SerialName("format_id") val formatId: String = "",
    val ext: String? = null,
    val vcodec: String? = null,
    val acodec: String? = null,
    val height: Double? = null,
    val width: Double? = null,
    val abr: Double? = null,
    val tbr: Double? = null,
    val filesize: Double? = null,
    @SerialName("filesize_approx") val filesizeApprox: Double? = null,
)

enum class ChoiceKind { Video, Audio, Subtitles }

/**
 * One line of the picker. The label is built by the app from `height` and `approxBytes`,
 * in the user's language; `args` are yt-dlp's.
 */
@Serializable
data class Choice(
    val kind: ChoiceKind,
    val args: List<String>,
    /** yt-dlp's output template, when the file name should differ from a video's. */
    val template: String? = null,
    /** Video choices that name a height; null for "best available" and audio. */
    val height: Int? = null,
    /** About how big the download is, when a format said so. */
    val approxBytes: Double? = null,
    /** A subtitle choice's language, as the site names it; null for the others. */
    val track: String? = null,
    /** The subtitles come from speech recognition. */
    val automatic: Boolean = false,
)

private const val MAX_VIDEO_CHOICES = 8

/** What "best available" downloads: the highest quality, merged to mp4. Needs no probe. */
val BEST_CHOICE = Choice(ChoiceKind.Video, listOf("-f", "bv*+ba/b", "--merge-output-format", "mp4"))

val MP3_CHOICE = Choice(ChoiceKind.Audio, listOf("-f", "ba/b", "-x", "--audio-format", "mp3", "--audio-quality", "0"))

// a codec field says "none" (or says nothing) for a stream the format doesn't have
private fun has(codec: String?) = !codec.isNullOrEmpty() && codec != "none"

private fun sizeOf(f: RawFormat): Double? = f.filesize ?: f.filesizeApprox

// 0 and missing both mean "no size"
private fun Double?.orNone(): Double? = this?.takeIf { it != 0.0 }

/** The picker's lines: one per height, tallest first (at most 8), then mp3, then the subtitles. Ports `buildChoices`. */
fun buildChoices(info: VideoInfo): List<Choice> {
    val formats = info.formats.orEmpty()

    val bestAudio = formats
        .filter { has(it.acodec) && !has(it.vcodec) }
        .sortedByDescending { it.abr ?: it.tbr ?: 0.0 }
        .firstOrNull()
    val audioSize = bestAudio?.let(::sizeOf)

    val videos = formats.filter { has(it.vcodec) && (it.height ?: 0.0) != 0.0 }
    val heights = videos.map { it.height!! }.distinct().sortedDescending()

    val choices = mutableListOf<Choice>()
    for (height in heights.take(MAX_VIDEO_CHOICES)) {
        val best = videos.filter { it.height == height }.sortedByDescending(::scoreVideo).first()
        val videoSize = sizeOf(best).orNone()
        // no video size: show none, rather than the audio's size as if it were the whole download
        val size = if (videoSize != null) videoSize + (if (has(best.acodec)) 0.0 else audioSize ?: 0.0) else 0.0
        val h = plainNumber(height)
        choices += Choice(
            kind = ChoiceKind.Video,
            args = listOf("-f", "bv*[height=$h]+ba/b[height=$h]/bv*[height<=$h]+ba/b", "--merge-output-format", "mp4"),
            height = height.toInt(),
            approxBytes = size.takeIf { it > 0 },
        )
    }
    if (choices.isEmpty()) choices += BEST_CHOICE
    choices += MP3_CHOICE.copy(approxBytes = audioSize.orNone())
    subtitlesChoice(info)?.let { choices += it }
    return choices
}

/**
 * The subtitles in the video's own language: the uploader's if there are any, else the site's speech recognition
 * of the original audio (YouTube keys it `<lang>-orig`; its other automatic tracks are machine translations),
 * else the uploader's first. Ports the desktop's `captionsChoice`.
 */
private fun subtitlesChoice(info: VideoInfo): Choice? {
    val own = info.subtitles.orEmpty().filterKeys { it != "live_chat" }
    val auto = info.automaticCaptions.orEmpty()
    // by primary subtag: the video can say "en-US" while its track is keyed "en" (or "en-eEY6OEpapPo")
    val lang = info.language?.substringBefore('-')
    val inLanguage = { key: String -> key.substringBefore('-') == lang }
    val ownInLanguage = own.keys.find(inLanguage)
    val original = auto.keys.filter { it.endsWith("-orig") }
    val spoken = original.find(inLanguage) ?: original.firstOrNull() ?: auto.keys.find { it == lang }
    val key = ownInLanguage ?: spoken ?: own.keys.firstOrNull() ?: return null
    val automatic = ownInLanguage == null && spoken != null
    // keys can be opaque ("en-eEY6OEpapPo"); the site's track name reads better ("English")
    val name = (if (automatic) auto else own)[key]?.firstOrNull()?.name?.filterNot(Char::isISOControl)?.takeIf { it.isNotBlank() }
    return Choice(
        kind = ChoiceKind.Subtitles,
        args = listOf(
            "--skip-download",
            if (automatic) "--write-auto-subs" else "--write-subs",
            // it takes regular expressions; the key is matched as written
            "--sub-langs",
            key.replace(REGEX_SIGNS) { "\\" + it.value },
            // shortcut: a site without srt gives vtt, not converted; add ffmpeg's webvtt and srt parts in tools/ if asked
            "--sub-format",
            "srt/vtt/best",
        ),
        // yt-dlp still picks a video format, whose height would otherwise land in the name
        template = "%(title).60s [%(id)s].%(ext)s",
        track = name?.removeSuffix(" (Original)") ?: key.removeSuffix("-orig"),
        automatic = automatic,
    )
}

private val REGEX_SIGNS = Regex("""[.*+?^${'$'}{}()|\[\]\\]""")

private fun scoreVideo(f: RawFormat): Double {
    var score = f.tbr ?: 0.0
    // the label needs a size; YouTube's HLS formats have none and a nominal bitrate far above the real one
    if (sizeOf(f).orNone() != null) score += 20_000
    if (f.ext == "mp4") score += 10_000
    if (f.vcodec?.startsWith("avc") == true) score += 5_000
    return score
}
