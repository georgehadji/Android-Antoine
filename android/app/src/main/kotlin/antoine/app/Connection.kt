package antoine.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import antoine.core.ytdlp.Choice
import antoine.core.ytdlp.ChoiceKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** The default network, as a download sees it. */
enum class Connection { None, Metered, Unmetered }

/** What a download does on a metered network (docs/ANDROID-PLAN.md §3.6). */
enum class MobileData {
    /** Ask when the choice is over [ASK_ABOVE]; a smaller one, or one of unknown size, just goes. */
    Ask,
    Always,
    WifiOnly,
    ;

    /** The user's OK on the job itself ("Use mobile data") wins over the setting. */
    fun allows(job: Job): Boolean = job.allowMetered || when (this) {
        Always -> true
        WifiOnly -> false
        // shortcut: a playlist or a format with no size estimate goes without asking; ask once step 6 sums the items
        Ask -> (job.request.choice.approxBytes ?: 0.0) <= ASK_ABOVE
    }

    companion object {
        const val ASK_ABOVE = 100e6
    }
}

/** What is ticked first for a new link. [height]: the tallest video to tick; null has no limit. */
enum class Quality(val height: Int? = null) {
    Best,
    P1080(1080),
    P720(720),
    P480(480),
    Audio,
    ;

    /** The index to tick in [choices], which come tallest first. With no video small enough, the smallest one. */
    // shortcut: a playlist only offers "Best available", so a height does nothing there; add capped choices in core if asked
    fun pick(choices: List<Choice>): Int {
        val index = when {
            this == Audio -> choices.indexOfFirst { it.kind == ChoiceKind.Audio }
            height == null -> 0
            else -> choices.indexOfFirst { it.kind == ChoiceKind.Video && (it.height ?: 0) <= height }
                .takeIf { it >= 0 } ?: choices.indexOfLast { it.kind == ChoiceKind.Video }
        }
        return index.coerceAtLeast(0)
    }
}

/** Follows the default network for the life of the process. One callback; Android caps an app at 100. */
class ConnectionMonitor(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val state = MutableStateFlow(read(manager.getNetworkCapabilities(manager.activeNetwork)))
    val connection: StateFlow<Connection> = state.asStateFlow()

    init {
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                state.value = read(capabilities)
            }

            override fun onLost(network: Network) {
                state.value = Connection.None
            }
        })
    }

    private fun read(capabilities: NetworkCapabilities?) = when {
        capabilities == null || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> Connection.None
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED) -> Connection.Unmetered
        else -> Connection.Metered
    }
}

/** Light or dark; [System] is as the phone is. */
enum class Theme { System, Light, Dark }

/** The user's settings, kept in SharedPreferences. */
class Settings(context: Context, private val betasByDefault: Boolean) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val mobile = MutableStateFlow(MobileData.entries.find { it.name == prefs.getString(MOBILE_DATA, null) } ?: MobileData.Ask)
    val mobileData: StateFlow<MobileData> = mobile.asStateFlow()

    fun setMobileData(value: MobileData) {
        prefs.edit().putString(MOBILE_DATA, value.name).apply()
        mobile.value = value
    }

    private val first = MutableStateFlow(Quality.entries.find { it.name == prefs.getString(QUALITY, null) } ?: Quality.Best)
    val quality: StateFlow<Quality> = first.asStateFlow()

    fun setQuality(value: Quality) {
        prefs.edit().putString(QUALITY, value.name).apply()
        first.value = value
    }

    private val links = MutableStateFlow(
        try {
            Json.decodeFromString<List<String>>(prefs.getString(HISTORY, null) ?: "[]")
        } catch (ignored: SerializationException) {
            emptyList()
        },
    )

    /** Recent links, newest first (core's `remember` keeps at most 10). Unreadable reads as empty. */
    val history: StateFlow<List<String>> = links.asStateFlow()

    fun setHistory(value: List<String>) {
        prefs.edit().putString(HISTORY, Json.encodeToString(value)).apply()
        links.value = value
    }

    /** A change recreates the activity (ui/Theme.kt), so the screen needs no flow of it. */
    var theme: Theme
        get() = Theme.entries.find { it.name == prefs.getString(THEME, null) } ?: Theme.System
        set(value) = prefs.edit().putString(THEME, value.name).apply()

    /** The updater offers betas only when this is on (docs/ANDROID-PLAN.md §7.5): on a beta, until the user says no. */
    var betas: Boolean
        get() = prefs.getBoolean(BETAS, betasByDefault)
        set(value) = prefs.edit().putBoolean(BETAS, value).apply()

    /** The fair-use note shows once, at the first start. */
    var noteSeen: Boolean
        get() = prefs.getBoolean(NOTE_SEEN, false)
        set(value) = prefs.edit().putBoolean(NOTE_SEEN, value).apply()

    /** The app asks for notifications once, at the first download. */
    var notificationsAsked: Boolean
        get() = prefs.getBoolean(NOTIFICATIONS_ASKED, false)
        set(value) = prefs.edit().putBoolean(NOTIFICATIONS_ASKED, value).apply()

    private companion object {
        const val NOTE_SEEN = "note_seen"
        const val NOTIFICATIONS_ASKED = "notifications_asked"
        const val THEME = "theme"
        const val BETAS = "betas"
        const val MOBILE_DATA = "mobile_data"
        const val QUALITY = "quality"
        const val HISTORY = "history"
    }
}
