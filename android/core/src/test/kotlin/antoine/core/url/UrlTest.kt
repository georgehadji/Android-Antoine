package antoine.core.url

import antoine.core.Fixtures
import antoine.core.str
import antoine.core.strOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class UrlTest {
    @TestFactory
    fun `only an http or https link is probably a link`() = Fixtures.cases("urls.json", "isProbablyUrl").map { c ->
        dynamicTest("'${c.str("input")}'") {
            assertEquals((c["ok"] as JsonPrimitive).boolean, isProbablyUrl(c.str("input")))
        }
    }

    @TestFactory
    fun `a link is told apart by its host`() = Fixtures.cases("urls.json", "detectPlatform").map { c ->
        dynamicTest(c.str("url")) {
            val expected = when (val key = c.str("key")) {
                "generic" -> Platform.Generic(c.strOrNull("host")!!)
                "unknown" -> Platform.Unknown
                else -> Platform.Known(key)
            }
            assertEquals(expected, detectPlatform(c.str("url")))
        }
    }

    // firstUrl is for the phone's share sheet only: there is no desktop counterpart to share cases with
    @Test
    fun `the link in what the YouTube app shares`() {
        assertEquals("https://youtu.be/abc?si=xyz", firstUrl("Some video title\nhttps://youtu.be/abc?si=xyz"))
    }

    @Test
    fun `a link at the end of a sentence loses the sentence's punctuation`() {
        assertEquals("https://example.com/a", firstUrl("Watch this: https://example.com/a."))
        assertEquals("https://example.com/a", firstUrl("(see https://example.com/a)"))
    }

    @Test
    fun `the first link wins, and a scheme that is not http or https is no link`() {
        assertEquals("https://a.example/1", firstUrl("https://a.example/1 and https://b.example/2"))
        assertNull(firstUrl("javascript:alert(1) file:///etc/passwd intent://x content://y"))
        assertNull(firstUrl("no link here"))
        assertNull(firstUrl(""))
    }

    @Test
    fun `only the first 4 KB is read`() {
        val link = "https://example.com/late"
        assertEquals(link, firstUrl("x".repeat(MAX_SHARED_TEXT - link.length - 1) + " " + link))
        assertNull(firstUrl("x".repeat(MAX_SHARED_TEXT) + " " + link))
    }
}
