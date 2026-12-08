package antoine.core.ytdlp

import antoine.core.clip.Clip
import antoine.core.clip.clipLabel
import antoine.core.format.plainNumber

/**
 * title + id + height: two videos with the same title (or one video in two qualities) must not
 * share a name, or yt-dlp skips the download and hands back the old file. The height part drops out for audio.
 */
const val OUTPUT_TEMPLATE = "%(title).60s [%(id)s]%(height& {}p|)s.%(ext)s"

data class DownloadOptions(
    val url: String,
    val choice: Choice,
    val outDir: String,
    /** When set, reuse the probe's metadata instead of extracting again: starts much faster. */
    val infoJsonPath: String? = null,
    /** Download every video of a playlist link instead of just the one. */
    val playlist: Boolean = false,
    /** With `playlist`: only these videos, numbered from 1 in the playlist's order. */
    val items: List<Int>? = null,
    /** Save only this part of the video. */
    val clip: Clip? = null,
    val ffmpegLocation: String? = null,
    /**
     * Cut a clip at the times asked, re-encoding around the cuts. Android's ffmpeg has no video encoder, so there
     * the cuts land on the nearest keyframes instead.
     */
    val exactCuts: Boolean = true,
)

private val EXTENSION = Regex("""\.%\(ext\)s$""")

/**
 * The yt-dlp arguments for one download. Ports `downloadArgs` without the lines that only
 * the desktop needs: the app reads progress and file names from yt-dlp's Python hooks, not from printed lines.
 * Cookies are not here either: the bridge hands them over as a file.
 */
fun downloadArgs(opts: DownloadOptions): List<String> {
    val clip = opts.clip
    val template = opts.choice.template ?: OUTPUT_TEMPLATE
    // a literal % in the folder name must not start a template field (%% is a literal %)
    // a clip's name says which part it is, so it never takes the place of the whole video
    val name = if (clip == null) template else template.replace(EXTENSION) { " ${clipLabel(clip)}${it.value}" }
    val args = mutableListOf<String>()
    if (opts.infoJsonPath != null) args += listOf("--load-info-json", opts.infoJsonPath) else args += opts.url
    args += opts.choice.args
    args += if (opts.playlist) "--yes-playlist" else "--no-playlist"
    args += listOf("--no-warnings", "-o", opts.outDir.replace("%", "%%").trimEnd('/') + "/" + name)
    // only the part is fetched; with exactCuts, cuts land on keyframes made at the times asked, not the nearest ones
    if (clip != null) {
        args += listOf("--download-sections", "*${plainNumber(clip.start)}-${clip.end?.let(::plainNumber) ?: "inf"}")
        if (opts.exactCuts) args += "--force-keyframes-at-cuts"
    }
    if (opts.playlist && opts.items != null) args += listOf("--playlist-items", opts.items.joinToString(","))
    if (opts.ffmpegLocation != null) args += listOf("--ffmpeg-location", opts.ffmpegLocation)
    return args
}
