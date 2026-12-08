package antoine.app

import antoine.app.Cookies.Route
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SignInTest {
    @Test
    fun `the WebView's cookie headers become a Netscape file`() {
        val text = Cookies.netscape(mapOf("youtube.com" to "SAPISID=a/b; PREF=f6=40", "google.com" to null), now = 1000)
        val expires = 1000 + 30L * 24 * 3600
        assertEquals(
            "# Netscape HTTP Cookie File\n" +
                ".youtube.com\tTRUE\t/\tTRUE\t$expires\tSAPISID\ta/b\n" +
                ".youtube.com\tTRUE\t/\tTRUE\t$expires\tPREF\tf6=40\n",
            text,
        )
        assertTrue(Cookies.signedIn(text))
    }

    @Test
    fun `without YouTube's SAPISID nobody is signed in`() {
        assertFalse(Cookies.signedIn(Cookies.netscape(mapOf("youtube.com" to "PREF=1", "google.com" to "SAPISID=x"))))
    }

    @Test
    fun `the sign-in stays on Google and YouTube, skips country domains, and sends the rest to the browser`() {
        assertEquals(Route.Stay, Cookies.route("https", "accounts.google.com"))
        assertEquals(Route.Stay, Cookies.route("https", "www.youtube.com"))
        assertEquals(Route.Stay, Cookies.route("https", "youtube.com"))
        assertEquals(Route.Cancel, Cookies.route("https", "accounts.google.gr"))
        assertEquals(Route.Cancel, Cookies.route("https", "accounts.google.co.uk"))
        assertEquals(Route.Browser, Cookies.route("http", "accounts.google.com"))
        assertEquals(Route.Browser, Cookies.route("https", "notgoogle.com"))
        assertEquals(Route.Browser, Cookies.route("https", "youtube.com.evil.example"))
        assertEquals(Route.Browser, Cookies.route("https", "support.example.com"))
    }
}
