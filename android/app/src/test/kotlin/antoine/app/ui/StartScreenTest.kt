package antoine.app.ui

import antoine.app.Job
import antoine.app.JobState
import antoine.app.R
import antoine.core.Failure
import antoine.core.flow.DownloadRequest
import antoine.core.ytdlp.Choice
import antoine.core.ytdlp.ChoiceKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The words and the jobs the screens choose to show. */
class StartScreenTest {
    private val request = DownloadRequest("https://a", Choice(ChoiceKind.Audio, listOf("-x")), null, playlist = false, items = null, clip = null)

    private fun job(id: String, state: JobState, since: Long) = Job(id, request, id, state, since)

    @Test
    fun `every running job shows, then the last three that ended, without the cancelled`() {
        val done = JobState.Done(emptyList())
        val jobs = listOf(
            job("running", JobState.Running(), 1),
            job("done1", done, 2),
            job("done2", done, 3),
            job("failed", JobState.Failed(Failure.Interrupted), 4),
            job("done3", done, 5),
            job("cancelled", JobState.Cancelled, 6),
            job("queued", JobState.Queued, 7),
        )
        assertEquals(listOf("queued", "running", "done3", "failed", "done2"), startScreenJobs(jobs).map { it.id })
    }

    @Test
    fun `yt-dlp's errors get plain words`() {
        val expected = mapOf(
            "nothing-here: Unable to download webpage: HTTP Error 404: Not Found (caused by <HTTPError 404: Not Found>)" to R.string.failure_gone,
            "abc: Video unavailable. This video is private" to R.string.failure_gone,
            "abc: Private video. Sign in if you've been granted access to this video. Use --cookies-from-browser" to R.string.failure_gone,
            "Unsupported URL: https://a.com/private-video" to R.string.failure_unsupported,
            "abc: The uploader has not made this video available in your country" to R.string.failure_country,
            "abc: This video is not available from your location due to geo restriction" to R.string.failure_country,
            "abc: This video is DRM protected" to R.string.failure_drm,
            "abc: This live event will begin in 3 hours." to R.string.failure_not_started,
            "abc: Unable to download JSON metadata: HTTP Error 429: Too Many Requests" to R.string.failure_busy,
            "abc: You need to log in to access this content. Use --cookies-from-browser or --cookies" to R.string.failure_login,
            "abc: No video could be found in this tweet" to R.string.failure_no_video,
            "abc: No video formats found!" to R.string.failure_no_video,
            "abc: Unable to download webpage: HTTP Error 503: Service Unavailable" to R.string.failure_site,
            "unable to write data: [Errno 28] No space left on device" to R.string.failure_no_space,
            "the queue is full" to R.string.failure_queue_full,
            "abc: something new" to R.string.failure_tool,
            "" to R.string.failure_tool,
        )
        assertEquals(expected, expected.mapValues { (message, _) -> toolReason(message) })
    }

    @Test
    fun `only a tool's own words are details`() {
        assertEquals("x", toolWords(Failure.Tool("x")))
        assertEquals("y", toolWords(Failure.Network("y")))
        assertEquals(null, toolWords(Failure.Tool(" ")))
        assertEquals(null, toolWords(Failure.NoSpace))
    }
}
