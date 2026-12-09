package antoine.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * The YouTube sign-in's cookies, as a Netscape cookies.txt for yt-dlp (docs/ANDROID-PLAN.md §3.5). The file lives in
 * noBackupFilesDir, so it is never backed up or moved to another device, and its contents are never logged.
 */
class Cookies(context: Context) {
    private val file = File(context.noBackupFilesDir, "cookies.txt")
    private val signed = MutableStateFlow(file.exists())

    /** A cookies file exists. It may have expired: YouTube then asks again, and signing in again fixes it. */
    val signedIn: StateFlow<Boolean> = signed.asStateFlow()

    /** The file for yt-dlp's `--cookies`, or null when signed out. */
    fun path(): String? = file.takeIf { it.exists() }?.path

    /** Writes what the WebView holds for YouTube and Google. Returns false when YouTube's sign-in cookie is missing. */
    fun save(): Boolean {
        val manager = CookieManager.getInstance()
        manager.flush()
        val text = netscape(DOMAINS.associateWith { manager.getCookie("https://www.$it") })
        if (!signedIn(text)) return false
        val temp = File(file.parentFile, "cookies.txt.tmp")
        temp.writeText(text)
        // app files are private already; this says so even if a umask ever differs
        temp.setReadable(false, false)
        temp.setReadable(true, true)
        if (!temp.renameTo(file)) {
            temp.delete()
            return false
        }
        signed.value = true
        return true
    }

    /** Deletes the file and everything the WebView kept. */
    fun signOut() {
        file.delete()
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
        signed.value = false
    }

    enum class Route { Stay, Cancel, Browser }

    companion object {
        private val DOMAINS = listOf("youtube.com", "google.com")

        /** YouTube's cookie that is there only when someone is signed in. */
        private const val SIGNED_IN = "SAPISID"

        /** 30 days: `getCookie` gives no expiry, and yt-dlp drops cookies that have none. */
        private const val LIFETIME_S = 30L * 24 * 3600

        /**
         * Netscape cookies.txt from `getCookie`'s headers: name=value pairs only, so the domain is the site's own,
         * the path `/`, secure, and a 30-day expiry.
         */
        internal fun netscape(headers: Map<String, String?>, now: Long = System.currentTimeMillis() / 1000): String = buildString {
            append("# Netscape HTTP Cookie File\n")
            for ((domain, header) in headers) {
                for (pair in header.orEmpty().split(Regex(";\\s*"))) {
                    val eq = pair.indexOf('=')
                    if (eq <= 0) continue
                    append(".$domain\tTRUE\t/\tTRUE\t${now + LIFETIME_S}\t${pair.substring(0, eq)}\t${pair.substring(eq + 1)}\n")
                }
            }
        }

        internal fun signedIn(netscape: String) =
            netscape.lines().any { it.startsWith(".youtube.com\t") && it.split('\t').getOrNull(5) == SIGNED_IN }

        private val COUNTRY_GOOGLE = Regex("""(^|\.)google\.(?!com$)[a-z.]+$""")

        /** Where the sign-in may go. A Google country domain (accounts.google.gr) is cancelled: its link can carry a token. */
        internal fun route(scheme: String?, host: String?): Route {
            val name = host?.lowercase() ?: return Route.Browser
            if (scheme != "https") return Route.Browser
            if (DOMAINS.any { name == it || name.endsWith(".$it") }) return Route.Stay
            return if (COUNTRY_GOOGLE.containsMatchIn(name)) Route.Cancel else Route.Browser
        }
    }
}

/**
 * Google's sign-in page for YouTube in a WebView (§3.5's hardening). It finishes on its own once YouTube's page loads
 * signed in; leaving it early saves whatever it has.
 */
class SignInActivity : Activity() {
    private val cookies get() = (application as AntoineApp).graph.cookies

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // not in screenshots or the recent-apps list
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            safeBrowsingEnabled = true
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                when (Cookies.route(uri.scheme, uri.host)) {
                    Cookies.Route.Stay -> return false
                    // the host only: a query can carry tokens
                    Cookies.Route.Cancel -> {
                        Log.i(AntoineApp.TAG, "sign-in: skipped ${uri.host}")
                        // the hop comes after the sign-in, on its way to YouTube; go there, where onPageFinished ends it
                        view.loadUrl(YOUTUBE)
                    }
                    Cookies.Route.Browser -> try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (ignored: ActivityNotFoundException) {
                        Log.w(AntoineApp.TAG, "sign-in: no browser for ${uri.host}")
                    }
                }
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                // back on YouTube with its sign-in cookie: done
                if (Uri.parse(url).host?.endsWith("youtube.com") == true && cookies.save()) finish()
            }
        }
        setContentView(web)
        web.loadUrl(START)
    }

    // onStop, not Back: predictive back does not call onBackPressed
    override fun onStop() {
        super.onStop()
        cookies.save()
    }

    private companion object {
        const val YOUTUBE = "https://www.youtube.com/"
        const val START = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F"
    }
}
