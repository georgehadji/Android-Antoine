package antoine.app

import antoine.core.ytdlp.BEST_CHOICE
import antoine.core.ytdlp.Choice
import antoine.core.ytdlp.ChoiceKind
import antoine.core.ytdlp.MP3_CHOICE
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** What the quality setting ticks first, for the choices a link offers. */
class QualityTest {
    private fun offer(vararg heights: Int) = heights.map { Choice(ChoiceKind.Video, emptyList(), height = it) } + MP3_CHOICE

    @Test
    fun `a limit ticks the tallest video that fits`() {
        assertEquals(0, Quality.Best.pick(offer(2160, 1080, 720)))
        assertEquals(1, Quality.P1080.pick(offer(2160, 1080, 720)))
        assertEquals(2, Quality.P720.pick(offer(2160, 1080, 540)))
        assertEquals(0, Quality.P1080.pick(offer(360)))
    }

    @Test
    fun `with every video too tall it ticks the smallest video, not the sound`() {
        assertEquals(1, Quality.P480.pick(offer(1080, 720)))
    }

    @Test
    fun `sound ticks the MP3`() {
        assertEquals(2, Quality.Audio.pick(offer(1080, 720)))
    }

    @Test
    fun `a playlist, or a link with no heights, gets the best available`() {
        assertEquals(0, Quality.P720.pick(listOf(BEST_CHOICE, MP3_CHOICE)))
        assertEquals(1, Quality.Audio.pick(listOf(BEST_CHOICE, MP3_CHOICE)))
        assertEquals(0, Quality.Audio.pick(emptyList()))
    }
}
