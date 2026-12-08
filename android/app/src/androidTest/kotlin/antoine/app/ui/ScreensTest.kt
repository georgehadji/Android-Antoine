package antoine.app.ui

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import antoine.app.Job
import antoine.app.JobState
import antoine.app.Waiting
import antoine.core.Failure
import antoine.core.flow.DownloadRequest
import antoine.core.flow.Event
import antoine.core.flow.FlowState
import antoine.core.flow.InputWarning
import antoine.core.flow.Phase
import antoine.core.ytdlp.Choice
import antoine.core.ytdlp.ChoiceKind
import antoine.core.ytdlp.VideoInfo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** The stateless screen with fake actions: what each phase shows and what each control sends. */
class ScreensTest {
    @get:Rule
    val rule = createComposeRule()

    private val events = mutableListOf<Event>()
    private var input = ""
    private var retries = 0
    private var allowed = 0
    private val actions = Actions({ events += it }, { input = it }, { retries++ }, { allowed++ })

    private val video = Choice(ChoiceKind.Video, listOf("-f", "18"), height = 360, approxBytes = 29e6)
    private val audio = Choice(ChoiceKind.Audio, listOf("-x"))

    private fun show(state: FlowState, job: Job? = null, refused: Boolean = false) =
        rule.setContent { AntoineTheme { Screen(state, job, refused, actions) } }

    @Test
    fun typingAndGoSubmitTheBox() {
        show(FlowState(urlInput = "https://x.com/a/status/1", history = listOf("https://www.youtube.com/watch?v=abc")))
        rule.onNodeWithText("Video link").performTextInput("z")
        // the cursor starts at the front
        assertEquals("zhttps://x.com/a/status/1", input)
        rule.onNodeWithText("Go").performClick()
        rule.onNodeWithText("youtube.com/watch?v=abc").performClick()
        assertEquals(listOf(Event.Submit("https://x.com/a/status/1"), Event.Submit("https://www.youtube.com/watch?v=abc")), events)
    }

    @Test
    fun notALinkIsSaid() {
        show(FlowState(phase = Phase.Input(InputWarning.NotALink), urlInput = "hello"))
        rule.onNodeWithText("That doesn’t look like a link.").assertExists()
    }

    @Test
    fun pickingSendsTheTickedChoice() {
        show(FlowState(phase = Phase.Picking, info = VideoInfo(title = "A video", uploader = "Someone"), choices = listOf(video, audio)))
        rule.onNodeWithText("360p", substring = true).assertIsSelected()
        rule.onNodeWithText("MP3").performClick()
        rule.onNodeWithText("MP3").assertIsSelected()
        rule.onNodeWithText("Download").performScrollTo().performClick()
        assertEquals(listOf(Event.Pick(1)), events)
    }

    @Test
    fun waitingForWifiOffersMobileData() {
        val request = DownloadRequest("https://a", video, null, playlist = false, items = null, clip = null)
        val job = Job("1", request, "A video", JobState.Running(waiting = Waiting.Wifi), since = 0)
        show(FlowState(phase = Phase.Downloading(video, false), url = "https://a"), job, refused = true)
        rule.onNodeWithText("Waiting for Wi-Fi").assertExists()
        rule.onNodeWithText("Android didn’t let the download start. It starts when you open Antoine again.").assertExists()
        rule.onNodeWithText("Use mobile data").performClick()
        assertEquals(1, allowed)
    }

    @Test
    fun anErrorSaysWhyAndRetries() {
        show(FlowState(phase = Phase.Error(Failure.BotCheck)))
        rule.onNodeWithText("Couldn’t get that video").assertExists()
        rule.onNodeWithText("YouTube is asking", substring = true).assertExists()
        rule.onNodeWithText("Try again").performClick()
        rule.onNodeWithText("Back").performClick()
        assertEquals(1, retries)
        assertEquals(listOf<Event>(Event.Back), events)
    }
}
