package antoine.app

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import antoine.core.FileStore
import antoine.core.SavedFile
import antoine.core.ytdlp.ChoiceKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

internal val String.isSubtitles get() = endsWith(".srt") || endsWith(".vtt")

/** Opens a saved [file] in another app. The one place that says how: the screens and the notification both use it. */
internal fun viewIntent(resolver: ContentResolver, file: SavedFile): Intent {
    val uri = Uri.parse(file.location)
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    // few apps take .srt's type, and with only one Android opens it without asking; .vtt has no type in MediaStore.
    // Any text app reads both
    val type = if (name?.isSubtitles == true) "text/plain" else resolver.getType(uri)
    return Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

/**
 * Copies a finished file from the work folder to Download/Antoine (video) or Music/Antoine (audio), through
 * MediaStore, so no storage permission is needed (docs/ANDROID-PLAN.md §3.5). The entry stays pending until the
 * copy is whole, and is deleted if the copy fails: no half file shows up in the gallery. MediaStore renames a
 * duplicate ("name (1).mp4"), so a user's file is never replaced. The runner deletes the work folder after.
 */
class Saver(private val resolver: ContentResolver) : FileStore {
    @Suppress("TooGenericExceptionCaught") // any failure removes the half-written file, then rethrows
    override suspend fun save(path: String, kind: ChoiceKind): SavedFile = withContext(Dispatchers.IO) {
        val file = File(path)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension)
        // MediaStore's audio table takes only audio types; anything else goes to Downloads
        val (collection, folder) = if (kind == ChoiceKind.Audio && mime?.startsWith("audio/") == true) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_MUSIC
        } else {
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_DOWNLOADS
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime ?: "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Antoine")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(collection, values)) { "MediaStore refused ${file.name}" }
        try {
            val pfd = checkNotNull(resolver.openFileDescriptor(uri, "w")) { "MediaStore gave no file for ${file.name}" }
            FileInputStream(file).channel.use { from ->
                ParcelFileDescriptor.AutoCloseOutputStream(pfd).channel.use { to ->
                    // in the kernel, with no Java buffers
                    var done = 0L
                    while (done < from.size()) done += from.transferTo(done, from.size() - done, to)
                }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            // the copy's error is the one to report, not a failed cleanup's
            try {
                resolver.delete(uri, null, null)
            } catch (cleanup: Exception) {
                e.addSuppressed(cleanup)
            }
            throw e
        }
        SavedFile(uri.toString())
    }
}
