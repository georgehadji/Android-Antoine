package antoine.core.ytdlp

import antoine.core.Failure
import antoine.core.Fixtures
import antoine.core.str
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class ErrorsTest {
    @TestFactory
    fun `yt-dlp's stderr is cleaned and classified`() = Fixtures.cases("errors.json", "cases").map { c ->
        dynamicTest(c.str("name")) {
            val stderr = c.str("stderr")
            val failure = classify(stderr)
            assertEquals(c.str("failure"), failure::class.simpleName)
            // the bot check's words belong to the app; yt-dlp's own text is compared as it is
            if (failure !is Failure.BotCheck) assertEquals(c.str("message"), cleanYtDlpError(stderr))
            if (failure is Failure.Tool) assertEquals(Failure.Tool(c.str("message")), failure)
        }
    }

    @Test
    fun `no ERROR line means nothing to show`() {
        assertEquals("", cleanYtDlpError("WARNING: slow\n"))
        assertEquals(Failure.Tool(""), classify(""))
    }
}
