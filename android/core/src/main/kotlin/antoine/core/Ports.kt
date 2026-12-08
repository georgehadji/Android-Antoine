package antoine.core

import antoine.core.flow.DownloadRequest
import antoine.core.ytdlp.ChoiceKind
import antoine.core.ytdlp.VideoInfo
import kotlinx.coroutines.flow.Flow

/**
 * The ports (docs/ANDROID-PLAN.md §2): what the app needs, as interfaces. `ytdlp` implements MediaSource and the
 * app's storage code implements FileStore. Paths are strings, so `core` stays free of I/O.
 */

/** What a probe learned. The full yt-dlp info is saved at [infoJsonPath], for the download to load. */
data class Probe(val info: VideoInfo, val infoJsonPath: String)

sealed interface DownloadEvent {
    /** [item] and [items] are set for a playlist: which video, numbered from 1, of how many. */
    data class Progress(
        val downloadedBytes: Long,
        val totalBytes: Long?,
        val bytesPerSecond: Double?,
        val item: Int? = null,
        val items: Int? = null,
    ) : DownloadEvent

    /** yt-dlp started a step after the download, by its postprocessor's name ("Merger", "ExtractAudio"). */
    data class Processing(val step: String) : DownloadEvent

    /** A finished file, after every step, still in the work folder. */
    data class File(val path: String) : DownloadEvent

    data class Warning(val message: String) : DownloadEvent
}

/** How a port says a probe or download failed with a known [Failure]. */
class FailureException(val failure: Failure) : Exception(failure.toString())

interface MediaSource {
    /** [onStatus] gets the extractor's steps, for the Probing screen. Throws [FailureException]. */
    suspend fun probe(url: String, cookies: String?, onStatus: (String) -> Unit): Probe

    /**
     * Downloads into [outDir]. The flow completes when every file is done and fails with [FailureException].
     * Cancelling the collector stops yt-dlp.
     */
    fun download(request: DownloadRequest, outDir: String, cookies: String?): Flow<DownloadEvent>
}

interface FileStore {
    /** Copies the finished file at [path] to where the user sees it (Downloads or Music). The caller deletes [path]. */
    suspend fun save(path: String, kind: ChoiceKind): SavedFile
}
