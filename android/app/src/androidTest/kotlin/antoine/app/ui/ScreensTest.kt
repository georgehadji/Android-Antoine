package antoine.app.ui

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import antoine.app.Job
import antoine.app.JobState
import antoine.app.Quality
import antoine.app.Theme
import antoine.app.UpdateCheck
import antoine.app.Waiting
import antoine.core.Failure
import antoine.core.SavedFile
import antoine.core.Step
import antoine.core.clip.Clip
import antoine.core.flow.DownloadRequest
import antoine.core.flow.Event
import antoine.core.flow.FlowState
import antoine.core.flow.InputWarning
import antoine.core.flow.Phase
import antoine.core.ytdlp.Choice
import antoine.core.ytdlp.ChoiceKind
import antoine.core.ytdlp.PlaylistEntry
import antoine.core.ytdlp.VideoInfo
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The stateless screen with fake actions: what each phase shows and what each control sends. */
class ScreensTest {
    @get:Rule
    val rule = createComposeRule()

    // touch targets, contrast, labels: every test fails on an accessibility problem it meets (§7.3)
    @Before
    fun checks() = rule.enableAccessibilityChecks()

    private val events = mutableListOf<Event>()
    private var input = ""
    private var retries = 0
    private var allowed = 0
    private var signIns = 0
    private var settings = 0
    private val actions = Actions({ events += it }, { input = it }, { retries++ }, { allowed++ }, { signIns++ }, { settings++ })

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
    fun theSettingsIconSaysItsNameToAScreenReader() {
        show(FlowState())
        rule.onNodeWithText("Settings").assertDoesNotExist()
        rule.onNodeWithContentDescription("Settings").performClick()
        assertEquals(1, settings)
    }

    @Test
    fun goWaitsForALink() {
        show(FlowState())
        rule.onNodeWithText("Go").assertIsNotEnabled()
        rule.onNodeWithText("Paste").assertIsEnabled()
    }

    @Test
    fun theStartScreenShowsARunningDownload() {
        val request = DownloadRequest("https://a", video, null, playlist = false, items = null, clip = null)
        val running = Job("run", request, "Running one", JobState.Running(waiting = Waiting.Wifi), since = 2)
        val saved = Job("done", request, "Saved one", JobState.Done(listOf(SavedFile("content://media/external/video/media/1"))), since = 1)
        val sent = mutableListOf<String>()
        val jobActions = JobActions(onCancel = { sent += "cancel $it" }, onAllowMobileData = { sent += "allow $it" })
        rule.setContent {
            AntoineTheme { Screen(FlowState(), null, false, Actions({}, {}, {}, {}, jobs = jobActions), jobs = listOf(running, saved)) }
        }
        rule.onNodeWithText("Running one").performScrollTo().assertExists()
        rule.onNodeWithText("Use mobile data").performScrollTo().performClick()
        rule.onNodeWithText("Cancel").performScrollTo().performClick()
        rule.onNodeWithText("Saved one").performScrollTo().assertHasClickAction()
        // a screen reader says which download a button is for
        rule.onNodeWithContentDescription("Share, Saved one").assertExists()
        rule.onNodeWithContentDescription("Cancel, Running one").assertExists()
        assertEquals(listOf("allow run", "cancel run"), sent)
    }

    @Test
    fun openingOrSharingADeletedFileKeepsTheAppRunning() {
        val request = DownloadRequest("https://a", video, null, playlist = false, items = null, clip = null)
        val gone = SavedFile("content://media/external_primary/downloads/999999999")
        rule.setContent { AntoineTheme { JobCard(Job("a", request, "One", JobState.Done(listOf(gone)), since = 1), JobActions()) } }
        rule.onNodeWithText("One").performClick().assertIsDisplayed()
        rule.onNodeWithContentDescription("Share, One").performClick()
    }

