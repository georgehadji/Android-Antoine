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
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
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
    fun aClockSetBackDoesNotStopTheChecks() {
        assertTrue(asks())
        clock -= 50 * 24 * HOUR
        assertTrue(asks())
    }
}
