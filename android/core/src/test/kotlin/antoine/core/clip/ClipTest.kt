package antoine.core.clip

import antoine.core.Fixtures
import antoine.core.isNullOrAbsent
import antoine.core.num
import antoine.core.obj
import antoine.core.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory

class ClipTest {
    private fun clipOf(json: JsonObject) = Clip(json.num("start")!!, json.num("end"))

    @TestFactory
    fun `parseTime`() = Fixtures.cases("clip.json", "parseTime").map { c ->
        dynamicTest("'${c.str("text")}'") {
            assertEquals(c.num("seconds"), parseTime(c.str("text")))
        }
    }

    @TestFactory
    fun `parseClip`() = Fixtures.cases("clip.json", "parseClip").map { c ->
        dynamicTest(c.str("name")) {
            val result = parseClip(c.str("from"), c.str("to"), c.num("duration"))
            val kind = c["error"]?.let { (it as JsonPrimitive).content }
            if (kind == null) {
                val expected = c.obj("clip")?.let { ClipResult.Cut(clipOf(it)) } ?: ClipResult.All
                assertEquals(expected, result)
            } else {
                // the desktop's wording is not tested here: the app keeps its own in strings.xml
                assertEquals(kind, kindOf(result))
            }
        }
    }

    @TestFactory
    fun `clipLabel`() = Fixtures.cases("clip.json", "clipLabel").map { c ->
        dynamicTest(c.str("label")) {
            assertEquals(c.str("label"), clipLabel(clipOf(c.obj("clip")!!)))
        }
    }

    @TestFactory
    fun `a clip from outside is kept only when its numbers make sense`() = Fixtures.cases("clip.json", "isClip").map { c ->
        dynamicTest(c["value"].toString()) {
            // the JSON shape is checked here; the numbers by the function under test
            val value = c["value"]
            val start = (value as? JsonObject)?.get("start")
            val end = (value as? JsonObject)?.get("end")
            val shapeOk = start is JsonPrimitive && !start.isString && (end.isNullOrAbsent() || (end is JsonPrimitive && !end.isString))
            val actual = shapeOk && isValidClip(c.obj("value")!!.num("start")!!, c.obj("value")!!.num("end"))
            assertEquals(c["ok"].toString().toBoolean(), actual)
        }
    }

    private fun kindOf(result: ClipResult): String = when (result) {
        ClipResult.All, is ClipResult.Cut -> "none"
        is ClipResult.StartNotATime -> "startNotATime"
        is ClipResult.EndNotATime -> "endNotATime"
        ClipResult.EndBeforeStart -> "endBeforeStart"
        is ClipResult.StartPastEnd -> "startPastEnd"
    }
}
