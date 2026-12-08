package antoine.ytdlp

import antoine.core.DownloadEvent
import antoine.core.Failure
import antoine.core.flow.DownloadRequest
import antoine.core.ytdlp.DownloadOptions
import antoine.core.ytdlp.VideoInfo
import antoine.core.ytdlp.classify
import antoine.core.ytdlp.downloadArgs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The plain parts of the adapter: the argv it builds and the JSON the bridge sends back. No Android, no Python. */

/** Where yt-dlp finds our two executables and keeps its cache (the default ~/.cache does not exist on Android). */
internal fun toolArgs(nativeDir: String, cacheDir: String) = listOf(
    "--js-runtimes", "quickjs:$nativeDir/libqjs.so",
    "--ffmpeg-location", "$nativeDir/libffmpeg.so",
    "--cache-dir", cacheDir,
)

/** The desktop's probe, without -J: the bridge reads the info itself. The link goes last, after "--". */
internal fun probeArgv(url: String, tools: List<String>) =
    listOf("--no-playlist", "--flat-playlist", "--no-warnings") + tools + listOf("--", url)

internal fun downloadArgv(request: DownloadRequest, outDir: String, tools: List<String>): List<String> {
    val args = downloadArgs(
        DownloadOptions(
            url = request.url,
            choice = request.choice,
            outDir = outDir,
            // yt-dlp drops a playlist's entries when it loads an info file, so a playlist goes by its link
            infoJsonPath = request.infoJsonPath.takeUnless { request.playlist },
            playlist = request.playlist,
            items = request.items,
            clip = request.clip,
            // our ffmpeg copies video and has no encoder to re-cut it
            exactCuts = false,
        ),
    )
    if (args.first() == "--load-info-json") return args + tools
    // core puts the link first; it goes last, after "--", so a link can never be read as an option
    check(args.first() == request.url) { "downloadArgs no longer starts with the link" }
    return args.drop(1) + tools + listOf("--", request.url)
}

internal sealed interface Bridged {
    data class Status(val text: String) : Bridged

    data class Event(val event: DownloadEvent) : Bridged
}

internal fun parseEvent(text: String): Bridged? {
    val o = Json.parseToJsonElement(text).jsonObject
    return when (o.string("type")) {
        "progress" -> Bridged.Event(
            DownloadEvent.Progress(
                downloadedBytes = o.number("downloaded")?.toLong() ?: 0,
                totalBytes = o.number("total")?.toLong(),
                bytesPerSecond = o.number("speed"),
                item = o.number("item")?.toInt(),
                items = o.number("items")?.toInt(),
            ),
        )
        "processing" -> Bridged.Event(DownloadEvent.Processing(o.string("step").orEmpty()))
        "file" -> o.string("path")?.let { Bridged.Event(DownloadEvent.File(it)) }
        "warning" -> Bridged.Event(DownloadEvent.Warning(o.string("text").orEmpty()))
        "status" -> Bridged.Status(o.string("text").orEmpty())
        else -> null
    }
}

internal sealed interface Outcome {
    /** [info] is set for a probe. */
    data class Ok(val info: VideoInfo?) : Outcome

    data class Failed(val failure: Failure) : Outcome

    data object Cancelled : Outcome
}

internal fun parseOutcome(text: String): Outcome {
    val o = Json.parseToJsonElement(text).jsonObject
    return when {
        o["cancelled"] != null -> Outcome.Cancelled
        o["error"] != null -> Outcome.Failed(classify(o.string("error").orEmpty()))
        else -> Outcome.Ok(o["info"]?.let { VideoInfo.json.decodeFromJsonElement(VideoInfo.serializer(), it) })
    }
}

private fun JsonObject.string(key: String) = this[key]?.jsonPrimitive?.contentOrNull

private fun JsonObject.number(key: String) = this[key]?.jsonPrimitive?.doubleOrNull
