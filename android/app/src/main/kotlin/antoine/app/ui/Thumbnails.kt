package antoine.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import antoine.core.readAtMost
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The picking screen's one thumbnail (docs/ANDROID-PLAN.md §3.7): HTTPS only, at most 2 MB, decoded near the size
 * it is shown at, kept in an 8 MB cache. One image per screen needs no image library.
 */
object Thumbnails {
    private const val MAX_BYTES = 2 shl 20
    private const val TIMEOUT_MS = 15_000

    private val cache = object : LruCache<String, Bitmap>(8 shl 20) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    /** Blocking: call it off the main thread. Null when the link isn't HTTPS, the image is too big, or it fails. */
    fun load(url: String, widthPx: Int): Bitmap? {
        cache.get(url)?.let { return it }
        if (!url.startsWith("https://")) return null
        val bytes = try {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
                connection.inputStream.use { it.readAtMost(MAX_BYTES + 1) }
            } finally {
                connection.disconnect()
            }
        } catch (ignored: IOException) {
            return null
        }
        if (bytes.size > MAX_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= widthPx) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        cache.put(url, bitmap)
        return bitmap
    }
}
