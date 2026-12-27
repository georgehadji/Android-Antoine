package antoine.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.core.content.IntentCompat
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

/** Where a report goes: an email to POLYTONIK, or the share sheet on a phone with no email app. */
class DiagnosticsTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    private class Recorder(base: Context, private val hasEmail: Boolean) : ContextWrapper(base) {
        val started = mutableListOf<Intent>()

        override fun startActivity(intent: Intent) {
            if (intent.action == Intent.ACTION_SENDTO && !hasEmail) throw ActivityNotFoundException()
            started += intent
        }
    }

    private fun send(hasEmail: Boolean): Intent =
        Recorder(app, hasEmail).also { Diagnostics(app) { null }.sendReport(it, "the report") }.started.single()

    @Test
    fun aReportOpensAsAnEmailToPolytonik() {
        val mail = send(hasEmail = true)
        assertEquals("mailto:hello@polytonik.co", mail.dataString)
        assertEquals("the report", mail.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test
    fun withNoEmailAppItGoesToTheShareSheet() {
        val chooser = send(hasEmail = false)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val shared = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals("the report", shared.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(listOf("hello@polytonik.co"), shared.getStringArrayExtra(Intent.EXTRA_EMAIL)!!.toList())
    }
}
