package antoine.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import antoine.core.readAtMost
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

/** The video's picture. Its place is kept while it loads, so nothing jumps. [badge]: its length. */
@Composable
internal fun Thumbnail(url: String, badge: String? = null) {
    val width = with(LocalDensity.current) { COLUMN.roundToPx() }
    val bitmap by produceState<Bitmap?>(null, url) { value = withContext(Dispatchers.IO) { Thumbnails.load(url, width) } }
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(CardShape).background(MaterialTheme.colorScheme.secondaryContainer)) {
        // decorative: the title next to it says what it is
        Crossfade(bitmap, label = "thumbnail") { picture ->
            if (picture != null) Image(picture.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        if (badge != null) {
            Text(
                badge,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(10.dp)
                    .background(Color.Black.copy(alpha = 0.72f), CircleShape)
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            )
        }
    }
}
