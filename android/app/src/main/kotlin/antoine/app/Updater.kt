package antoine.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.widget.Toast
import antoine.core.readAtMost
import antoine.core.sha256
import antoine.core.verify.checksumFor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

/** A newer release. [apk] is null when another installer (Obtainium, an F-Droid client) keeps the app up to date. */
@Serializable
data class Update(val version: String, val apk: String?, val sums: String?)

/**
 * The app's own updates from GitHub releases (docs/ANDROID-PLAN.md §7.5). At most once a day it reads the releases,
 * and offers the newest one that is newer than this app; betas only when the user asked for them. Before installing
 * it checks the APK against the release's SHA256SUMS, and that the APK is this app, newer, and signed by the same key.
 */
class Updater(
    private val context: Context,
    private val betas: () -> Boolean,
    private val api: String = RELEASES,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "update")
    private val installed: PackageInfo
        get() = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    private val offer = MutableStateFlow(saved())
    val available: StateFlow<Update?> = offer.asStateFlow()

    /** Blocking: call it off the main thread. Offline or refused, the next try is tomorrow. */
    fun checkIfDue() {
        if (now() - prefs.getLong(CHECKED, 0) < DAY) return
        prefs.edit().putLong(CHECKED, now()).apply()
        val found = try {
            pick(String(fetch(api, SMALL)), installed.versionName.orEmpty(), betas(), Build.SUPPORTED_ABIS.first())
        } catch (e: IOException) {
            Log.w(AntoineApp.TAG, "the update check failed", e)
            return
        } catch (e: SerializationException) {
            Log.w(AntoineApp.TAG, "the releases list did not parse", e)
            return
        }
        val update = if (found == null || installsItself()) found else found.copy(apk = null, sums = null)
        prefs.edit().putString(OFFER, update?.let { Json.encodeToString(it) }).apply()
        offer.value = update
    }

    /**
     * Blocking. The checked APK, ready for [install]. Throws IOException when the download fails, and
     * IllegalStateException when a check does.
     */
    fun download(update: Update): File {
        val url = checkNotNull(update.apk) { "another installer manages this app" }
        val name = url.substringAfterLast('/')
        val want = checkNotNull(checksumFor(String(fetch(checkNotNull(update.sums), SMALL)), name)) { "SHA256SUMS does not list $name" }
        dir.deleteRecursively()
        dir.mkdirs()
        val file = File(dir, "update.apk")
        file.writeBytes(fetch(url, APK_MAX))
        check(file.inputStream().use(::sha256) == want) { "$name is not the file SHA256SUMS lists" }
        val apk = checkNotNull(context.packageManager.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)) { "$name is not an APK" }
        val mine = installed
        check(apk.packageName == mine.packageName) { "$name is another app" }
        check(apk.longVersionCode > mine.longVersionCode) { "$name is not newer than this app" }
        check(signers(apk) == signers(mine)) { "$name is signed by another key" }
        return file
    }

    /** Hands the APK to Android. The first time, Android asks the user to allow installs from this app. */
    fun install(file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            // the user said yes in the app; Android 12+ then skips its own dialog once we installed the app before
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("antoine.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            // mutable: the system adds the status to it
            val done = Intent(context, InstallReceiver::class.java)
            val pending = PendingIntent.getBroadcast(context, id, done, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            session.commit(pending.intentSender)
        }
    }

    /** Installed by hand, or by this app: true. Installed by a store or Obtainium: that installer updates it. */
    private fun installsItself(): Boolean {
        val installer = if (Build.VERSION.SDK_INT >= 30) {
            context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getInstallerPackageName(context.packageName)
        }
        return installer == null || installer == context.packageName || installer in SIDELOAD
    }

    private fun saved(): Update? = try {
        prefs.getString(OFFER, null)?.let { Json.decodeFromString<Update>(it) }
            // installed since: no longer an offer
            ?.takeIf { compareVersions(it.version, installed.versionName.orEmpty()) > 0 }
    } catch (e: SerializationException) {
        null
    }

    private fun fetch(url: String, max: Int): ByteArray {
        // HttpURLConnection follows a redirect only to the same scheme: an https link stays https
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT
        connection.readTimeout = TIMEOUT
        // GitHub's API refuses requests without one
        connection.setRequestProperty("User-Agent", "Antoine")
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("$url: HTTP ${connection.responseCode}")
            val bytes = connection.inputStream.use { it.readAtMost(max + 1) }
            if (bytes.size > max) throw IOException("$url is over $max bytes")
            return bytes
        } finally {
            connection.disconnect()
        }
    }

    @Serializable
    private class Release(
        @SerialName("tag_name") val tag: String,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        val assets: List<Asset> = emptyList(),
    )

    @Serializable
    private class Asset(val name: String, @SerialName("browser_download_url") val url: String)

    companion object {
        const val RELEASES = "https://api.github.com/repos/georgehadji/Android-Antoine/releases?per_page=30"
        private const val TAG_PREFIX = "android-v"
        private const val CHECKED = "checked"
        private const val OFFER = "offer"
        private val DAY = 1.days.inWholeMilliseconds
        private val TIMEOUT = 30.seconds.inWholeMilliseconds.toInt()
        private const val SMALL = 1 shl 20
        private const val APK_MAX = 100 shl 20
        // the system's installers: an APK opened from a file manager or a browser, or adb
        private val SIDELOAD = setOf("com.google.android.packageinstaller", "com.android.packageinstaller", "com.android.shell")
        private val json = Json { ignoreUnknownKeys = true }

        /** The newest app release newer than [installed], for this [abi]; betas only when [betas]. */
        internal fun pick(body: String, installed: String, betas: Boolean, abi: String): Update? {
            val newest = json.decodeFromString<List<Release>>(body)
                .filter { !it.draft && it.tag.startsWith(TAG_PREFIX) && (betas || !it.prerelease) }
                .maxWithOrNull { a, b -> compareVersions(a.tag.removePrefix(TAG_PREFIX), b.tag.removePrefix(TAG_PREFIX)) }
                ?: return null
            val version = newest.tag.removePrefix(TAG_PREFIX)
            if (compareVersions(version, installed) <= 0) return null
            return Update(
                version,
                apk = newest.assets.find { it.name.endsWith("-$abi.apk") }?.url,
                sums = newest.assets.find { it.name == "SHA256SUMS" }?.url,
            )
        }

        /** X.Y.Z, then a beta: 0.1.0-beta.2 < 0.1.0 < 0.1.1. */
        internal fun compareVersions(a: String, b: String): Int {
            fun numbers(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            fun beta(v: String) = if ('-' in v) v.substringAfterLast('.').toIntOrNull() ?: 0 else Int.MAX_VALUE
            val (x, y) = numbers(a) to numbers(b)
            for (i in 0 until maxOf(x.size, y.size)) {
                val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
                if (c != 0) return c
            }
            return beta(a).compareTo(beta(b))
        }

        private fun signers(info: PackageInfo) = info.signingInfo?.apkContentsSigners?.toSet()
    }
}

/** Android's answer to [Updater.install]: ask the user, or say it failed. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                confirm?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            // Android replaces the process; nothing to do
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> {
                Log.w(AntoineApp.TAG, "the update didn't install: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                Toast.makeText(context, R.string.update_failed, Toast.LENGTH_LONG).show()
            }
        }
    }
}