    @Test
    fun endedDownloadsLeaveTheListAndAPlaylistShowsItsFiles() {
        val request = DownloadRequest("https://a", video, null, playlist = false, items = null, clip = null)
        val files = listOf(SavedFile("content://a/1"), SavedFile("content://a/2"))
        val jobs = listOf(
            Job("run", request, "Running one", JobState.Running(downloaded = 1), since = 4),
            Job("list", request, "Playlist one", JobState.Done(files), since = 3),
            Job("one", request, "Saved one", JobState.Done(files.take(1)), since = 2),
            Job("bad", request, "Failed one", JobState.Failed(Failure.Network("x")), since = 1),
        )
        val sent = mutableListOf<String>()
        val actions = JobActions(onRemove = { sent += "remove $it" }, onClear = { sent += "clear" }, onShow = { sent += "show $it" })
        rule.setContent { AntoineTheme { JobsPane(jobs, actions) } }
        rule.onNodeWithContentDescription("Remove, Running one").assertDoesNotExist()
        for (title in listOf("Playlist one", "Saved one", "Failed one")) {
            rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("Remove, $title"))
            rule.onNodeWithContentDescription("Remove, $title").performClick()
        }
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Clear finished"))
        rule.onNodeWithText("Clear finished").performClick()
        rule.onNodeWithText("Playlist one").performClick()
        assertEquals(listOf("remove list", "remove one", "remove bad", "clear", "show list"), sent)
    }

    @Test
    fun aRunningDownloadSaysItsStepSpeedAndTimeInPlainWords() {
        var state by mutableStateOf(JobState.Running(downloaded = 20L shl 20, total = 80L shl 20, bytesPerSecond = 2.0 * (1 shl 20)))
        val request = DownloadRequest("https://a", video, null, playlist = false, items = null, clip = null)
        rule.setContent { AntoineTheme { JobCard(Job("a", request, "One", state, since = 1), JobActions()) } }
        rule.onNodeWithText("20 MB of 80 MB · 2.0 MB/s · 30 s left").assertExists()
        // the time left of one video isn't the playlist's
        state = state.copy(item = 3, items = 12)
        rule.onNodeWithText("Video 3 of 12 · 20 MB of 80 MB · 2.0 MB/s").assertExists()
        for ((step, words) in listOf(Step.Joining to "Joining picture and sound…", Step.MakingMp3 to "Making the MP3…", Step.Finishing to "Finishing…")) {
            state = JobState.Running(step = step)
            rule.onNodeWithText(words).assertExists()
        }
        state = JobState.Running(waiting = Waiting.Stalled)
        rule.onNodeWithText("The download stalled. Trying again…").assertExists()
        // a screen reader must not read every tick (§7.3)
        rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)).assertDoesNotExist()
    }

    @Test
    fun aSavedPlaylistIsOneListWithoutBigButtons() {
        show(FlowState(phase = Phase.Done(listOf(SavedFile("content://a/1"), SavedFile("content://a/2")))))
        rule.onNodeWithText("Open").assertDoesNotExist()
        rule.onNodeWithText("2").performScrollTo().assertHasClickAction()
        rule.onNodeWithContentDescription("Share, 1").assertExists()
    }

    @Test
    fun aPhoneOnItsSideShowsTheTitleAndAChoiceBesideThePicture() {
        val info = VideoInfo(title = "One", duration = 60.0, thumbnail = "http://127.0.0.1:1/none.jpg")
        val low = object : WindowInfo {
            override val isWindowFocused = true
            override val containerDpSize = DpSize(800.dp, 400.dp)
        }
        rule.setContent {
            AntoineTheme {
                CompositionLocalProvider(LocalWindowInfo provides low) {
                    Box(Modifier.size(400.dp, 340.dp)) {
                        val state = FlowState(phase = Phase.Picking, url = "https://a", info = info, choices = listOf(video, audio))
                        PickingPane(state, rememberPickForm(state, Quality.Best), {}, {})
                    }
                }
            }
        }
        rule.onNodeWithText("One").assertIsDisplayed()
        rule.onNodeWithText("360p", substring = true).assertIsDisplayed()
    }

    @Test
    fun aDownloadOfUnknownSizeHasABarInTheList() {
        val request = DownloadRequest("https://a", video, null, playlist = false, items = null, clip = null)
        var waiting by mutableStateOf<Waiting?>(null)
        rule.setContent {
            val job = Job("a", request, "One", JobState.Running(downloaded = 5, waiting = waiting), since = 1)
            AntoineTheme { JobCard(job, JobActions()) }
        }
        rule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertIsDisplayed()
        waiting = Waiting.Network
        rule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertDoesNotExist()
    }

    @Test
    fun checkingALinkHidesTheToolsOwnWords() {
        show(FlowState(phase = Phase.Probing("[generic] a: Downloading webpage"), url = "https://a"))
        rule.onNodeWithText("Looking at the link…").assertExists()
        rule.onNodeWithText("generic", substring = true).assertDoesNotExist()
    }

    @Test
    fun aToolsErrorIsPlainWithItsOwnWordsBehindDetails() {
        show(FlowState(phase = Phase.Error(Failure.Tool("a: HTTP Error 404: Not Found"))))
        rule.onNodeWithText("There’s no video at this link. It may be private or removed.").assertExists()
        rule.onNodeWithText("404", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Details").performClick()
        rule.onNodeWithText("a: HTTP Error 404: Not Found").assertExists()
    }

    @Test
    fun aPlaylistSavedInPartSaysSo() {
        show(FlowState(phase = Phase.Done(listOf(SavedFile("content://a/1")), Failure.Tool("Second: HTTP Error 404"))))
        rule.onNodeWithText("Saved, but some videos couldn’t be downloaded.").assertExists()
        rule.onNodeWithText("Details").performScrollTo().performClick()
        rule.onNodeWithText("Second: HTTP Error 404").assertExists()
    }

    @Test
    fun aPlaylistsCardSaysWhereItsFilesAreAndThatSomeAreMissing() {
        val request = DownloadRequest("https://a", audio, null, playlist = true, items = null, clip = null)
        val files = listOf(SavedFile("content://media/external_primary/audio/media/1"), SavedFile("content://media/external_primary/audio/media/2"))
        rule.setContent { AntoineTheme { JobCard(Job("a", request, "One", JobState.Done(files, Failure.Tool("x")), since = 1), JobActions()) } }
        rule.onNodeWithText("Saved 2 files in Music/Antoine. Some videos couldn’t be downloaded.").assertExists()
    }

    @Test
    fun aQueuedDownloadHasNoBarUntilItStarts() {
        val request = DownloadRequest("https://a", video, null, playlist = false, items = null, clip = null)
        var state by mutableStateOf<JobState>(JobState.Queued)
        rule.setContent {
            AntoineTheme { Screen(FlowState(phase = Phase.Downloading(video, false), url = "https://a"), Job("a", request, "One", state, since = 1), false, actions) }
        }
        rule.onNodeWithText("Queued").assertExists()
        rule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertDoesNotExist()
        state = JobState.Running()
        rule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertExists()
    }

    @Test
    fun signingOutAsksFirst() {
        var signOuts = 0
        rule.setContent {
            AntoineTheme { SettingsScreen(antoine.app.MobileData.Ask, signedIn = true, {}, {}, { signOuts++ }, {}, {}, onClose = {}) }
        }
        rule.onNodeWithText("Sign out").performScrollTo().performClick()
        rule.onNodeWithText("Sign out of YouTube?").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(0, signOuts)
        rule.onNodeWithText("Sign out").performScrollTo().performClick()
        // the dialog's button, over the row of the same name
        rule.onNode(hasText("Sign out") and hasAnyAncestor(isDialog())).performClick()
        rule.onNodeWithText("Sign out of YouTube?").assertDoesNotExist()
        assertEquals(1, signOuts)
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
        rule.onNodeWithText("Download").performClick()
        assertEquals(listOf(Event.Pick(1)), events)
    }

    @Test
    fun subtitlesHaveNoPartToCut() {
        val subtitles = Choice(ChoiceKind.Subtitles, listOf("--skip-download"), track = "English", automatic = true)
        show(FlowState(phase = Phase.Picking, info = VideoInfo(title = "A video", duration = 60.0), choices = listOf(video, subtitles)))
        rule.onNodeWithText("Save only a part").assertExists()
        rule.onNodeWithText("Subtitles").assertExists()
        rule.onNodeWithText("English (automatic)").performClick()
        rule.onNodeWithText("Save only a part").assertDoesNotExist()
        rule.onNodeWithText("Download").performClick()
        assertEquals(listOf(Event.Pick(1)), events)
    }

    @Test
    fun waitingForWifiOffersMobileData() {
        val request = DownloadRequest("https://a", video, null, playlist = false, items = null, clip = null)
        val job = Job("1", request, "A video", JobState.Running(waiting = Waiting.Wifi), since = 0)
        show(FlowState(phase = Phase.Downloading(video, false), url = "https://a"), job, refused = true)
        rule.onNodeWithText("Waiting for Wi-Fi").assertExists()
        rule.onNodeWithText("Android didn’t let the download start. It starts when you open Antoine again.").assertDoesNotExist()
        rule.onNodeWithText("Use mobile data").performClick()
        assertEquals(1, allowed)
    }

    @Test
    fun aRefusedStartIsSaidWhileTheJobWaits() {
        val request = DownloadRequest("https://a", video, null, playlist = false, items = null, clip = null)
        val job = Job("1", request, "A video", JobState.Queued, since = 0)
        show(FlowState(phase = Phase.Downloading(video, false), url = "https://a"), job, refused = true)
        rule.onNodeWithText("Android didn’t let the download start. It starts when you open Antoine again.").assertExists()
    }

    @Test
    fun aDownloadCanBeLeftOrCancelled() {
        val asked = mutableListOf<String>()
        val both = Actions({ events += it }, {}, {}, {}, onCancel = { asked += "cancel" }, onLeave = { asked += "leave" })
        lateinit var backs: OnBackPressedDispatcher
        rule.setContent {
            backs = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            AntoineTheme { Screen(FlowState(phase = Phase.Downloading(video, false), url = "https://a"), null, false, both) }
        }
        rule.onNodeWithText("Download another").performClick()
        rule.onNodeWithText("Cancel").performClick()
        rule.runOnUiThread { backs.onBackPressed() }
        rule.waitForIdle()
        assertEquals(listOf("leave", "cancel", "leave"), asked)
        assertEquals(emptyList<Event>(), events)
    }

    @Test
    fun aLongPlaylistShowsItsQualityFirst() {
        val list = VideoInfo(type = "playlist", title = "A list", entries = (1..200).map { PlaylistEntry("Video no. $it") })
        show(FlowState(phase = Phase.Picking, url = "https://a", info = list, choices = listOf(video, audio)))
        rule.onNodeWithText("MP3").assertIsDisplayed()
        rule.onNodeWithText("Download 200 videos").assertIsDisplayed()
    }

    @Test
    fun backSlidesToWhereItLeads() {
        var at by mutableStateOf(1)
        lateinit var backs: OnBackPressedDispatcher
        rule.setContent {
            backs = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            AntoineTheme { Slides(at, { it }, back = (at - 1).takeIf { it > 0 }, onBack = { at-- }) { Surface { Text("Page $it") } } }
        }
        at = 3
        rule.onNodeWithText("Page 3").assertIsDisplayed()
        rule.onNodeWithText("Page 1").assertDoesNotExist()

        // a back gesture uncovers the page under this one; let go early, it comes back
        fun pull(progress: Float) = BackEventCompat(0f, 0f, progress, BackEventCompat.EDGE_LEFT)
        rule.runOnUiThread { backs.dispatchOnBackStarted(pull(0f)); backs.dispatchOnBackProgressed(pull(0.4f)) }
        rule.onNodeWithText("Page 2").assertIsDisplayed()
        rule.onNodeWithText("Page 3").assertIsDisplayed()
        rule.runOnUiThread { backs.dispatchOnBackCancelled() }
        rule.onNodeWithText("Page 3").assertIsDisplayed()
        rule.onNodeWithText("Page 2").assertDoesNotExist()

        rule.runOnUiThread { backs.onBackPressed() }
        rule.onNodeWithText("Page 2").assertIsDisplayed()
        rule.onNodeWithText("Page 3").assertDoesNotExist()
    }

    @Test
    fun aDownloadWithoutItsFirstByteSaysItIsStarting() {
        val request = DownloadRequest("https://a", video, null, playlist = false, items = null, clip = null)
        show(FlowState(phase = Phase.Downloading(video, false), url = "https://a"), Job("1", request, "A video", JobState.Running(), since = 0))
        rule.onNodeWithText("Starting…").assertExists()
    }

    @Test
    fun anErrorSaysWhyAndRetries() {
        show(FlowState(phase = Phase.Error(Failure.BotCheck)))
        rule.onNodeWithText("Couldn’t get that video").assertExists()
        rule.onNodeWithText("YouTube is asking", substring = true).assertExists()
        rule.onNodeWithText("Sign in to YouTube").performClick()
        assertEquals(1, signIns)
        rule.onNodeWithText("Try again").performClick()
        rule.onNodeWithText("Back").performClick()
        assertEquals(1, retries)
        assertEquals(listOf<Event>(Event.Back), events)
    }

    @Test
    fun aPlaylistSendsOnlyTheTickedVideos() {
        val list = VideoInfo(type = "playlist", title = "A list", entries = listOf(PlaylistEntry("One"), PlaylistEntry("Two"), PlaylistEntry("Three")))
        show(FlowState(phase = Phase.Picking, url = "https://a", info = list, choices = listOf(video, audio)))
        rule.onNodeWithText("Videos · 3 of 3").assertExists()
        rule.onNodeWithText("Two").performClick()
        rule.onNodeWithText("Download 2 videos").performClick()
        assertEquals(listOf(Event.Pick(0, items = listOf(1, 3))), events)

        rule.onNodeWithText("Select all").performScrollTo().performClick()
        rule.onNodeWithText("Select none").performClick()
        rule.onNodeWithText("Download").performClick()
        rule.onNodeWithText("Tick at least one video.").assertExists()
        assertEquals(1, events.size)
    }

    @Test
    fun aClipIsCheckedBeforeItIsSent() {
        show(FlowState(phase = Phase.Picking, url = "https://a", info = VideoInfo(title = "A video", duration = 300.0), choices = listOf(video, audio)))
        rule.onNodeWithText("Start").performScrollTo().performTextInput("1:20")
        rule.onNodeWithText("End").performTextInput("0:30")
        rule.onNodeWithText("Download").performClick()
        rule.onNodeWithText("The end must come after the start.").assertIsDisplayed()
        rule.onNodeWithText("End").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        rule.onNodeWithText("Start").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        assertEquals(emptyList<Event>(), events)

        rule.onNodeWithText("End").performTextClearance()
        rule.onNodeWithText("End").performTextInput("2:05")
        rule.onNodeWithText("Download").performClick()
        assertEquals(listOf(Event.Pick(0, clip = Clip(80.0, 125.0))), events)
    }

    @Test
    fun aWrongTimeOffTheScreenScrollsIntoView() {
        val many = (1..30).map { video.copy(height = 2000 - it) }
        show(FlowState(phase = Phase.Picking, url = "https://a", info = VideoInfo(title = "A video", duration = 300.0), choices = many))
        val list = rule.onNode(hasScrollToNodeAction())
        list.performScrollToNode(hasText("Start"))
        rule.onNodeWithText("Start").performTextInput("soon")
        list.performScrollToNode(hasText("A video"))
        rule.onNodeWithText("Start").assertIsNotDisplayed()
        rule.onNodeWithText("Download").performClick()
        rule.onNodeWithText("“soon” isn’t a time. Use minutes:seconds, like 1:20.").assertIsDisplayed()
        rule.onNodeWithText("Start").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
    }

    @Test
    fun theJobsPaneCancelsRunningJobsAndRetriesFailedOnes() {
        val request = DownloadRequest("https://a", video, null, playlist = false, items = null, clip = null)
        val jobs = listOf(
            Job("old", request, "Saved one", JobState.Done(emptyList()), since = 1),
            Job("run", request, "Running one", JobState.Running(downloaded = 1024, total = 2048), since = 3),
            Job("bad", request, "Failed one", JobState.Failed(Failure.Network("x")), since = 2),
        )
        val cancelled = mutableListOf<String>()
        val retried = mutableListOf<String>()
        rule.setContent { AntoineTheme { JobsPane(jobs, JobActions({ cancelled += it }, { retried += it })) } }
        rule.onNodeWithText("Saved 0 files in Download/Antoine.").assertExists()
        rule.onNodeWithText("Couldn’t connect. Check your connection and try again.").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Try again").performClick()
        assertEquals(listOf("run"), cancelled)
        assertEquals(listOf("bad"), retried)
    }

    @Test
    fun settingsAndAboutPassTheChecks() {
        var reports = 0
        var abouts = 0
        rule.setContent {
            AntoineTheme {
                SettingsScreen(antoine.app.MobileData.Ask, signedIn = false, {}, {}, {}, { reports++ }, { abouts++ }, onClose = {})
            }
        }
        rule.onNodeWithText("Report a problem").performScrollTo().performClick()
        rule.onNodeWithText("About").performScrollTo().performClick()
        assertEquals(1, reports)
        assertEquals(1, abouts)
    }

    @Test
    fun settingsChecksForUpdatesPicksAQualityAndClearsTheLinks() {
        val sent = mutableListOf<String>()
        var check by mutableStateOf(UpdateCheck.Idle)
        rule.setContent {
            AntoineTheme {
                SettingsScreen(
                    antoine.app.MobileData.Ask, signedIn = false, {}, {}, {}, {}, {},
                    check = check, onCheck = { sent += "check" }, quality = Quality.P720, onQuality = { sent += it.name },
                    theme = Theme.Dark, onTheme = { sent += it.name },
                    hasRecent = true, onClearRecent = { sent += "clear" }, onClose = {},
                )
            }
        }
        // each row shows its pick, and opens the list: the pick is ticked there, and a tap on another closes it
        for ((title, now, other) in listOf(Triple("Quality", "Up to 720p", "MP3, sound only"), Triple("Theme", "Dark", "Light"))) {
            rule.onNode(hasText(title) and hasText(now)).performScrollTo().performClick()
            rule.onNode(hasText(now) and hasAnyAncestor(isDialog())).performScrollTo().assertIsSelected()
            rule.onNodeWithText(other).performScrollTo().performClick()
            rule.onNode(isDialog()).assertDoesNotExist()
        }
        rule.onNodeWithText("Downloads on mobile data").performScrollTo().performClick()
        rule.onNodeWithText("waits for Wi-Fi", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()

        rule.onNodeWithText("Clear recent links").performScrollTo().performClick()
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(listOf("Audio", "Light"), sent)
        rule.onNodeWithText("Clear recent links").performClick()
        rule.onNodeWithText("Clear").performClick()
        rule.onNodeWithText("Clear recent links?").assertDoesNotExist()

        rule.onNodeWithText("Check for updates").performScrollTo().performClick()
        check = UpdateCheck.Running
        rule.onNodeWithText("Checking…").performScrollTo().assertIsNotEnabled()
        check = UpdateCheck.UpToDate
        rule.onNodeWithText("Antoine is up to date.").assertIsEnabled()
        assertEquals(listOf("Audio", "Light", "clear", "check"), sent)
    }

    @Test
    fun theQualitySettingTicksItsChoice() {
        val tall = video.copy(height = 1080)
        val state = FlowState(phase = Phase.Picking, url = "https://a", info = VideoInfo(title = "A video"), choices = listOf(tall, video, audio))
        rule.setContent { AntoineTheme { Screen(state, null, false, actions, quality = Quality.P480) } }
        rule.onNodeWithText("360p", substring = true).assertIsSelected()
        rule.onNodeWithText("Download").performClick()
        assertEquals(listOf(Event.Pick(1)), events)
    }

    @Test
    fun aboutShowsPrivacy() {
        rule.setContent { AntoineTheme { AboutScreen {} } }
        rule.onNodeWithText("Privacy").performScrollTo().assertExists()
        rule.onNodeWithText("Back").performClick()
    }
}
