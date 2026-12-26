package antoine.app

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URL
import java.net.URLStreamHandler
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

private const val HOUR = 3_600_000L

/** When the updater asks again after a check that failed. */
class UpdaterCheckTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val asked = AtomicInteger()
    private var clock = 100 * 24 * HOUR

    @Before
    fun start() {
        clear()
        // hangs up on every connection, so each check fails
        thread(isDaemon = true) {
            try {
                while (true) {
                    server.accept().close()
                    asked.incrementAndGet()
                }
            } catch (ignored: SocketException) {
                // the test is over
            }
        }
    }

    @After
    fun stop() {
        server.close()
        clear()
    }

    private fun clear() = context.getSharedPreferences("updates", Context.MODE_PRIVATE).edit().clear().commit()

    /** Whether a check at the clock's time reached the server. */
    private fun asks(): Boolean {
        val before = asked.get()
        Updater(context, betas = { true }, api = "https://127.0.0.1:${server.localPort}/", now = { clock }).checkIfDue()
        Thread.sleep(200)
        return asked.get() > before
    }

    @Test
    fun aFailedCheckIsTriedAgainAfterAnHour() {
        assertTrue(asks())
        clock += HOUR - 1
        assertEquals(false, asks())
        clock += 1
        assertTrue(asks())
    }

    @Test
    fun aCheckTheUserAsksForDoesNotWaitAndSaysItFailed() {
        assertTrue(asks())
        val before = asked.get()
        val updater = Updater(context, betas = { true }, api = "https://127.0.0.1:${server.localPort}/", now = { clock })
        assertEquals(false, updater.check())
        Thread.sleep(200)
        assertTrue(asked.get() > before)
    }

    @Test
    fun aSecondUpdateDoesNotStartWhileOneRuns() {
        // takes the connection and says nothing, so the first update hangs until the socket closes
        val connected = AtomicInteger()
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { silent ->
            val held = mutableListOf<Socket>()
            thread(isDaemon = true) {
                try {
                    while (true) {
                        held += silent.accept()
                        connected.incrementAndGet()
                    }
                } catch (ignored: SocketException) {
                    // the test is over
                }
            }
            val link = "https://127.0.0.1:${silent.localPort}/a.apk"
            val updater = Updater(context, betas = { true })
            repeat(2) { updater.start(Update("9.9.9", link, link)) }
            Thread.sleep(500)
            assertEquals(1, connected.get())
            assertTrue(updater.updating.value)
            held.forEach(Socket::close)
            runBlocking { withTimeout(5_000) { updater.updating.first { !it } } }
        }
    }

    @Test
    fun betasTurnedOffDuringACheckAreNotOffered() {
        var betas = true
        val updater = Updater(context, betas = { betas }, api = "canned://releases")
        answers = {
            // the user flips the switch while the first answer is on its way
            if (betas) {
                betas = false
                updater.forget()
            }
            """[{"tag_name":"android-v99.0.0-beta.1","prerelease":true}]"""
        }
        assertTrue(updater.check())
        assertEquals(null, updater.available.value)
        assertEquals(null, Updater(context, betas = { betas }).available.value)
    }

    @Test
    fun theUpdaterKeepsTheAnswerToACheck() = runBlocking {
        val updater = Updater(context, betas = { true }, api = "canned://releases")
        answers = { "[]" }
        updater.ask()
        withTimeout(5_000) { updater.asked.first { it == UpdateCheck.UpToDate } }
        updater.clearAsked()
        assertEquals(UpdateCheck.Idle, updater.asked.value)
        answers = { """[{"tag_name":"android-v99.0.0-beta.1","prerelease":true}]""" }
        updater.ask()
        withTimeout(5_000) { updater.asked.first { it == UpdateCheck.Found } }
        assertEquals("99.0.0-beta.1", updater.available.value?.version)
    }

    @Test
    fun aClockSetBackDoesNotStopTheChecks() {
        assertTrue(asks())
        clock -= 50 * 24 * HOUR
        assertTrue(asks())
    }

    private companion object {
        var answers: () -> String = { "[]" }

        init {
            // canned:// links answer with [answers]: a local https server would need a certificate the phone trusts
            URL.setURLStreamHandlerFactory { protocol ->
                if (protocol != "canned") return@setURLStreamHandlerFactory null
                object : URLStreamHandler() {
                    override fun openConnection(url: URL) = object : HttpURLConnection(url) {
                        override fun connect() = Unit

                        override fun disconnect() = Unit

                        override fun usingProxy() = false

                        override fun getResponseCode() = HTTP_OK

                        override fun getInputStream() = answers().byteInputStream()
                    }
                }
            }
        }
    }
}
