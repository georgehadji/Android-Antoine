package antoine.app

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/** A newer release. [apk] is null when another installer (Obtainium, an F-Droid client) keeps the app up to date. */
@Serializable
data class Update(val version: String, val apk: String?, val sums: String?)

/** How the check the user asked for went. */
enum class UpdateCheck { Idle, Running, UpToDate, Found, Failed }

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

    /** Outlives the screen: a rotation must not end an update, or let a second one start into the same file. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val busy = MutableStateFlow(false)
    val updating: StateFlow<Boolean> = busy.asStateFlow()
    private val manual = MutableStateFlow(UpdateCheck.Idle)

    /** Kept here, so a rotation doesn't lose the answer. */
    val asked: StateFlow<UpdateCheck> = manual.asStateFlow()

    init {
        // the last update's APK: installed by now, or given up on
        if (offer.value == null) dir.deleteRecursively()
    }

    /** The betas setting changed: drop the offer, and check again at the next start instead of tomorrow. */
    fun forget() {
        synchronized(offer) {
            prefs.edit().remove(OFFER).remove(CHECKED).apply()
            offer.value = null
        }
        clearAsked()
    }

    /** "Check for updates", unless one is running. The answer comes in [asked]. */
    fun ask() {
        if (manual.getAndUpdate { UpdateCheck.Running } == UpdateCheck.Running) return
        scope.launch {
            manual.value = when {
                !check() -> UpdateCheck.Failed
                offer.value == null -> UpdateCheck.UpToDate
                else -> UpdateCheck.Found
            }
        }
    }

    /** The answer was seen. A check still running goes on. */
    fun clearAsked() = manual.update { if (it == UpdateCheck.Running) it else UpdateCheck.Idle }

    /** Blocking: call it off the main thread. Offline or refused, the next try is the first start an hour or more later. */
    fun checkIfDue() {
        // a check in the future means the clock was set back since: check now
        if (now() - prefs.getLong(CHECKED, 0) in 0 until DAY) return
        check()
    }

    /** Blocking. Checks now, however long ago the last check was. False when it failed. */
    fun check(): Boolean {
        prefs.edit().putLong(CHECKED, now()).apply()
        val wanted = betas()
        val found = try {
            pick(String(fetch(api, SMALL)), installed.versionName.orEmpty(), wanted, Build.SUPPORTED_ABIS.first())
        } catch (e: IOException) {
            Log.w(AntoineApp.TAG, "the update check failed", e)
            // GitHub allows 60 requests an hour from one address, and a mobile network shares one between many phones
            prefs.edit().putLong(CHECKED, now() - DAY + HOUR).apply()
            return false
        } catch (e: SerializationException) {
            Log.w(AntoineApp.TAG, "the releases list did not parse", e)
            return false
        }
        val update = if (found == null || installsItself()) found else found.copy(apk = null, sums = null)
        synchronized(offer) {
            if (betas() == wanted) {
                prefs.edit().putString(OFFER, update?.let { Json.encodeToString(it) }).apply()
                offer.value = update
                return true
            }
        }
        // the setting changed meanwhile, so this answer is to the old question
        return check()
    }

    /** Downloads and installs [update], unless one is on its way already. Says so when it fails. */
    fun start(update: Update) {
        if (!busy.compareAndSet(false, true)) return
        scope.launch {
            try {
                install(download(update))
            } catch (e: IOException) {
                failed("the update download failed", e)
            } catch (e: IllegalStateException) {
                failed("the update failed a check", e)
            } catch (e: SecurityException) {
                failed("Android refused the update", e)
            } finally {
                busy.value = false
            }
        }
    }

    private fun failed(what: String, e: Exception) {
        Log.w(AntoineApp.TAG, what, e)
        context.mainExecutor.execute { Toast.makeText(context, R.string.update_failed, Toast.LENGTH_LONG).show() }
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
        // straight to the file: an APK held in memory can be more than a small phone's heap
        open(url) { input ->
            file.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > APK_MAX) throw IOException("$url is over $APK_MAX bytes")
                    out.write(buffer, 0, n)
                }
            }
        }
        check(file.inputStream().use(::sha256) == want) { "$name is not the file SHA256SUMS lists" }
        val info = context.packageManager.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)
        val apk = checkNotNull(info) { "$name is not an APK" }
        val mine = installed
        check(apk.packageName == mine.packageName) { "$name is another app" }
        check(apk.longVersionCode > mine.longVersionCode) { "$name is not newer than this app" }
        // some Android versions don't read an APK file's signers (null): Android itself still refuses another key at install
        signers(apk)?.let { check(it == signers(mine)) { "$name is signed by another key" } }
        return file
    }

    /** Blocking: it copies the APK to Android. The first time, Android asks the user to allow installs from this app. */
    fun install(file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            // the user said yes in the app; Android 12+ then skips its own dialog once we installed the app before
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(userAction(Build.MANUFACTURER))
        }
        val id = installer.createSession(params)
        try {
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
        } catch (e: IOException) {
            // a half-written session would keep its copy of the APK
            installer.abandonSession(id)
            throw e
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
    } catch (ignored: SerializationException) {
        null
    }

    private fun fetch(url: String, max: Int): ByteArray {
        val bytes = open(url) { it.readAtMost(max + 1) }
        if (bytes.size > max) throw IOException("$url is over $max bytes")
        return bytes
    }

    private fun <T> open(url: String, read: (InputStream) -> T): T {
        // HttpURLConnection follows a redirect only to the same scheme: an https link stays https
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT
        connection.readTimeout = TIMEOUT
        // GitHub's API refuses requests without one
        connection.setRequestProperty("User-Agent", "Antoine")
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("$url: HTTP ${connection.responseCode}")
            return connection.inputStream.use(read)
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

        /** Xiaomi's Android (also on Redmi and POCO) refuses an install that skips the dialog: "Permission denied". */
        internal fun userAction(manufacturer: String): Int =
            if (manufacturer.equals("Xiaomi", ignoreCase = true)) {
                PackageInstaller.SessionParams.USER_ACTION_REQUIRED
            } else {
                PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED
            }
        private const val OFFER = "offer"
        private val DAY = 1.days.inWholeMilliseconds
        private val HOUR = 1.hours.inWholeMilliseconds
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
                    ?: return
                val state = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
                if (state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } else {
                    // Android blocks a screen opened from the background: the user left during the download
                    val open = PendingIntent.getActivity(context, 0, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    val notification = Notification.Builder(context, AntoineApp.CHANNEL_DONE)
                        .setSmallIcon(android.R.drawable.stat_sys_download_done)
                        .setContentTitle(context.getString(R.string.update_confirm))
                        .setAutoCancel(true)
                        .setContentIntent(open)
                        .build()
                    context.getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification)
                }
            }
            // Android replaces the process; nothing to do
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> {
                Log.w(AntoineApp.TAG, "the update didn't install: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                Toast.makeText(context, R.string.update_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private companion object {
        // job notifications use the job id's hash
        const val NOTIFICATION = -37
    }
}
