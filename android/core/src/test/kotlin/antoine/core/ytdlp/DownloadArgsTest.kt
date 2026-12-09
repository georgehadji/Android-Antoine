package antoine.core.ytdlp

import antoine.core.Fixtures
import antoine.core.clip.Clip
import antoine.core.num
import antoine.core.obj
import antoine.core.str
import antoine.core.strOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory

class DownloadArgsTest {
    private fun strings(json: kotlinx.serialization.json.JsonElement?): List<String> =
        (json as JsonArray).map { (it as JsonPrimitive).content }

    private fun optionsOf(json: JsonObject): DownloadOptions {
        val choice = json.obj("choice")!!
        return DownloadOptions(
            url = json.str("url"),
            choice = Choice(
                kind = if (choice.str("kind") == "audio") ChoiceKind.Audio else ChoiceKind.Video,
                args = strings(choice["args"]),
                template = choice.strOrNull("template"),
            ),
            outDir = json.str("outDir"),
            playlist = (json["playlist"] as? JsonPrimitive)?.boolean ?: false,
            items = (json["items"] as? JsonArray)?.map { (it as JsonPrimitive).content.toInt() },
            clip = json.obj("clip")?.let { Clip(it.num("start")!!, it.num("end")) },
        )
    }

    /** `part` appears in `args` as a run of arguments next to each other. */
    private fun containsRun(args: List<String>, part: List<String>) =
        args.windowed(part.size).any { it == part }

    @TestFactory
    fun `the arguments of one download`() = Fixtures.cases("download-args.json", "cases").map { c ->
        dynamicTest(c.str("name")) {
            val args = downloadArgs(optionsOf(c.obj("opts")!!))
            (c["has"] as? JsonArray)?.forEach { run ->
                assertTrue(containsRun(args, strings(run)), "missing ${strings(run)} in $args")
            }
            (c["hasNot"] as? JsonArray)?.forEach { arg ->
                assertFalse((arg as JsonPrimitive).content in args, "unexpected ${arg.content} in $args")
            }
            c.strOrNull("output")?.let { assertEquals(it, args[args.indexOf("-o") + 1]) }
        }
    }

    @org.junit.jupiter.api.Test
    fun `a probe's saved info replaces the link`() {
        val opts = DownloadOptions(url = "https://x", choice = BEST_CHOICE, outDir = "/out", infoJsonPath = "/cache/info.json")
        val args = downloadArgs(opts)
        assertEquals(listOf("--load-info-json", "/cache/info.json"), args.take(2))
        assertFalse("https://x" in args)
    }

    @org.junit.jupiter.api.Test
    fun `without exact cuts a clip cuts at keyframes`() {
        val opts = DownloadOptions(
            url = "https://x", choice = BEST_CHOICE, outDir = "/out",
            clip = antoine.core.clip.Clip(80.0, 125.0), exactCuts = false,
        )
        val args = downloadArgs(opts)
        assertEquals("*80-125", args[args.indexOf("--download-sections") + 1])
        assertFalse("--force-keyframes-at-cuts" in args)
    }
}
