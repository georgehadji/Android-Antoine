package antoine.core.ytdlp

import antoine.core.Fixtures
import antoine.core.format.formatBytes
import antoine.core.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class ChoicesTest {
    // "1080p · mp4 · ~22 MB", "best available · mp4", "audio only · mp3 · ~2.0 MB"
    private val labelPattern = Regex("""^(?:(\d+)p · mp4|best available · mp4|audio only · mp3)(?: · ~(.+))?$""")

    @TestFactory
    fun `the picker's lines`() = Fixtures.cases("choices.json", "cases").map { c ->
        dynamicTest(c.str("name")) {
            val info = VideoInfo.json.decodeFromJsonElement(VideoInfo.serializer(), c["info"] as JsonObject)
            val expected = (c["choices"] as JsonArray).map { it as JsonObject }
            val actual = buildChoices(info)
            assertEquals(expected.size, actual.size)
            expected.zip(actual).forEach { (want, got) ->
                // the app words the label itself; its parts are checked: height, size, kind, arguments
                val label = labelPattern.matchEntire(want.str("label")) ?: error("unexpected label: ${want.str("label")}")
                assertEquals(label.groupValues[1].toIntOrNull(), got.height, want.str("label"))
                assertEquals(label.groupValues[2], formatBytes(got.approxBytes ?: 0.0), want.str("label"))
                assertEquals(want.str("kind"), got.kind.name.lowercase())
                assertEquals((want["args"] as JsonArray).map { (it as kotlinx.serialization.json.JsonPrimitive).content }, got.args)
            }
        }
    }

    private fun subtitles(json: String) =
        buildChoices(VideoInfo.json.decodeFromString(VideoInfo.serializer(), json)).find { it.kind == ChoiceKind.Subtitles }

    private fun Choice.after(option: String) = args[args.indexOf(option) + 1]

    @Test
    fun `the uploader's subtitles in the video's language come first`() {
        val choice = subtitles("""{"language":"en","subtitles":{"de-DE":[],"en-GB":[]},"automatic_captions":{"en-orig":[]}}""")!!
        assertEquals("en-GB", choice.track)
        assertEquals(false, choice.automatic)
        assertEquals(listOf("--skip-download", "--write-subs", "--sub-langs", "en-GB"), choice.args.take(4))
        // "en-US" is spoken, the track is keyed "en"
        assertEquals("en", subtitles("""{"language":"en-US","subtitles":{"fr":[],"en":[]}}""")?.track)
    }

    @Test
    fun `without them, the speech recognition of the original audio, not a translation`() {
        val choice = subtitles("""{"language":"el","subtitles":{"de":[]},"automatic_captions":{"en":[],"el-orig":[],"el":[]}}""")!!
        assertEquals("el", choice.track)
        assertEquals(true, choice.automatic)
        assertEquals("el-orig", choice.after("--sub-langs"))
        assertTrue("--write-auto-subs" in choice.args)
    }

    @Test
    fun `with no language known, any original track, then the uploader's first`() {
        assertEquals("fr", subtitles("""{"automatic_captions":{"fr":[],"fr-orig":[]}}""")?.track)
        assertEquals("ja", subtitles("""{"subtitles":{"ja":[],"live_chat":[]}}""")?.track)
        assertNull(subtitles("""{"subtitles":{"live_chat":[]}}"""))
        assertNull(subtitles("{}"))
    }

    @Test
    fun `a track has the site's name, and its key is matched as written`() {
        assertEquals("English", subtitles("""{"language":"en","subtitles":{"en-eEY6OEpapPo":[{"name":"English"}]}}""")?.track)
        assertEquals("English", subtitles("""{"automatic_captions":{"en-orig":[{"name":"English (Original)"}]}}""")?.track)
        assertEquals("zh-Hans\\.x", subtitles("""{"subtitles":{"zh-Hans.x":[]}}""")?.after("--sub-langs"))
    }
}
