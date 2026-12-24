package antoine.core.flow

import antoine.core.Failure
import antoine.core.Fixtures
import antoine.core.SavedFile
import antoine.core.clip.Clip
import antoine.core.num
import antoine.core.obj
import antoine.core.str
import antoine.core.strOrNull
import antoine.core.ytdlp.RawFormat
import antoine.core.ytdlp.VideoInfo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class FlowTest {
    private val link = "https://youtu.be/abc"
    private val video = VideoInfo(title = "A video")

    private fun info(json: JsonObject) = VideoInfo.json.decodeFromJsonElement(VideoInfo.serializer(), json)

    private fun files(json: JsonElement?) = (json as JsonArray).map { SavedFile((it as JsonPrimitive).content) }

    private fun ints(json: JsonElement?) = (json as JsonArray).map { (it as JsonPrimitive).content.toInt() }

    private fun nameOf(phase: Phase) = when (phase) {
        is Phase.Input -> "input"
        is Phase.Probing -> "probing"
        Phase.Picking -> "picking"
        is Phase.Downloading -> "downloading"
        is Phase.Done -> "done"
        is Phase.Error -> "error"
    }

    /** What the fixture's steps need to remember: the effects the flow asked for, and what it reported. */
    private class Log {
        var state = FlowState()
        val discarded = mutableListOf<String>()
        val aborted = mutableListOf<Int>()
        val outcomes = mutableListOf<String>()
        var download: Effect.StartDownload? = null
    }

    private fun send(log: Log, event: Event) {
        val before = log.state.phase
        val transition = reduce(log.state, event)
        log.state = transition.state
        for (effect in transition.effects) {
            when (effect) {
                is Effect.DiscardInfo -> log.discarded += effect.path
                is Effect.Abort -> log.aborted += effect.run
                is Effect.StartDownload -> log.download = effect
                is Effect.StartProbe -> Unit
            }
        }
        val after = log.state.phase
        // the desktop tells its caller where the file went; here that is the Done screen
        if (before !is Phase.Done && after is Phase.Done) log.outcomes += after.files.last().location
    }

    private fun play(step: JsonObject, log: Log) {
        val run = log.state.run // the fixtures' events always come from the current run
        when (val name = step["event"]?.let { (it as JsonPrimitive).content }) {
            "Submit" -> send(log, Event.Submit(step.str("text")))
            "ProbeStatus" -> send(log, Event.ProbeStatus(run, step.str("status")))
            "Probed" -> send(log, Event.Probed(run, info(step.obj("info")!!), "info.json"))
            "Pick" -> send(
                log,
                Event.Pick(
                    step.num("index")!!.toInt(),
                    step.obj("clip")?.let { Clip(it.num("start")!!, it.num("end")) },
                    step["items"]?.let(::ints),
                ),
            )
            "Finished" -> send(log, Event.Finished(run, files(step["files"]), step.strOrNull("warning")?.let(Failure::Tool)))
            "Failed" -> send(log, Event.Failed(run, Failure.Tool(step.str("message"))))
            "Back" -> send(log, Event.Back)
            else -> error("unknown event: $name")
        }
    }

    private fun check(expect: JsonObject, log: Log) {
        val state = log.state
        val phase = expect["phase"]
        val want = if (phase is JsonPrimitive) phase.content else (phase as JsonObject).str("name")
        assertEquals(want, nameOf(state.phase), "phase")
        if (phase is JsonObject) checkWholePhase(phase, state.phase)
        expect.num("choices")?.let { assertEquals(it.toInt(), state.choices.size, "choices") }
        expect.strOrNull("urlInput")?.let { assertEquals(it, state.urlInput, "urlInput") }
        expect["history"]?.let { assertEquals((it as JsonArray).map { e -> (e as JsonPrimitive).content }, state.history, "history") }
        expect["outcomes"]?.let { assertEquals((it as JsonArray).map { o -> (o as JsonObject).str("filepath") }, log.outcomes, "outcomes") }
        expect["discarded"]?.let { assertEquals((it as JsonArray).map { e -> (e as JsonPrimitive).content }, log.discarded, "discarded") }
        if ((expect["aborted"] as? JsonPrimitive)?.boolean == true) {
            assertTrue(log.download?.run in log.aborted, "the running download was aborted")
        }
        expect.obj("download")?.let { checkDownload(it, log.download!!.request) }
    }

    private fun checkWholePhase(want: JsonObject, phase: Phase) {
        when (phase) {
            // the words of the warning are the app's; that there is one is the flow's
            is Phase.Input -> assertEquals(want.strOrNull("warning") != null, phase.warning != null)
            is Phase.Probing -> assertEquals(want.strOrNull("status"), phase.status)
            is Phase.Done -> {
                assertEquals(want.str("filepath"), phase.files.last().location)
                want["files"]?.let { assertEquals(files(it), phase.files) }
                assertEquals(want.strOrNull("warning")?.let(Failure::Tool), phase.warning)
            }
            is Phase.Error -> assertEquals(Failure.Tool(want.str("message")), phase.failure)
            else -> Unit
        }
    }

    /** `null` in the fixture means "not set". */
    private fun checkDownload(want: JsonObject, request: DownloadRequest) {
        for ((key, value) in want) {
            when (key) {
                "playlist" -> assertEquals(if (value is JsonNull) false else (value as JsonPrimitive).boolean, request.playlist, key)
                "items" -> assertEquals(if (value is JsonNull) null else ints(value), request.items, key)
                "clip" -> assertEquals(
                    if (value is JsonNull) null else (value as JsonObject).let { Clip(it.num("start")!!, it.num("end")) },
                    request.clip,
                    key,
                )
                else -> error("unknown download option in the fixture: $key")
            }
        }
    }

    @TestFactory
    fun `the flow's transitions`() = Fixtures.cases("flow.json", "cases").map { case ->
        dynamicTest(case.str("name")) {
            val log = Log()
            for (step in case["steps"] as JsonArray) {
                step as JsonObject
                if ("expect" in step) check(step.obj("expect")!!, log) else play(step, log)
            }
        }
    }

    // What follows has no desktop twin: the desktop guards with an AbortSignal per run,
    // here every event names its run and the reducer drops the ones from an old run.

    private fun probing(): Log = Log().also { send(it, Event.Submit(link)) }

    private fun picking(): Log = probing().also { send(it, Event.Probed(it.state.run, video, "info.json")) }

    @Test
    fun `a result from a cancelled run does not touch the run that replaced it`() {
        val log = probing()
        val old = log.state.run
        send(log, Event.Back)
        send(log, Event.Submit("https://youtu.be/second"))
        val current = log.state
        send(log, Event.Probed(old, video, "old-info.json"))
        send(log, Event.Failed(old, Failure.BotCheck))
        send(log, Event.ProbeStatus(old, "stale"))
        assertEquals(current, log.state)
        // the info file nobody waits for is still released
        assertEquals(listOf("old-info.json"), log.discarded)
    }

    @Test
    fun `a failure after a pick belongs to the download, a failure of the probe no longer does`() {
        val log = picking()
        val probeRun = log.state.run
        send(log, Event.Pick(0))
        send(log, Event.Failed(probeRun, Failure.BotCheck))
        assertEquals("downloading", nameOf(log.state.phase))
        send(log, Event.Failed(log.state.run, Failure.NoSpace))
        assertEquals(Phase.Error(Failure.NoSpace), log.state.phase)
    }

    @Test
    fun `a clip's size is its share of the video's`() {
        fun size(duration: Double?, clip: Clip?): Double? {
            val format = RawFormat(height = 720.0, vcodec = "avc1", acodec = "mp4a", filesize = 1000.0)
            val video = video.copy(duration = duration, formats = listOf(format))
            val log = Log()
            send(log, Event.Submit(link))
            send(log, Event.Probed(log.state.run, video))
            send(log, Event.Pick(0, clip))
            return log.download!!.request.choice.approxBytes
        }
        assertEquals(1000.0, size(100.0, null))
        assertEquals(100.0, size(100.0, Clip(10.0, 20.0)))
        assertEquals(250.0, size(100.0, Clip(75.0)), "no end means to the end")
        assertEquals(1000.0, size(null, Clip(10.0, 20.0)), "no length, so no share to work out")
    }

    @Test
    fun `a link shared while another run goes on replaces it and cleans up after it`() {
        val log = picking()
        send(log, Event.Submit("https://youtu.be/second"))
        assertEquals("probing", nameOf(log.state.phase))
        assertEquals(listOf("info.json"), log.discarded)
        // picking was not a running phase, so there was nothing to abort
        assertTrue(log.aborted.isEmpty())

        val busy = probing()
        send(busy, Event.Submit("https://youtu.be/second"))
        assertEquals(listOf(1), busy.aborted)
    }

    @Test
    fun `a bad link changes nothing unless the input screen is showing`() {
        val log = probing()
        val before = log.state
        send(log, Event.Submit("not a link"))
        assertEquals(before, log.state)
        assertEquals(Phase.Input(InputWarning.NotALink), reduce(FlowState(), Event.Submit("not a link")).state.phase)
    }

    @Test
    fun `a pick needs the picking screen and a choice that exists`() {
        val log = probing()
        send(log, Event.Pick(0))
        assertEquals("probing", nameOf(log.state.phase))
        val picked = picking()
        send(picked, Event.Pick(99))
        assertEquals(Phase.Picking, picked.state.phase)
        assertNull(picked.download)
    }

    @Test
    fun `going back from the picker releases the info file and empties the link box`() {
        val log = picking()
        send(log, Event.Back)
        assertEquals(listOf("info.json"), log.discarded)
        assertEquals("", log.state.urlInput)
        assertTrue(log.aborted.isEmpty())
        assertNull(log.state.info)
        assertTrue(log.state.choices.isEmpty())
    }

    @Test
    fun `a finish with no files is not a finish`() {
        val log = picking()
        send(log, Event.Pick(0))
        val before = log.state
        send(log, Event.Finished(log.state.run, emptyList()))
        assertEquals(before, log.state)
    }

    @Test
    fun `recent links come newest first, once each, and are capped`() {
        assertEquals(listOf("b", "a"), remember(listOf("a", "b"), "b"))
        assertEquals(listOf("new") + (1..9).map { "l$it" }, remember((1..10).map { "l$it" }, "new"))
        assertFalse(remember(listOf("a"), "a").size > 1)
    }
}
