package antoine.app

import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.platform.app.InstrumentationRegistry
import antoine.core.ytdlp.ChoiceKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class SaverTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun savedSubtitlesOpenAsText() = runBlocking {
        for (name in listOf("antoine-test.srt", "antoine-test.vtt")) {
            val file = File(context.cacheDir, name).apply { writeText("1") }
            val saved = Saver(context.contentResolver).save(file.path, ChoiceKind.Subtitles)
            try {
                assertEquals(name, "text/plain", viewIntent(context.contentResolver, saved).type)
                val columns = arrayOf(OpenableColumns.DISPLAY_NAME)
                context.contentResolver.query(Uri.parse(saved.location), columns, null, null, null)!!.use {
                    it.moveToFirst()
                    assertEquals(name, it.getString(0))
                }
            } finally {
                context.contentResolver.delete(Uri.parse(saved.location), null, null)
                file.delete()
            }
        }
    }
}
