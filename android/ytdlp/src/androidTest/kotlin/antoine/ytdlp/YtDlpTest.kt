package antoine.ytdlp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import antoine.core.DownloadEvent
import antoine.core.Failure
import antoine.core.FailureException
import antoine.core.flow.DownloadRequest
import antoine.core.ytdlp.BEST_CHOICE
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** The adapter in a real Android process, offline: yt-dlp's generic extractor fetches a file from a local server. */
@RunWith(AndroidJUnit4::class)
class YtDlpTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val work = File(context.cacheDir, "ytdlp-test")
    private val ytdlp = YtDlp(context, File(work, "info"))
    private lateinit var server: ServerSocket
    private lateinit var url: String

    @Before
    fun start() {
        work.deleteRecursively()
        // not getLoopbackAddress(): on Android that is ::1
        server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        url = "http://127.0.0.1:${server.localPort}/clip.mp4"
        thread(isDaemon = true) { serve() }
    }

    @After
    fun stop() {
        server.close()
        work.deleteRecursively()
    }

    @Test
    fun probesThenDownloadsFromTheSavedInfo() = runBlocking {
        val statuses = mutableListOf<String>()
        val probe = ytdlp.probe(url, null) { statuses += it }
        assertEquals("clip", probe.info.title)
        assertTrue("the probe reports its steps", statuses.isNotEmpty())

        val out = File(work, "out")
        val request = DownloadRequest(url, BEST_CHOICE, probe.infoJsonPath, playlist = false, items = null, clip = null)
        val events = ytdlp.download(request, out.path, null).toList()
        val files = events.filterIsInstance<DownloadEvent.File>()
        assertEquals(1, files.size)
        assertEquals(SIZE.toLong(), File(files[0].path).length())
        assertTrue(events.any { it is DownloadEvent.Progress })
    }

    @Test
    fun aMissingFileFailsWithYtDlpsWords() = runBlocking {
        val request = DownloadRequest(url.replace("clip", "gone"), BEST_CHOICE, null, false, null, null)
        try {
            ytdlp.download(request, File(work, "out").path, null).toList()
            fail("a 404 must fail the download")
        } catch (e: FailureException) {
            assertTrue(e.failure.toString(), (e.failure as Failure.Tool).message.contains("404"))
        }
    }

    @Test
    fun cancellingTheCollectorStopsYtDlp() = runBlocking {
        val request = DownloadRequest(url, BEST_CHOICE, null, false, null, null)
        val events = mutableListOf<DownloadEvent>()
        val job = launch { ytdlp.download(request, File(work, "out").path, null).collect { events += it } }
        while (events.none { it is DownloadEvent.Progress }) delay(10)
        job.cancel()
        job.join()
        assertTrue("no file is finished after a cancel", events.none { it is DownloadEvent.File })
    }

    /** One file, sent slowly enough (about 1.3 s) for a cancel to land mid-download; anything else is a 404. */
    private fun serve() {
        while (!server.isClosed) {
            val socket = runCatching { server.accept() }.getOrNull() ?: return
            thread(isDaemon = true) {
                socket.use {
                    val reader = it.getInputStream().bufferedReader()
                    val request = reader.readLine().orEmpty()
                    // skip the headers, up to the blank line
                    do {
                        val header = reader.readLine().orEmpty()
                    } while (header.isNotEmpty())
                    val out = it.getOutputStream()
                    if (!request.contains(" /clip.mp4 ")) {
                        out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        return@thread
                    }
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: $SIZE\r\nConnection: close\r\n\r\n".toByteArray())
                    if (request.startsWith("HEAD")) return@thread
                    val chunk = ByteArray(CHUNK)
                    repeat(SIZE / CHUNK) { _ ->
                        if (runCatching { out.write(chunk) }.isFailure) return@thread
                        Thread.sleep(10)
                    }
                }
            }
        }
    }

    private companion object {
        const val CHUNK = 32 * 1024
        const val SIZE = 128 * CHUNK
    }
}
