package antoine.core.ytdlp

import antoine.core.Fixtures
import antoine.core.format.formatBytes
import antoine.core.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest.dynamicTest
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
}
