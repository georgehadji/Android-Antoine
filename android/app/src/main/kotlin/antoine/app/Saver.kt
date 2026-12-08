package antoine.app

import android.content.ContentResolver
import android.content.ContentValues
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import antoine.core.FileStore
import antoine.core.SavedFile
import antoine.core.ytdlp.ChoiceKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

/**
 * Moves a finished file from the work folder to Download/Antoine (video) or Music/Antoine (audio), through
 * MediaStore, so no storage permission is needed (docs/ANDROID-PLAN.md §3.5). The entry stays pending until the
 * copy is whole, and is deleted if the copy fails: no half file shows up in the gallery. MediaStore renames a
 * duplicate ("name (1).mp4"), so a user's file is never replaced.
 */
class Saver(private val resolver: ContentResolver) : FileStore {
    override suspend fun save(path: String, kind: ChoiceKind): SavedFile = withContext(Dispatchers.IO) {
        val file = File(path)
        val (collection, folder) = when (kind) {
            ChoiceKind.Video -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_DOWNLOADS
            ChoiceKind.Audio -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_MUSIC
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension) ?: "application/octet-stream")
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
            resolver.delete(uri, null, null)
            throw e
        }
        file.delete()
        SavedFile(uri.toString())
    }
}
