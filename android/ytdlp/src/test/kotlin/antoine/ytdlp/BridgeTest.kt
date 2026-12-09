package antoine.ytdlp

import antoine.core.DownloadEvent
import antoine.core.Failure
import antoine.core.flow.DownloadRequest
import antoine.core.ytdlp.MP3_CHOICE
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class BridgeTest {
    private val tools = toolArgs("/lib", "/cache")
    private val request = DownloadRequest("-x", MP3_CHOICE, null, playlist = false, items = null, clip = null)

    @Test
    fun `the tools are our two executables and a cache folder`() {
        assertEquals(
            listOf("--js-runtimes", "quickjs:/lib/libqjs.so", "--ffmpeg-location", "/lib/libffmpeg.so", "--cache-dir", "/cache"),
            tools,
        )
    }

    @Test
    fun `a link goes last after the separator, even one that looks like an option`() {
        assertEquals(listOf("--", "-x"), probeArgv("-x", tools).takeLast(2))
        val argv = downloadArgv(request, "/out", tools)
        assertEquals(listOf("--", "-x"), argv.takeLast(2))
        assertEquals(2, argv.count { it == "-x" }, "the mp3 choice's own -x, then the link")
    }

    @Test
    fun `a download from the probe's info names no link`() {
        val argv = downloadArgv(request.copy(infoJsonPath = "/work/info.json"), "/out", tools)
        assertEquals(listOf("--load-info-json", "/work/info.json"), argv.take(2))
        assertEquals(tools, argv.takeLast(tools.size))
    }

    @Test
    fun `a playlist downloads by its link, since its info file has no entries`() {
        val argv = downloadArgv(request.copy(url = "https://a/list", infoJsonPath = "/work/info.json", playlist = true), "/out", tools)
        assertEquals(listOf("--", "https://a/list"), argv.takeLast(2))
        assertEquals(false, "--load-info-json" in argv)
    }

    @Test
    fun `events become download events or probe status`() {
        assertEquals(
            Bridged.Event(DownloadEvent.Progress(1024, 2048, 51.5, item = 2, items = 3)),
            parseEvent("""{"type":"progress","downloaded":1024,"total":2048.0,"speed":51.5,"item":2,"items":3}"""),
        )
        assertEquals(
            Bridged.Event(DownloadEvent.Progress(0, null, null)),
            parseEvent("""{"type":"progress","downloaded":0,"total":null,"speed":null,"item":null,"items":null}"""),
        )
        assertEquals(Bridged.Event(DownloadEvent.Processing("Merger")), parseEvent("""{"type":"processing","step":"Merger"}"""))
        assertEquals(Bridged.Event(DownloadEvent.File("/out/a.mp4")), parseEvent("""{"type":"file","path":"/out/a.mp4"}"""))
        assertEquals(
            Bridged.Status("[youtube] x: Downloading webpage"),
            parseEvent("""{"type":"status","text":"[youtube] x: Downloading webpage"}"""),
        )
        assertNull(parseEvent("""{"type":"something new"}"""))
    }

    @Test
    fun `results become info, a classified failure, or a cancel`() {
        val ok = parseOutcome("""{"info":{"title":"clip","formats":[{"format_id":"0","ext":"mp4"}],"new_field":1}}""")
        assertEquals("clip", (ok as Outcome.Ok).info?.title)
        assertEquals(Outcome.Ok(null), parseOutcome("{}"))
        assertEquals(Outcome.Cancelled, parseOutcome("""{"cancelled":true}"""))
        assertEquals(
            Outcome.Failed(Failure.BotCheck),
            parseOutcome("""{"error":"ERROR: [youtube] x: Sign in to confirm you're not a bot"}"""),
        )
        assertEquals(Outcome.Failed(Failure.ExpiredLink), parseOutcome("""{"error":"ERROR: unable to download: HTTP Error 403: Forbidden"}"""))
    }
}
