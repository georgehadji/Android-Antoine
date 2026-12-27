package antoine.app

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.ApplicationExitInfo
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.time.Instant

/**
 * Why the app last died, as one text report the user can share; nothing is sent unless they send it
 * (docs/ANDROID-PLAN.md §7.2). Android gives the exit reasons and the ANR traces; a Java crash's stack trace is
 * ours to keep, in [crashFile].
 */
// exits() is empty below API 30, so the ApplicationExitInfo calls never run on Android 10
@SuppressLint("NewApi", "InlinedApi")
class Diagnostics(private val context: Context, private val ytdlpVersion: () -> String?) {
    private val crashFile = File(context.filesDir, "crash.txt")
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Keeps a Java crash's stack trace, then lets Android's handler end the process as before. */
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                crashFile.writeText("${Instant.now()} on ${thread.name}\n${e.stackTraceToString().take(TRACE_MAX)}")
            } catch (_: Throwable) {
                // a full disk, or out of memory again: the exit reason still says it was a crash
            } finally {
                previous?.uncaughtException(thread, e)
            }
        }
    }

    /** A crash, ANR or memory kill since the user last saw a report: the next start offers to share it. */
    fun stoppedUnexpectedly(): Boolean {
        // Android keeps exits across a data wipe and a reinstall; a fresh start owes no report for them
        if (!prefs.contains(SEEN)) {
            markSeen()
            return false
        }
        val seen = prefs.getLong(SEEN, 0)
        return crashFile.lastModified() > seen || exits().any { it.timestamp > seen && unexpected(it) }
    }

    fun markSeen() = prefs.edit().putLong(SEEN, System.currentTimeMillis()).apply()

    /** The report: versions, the device, the last exits with their ANR traces, and the last Java crash. */
    fun report(): String = buildString {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        appendLine("Antoine ${info.versionName} (${info.longVersionCode})")
        appendLine("yt-dlp ${ytdlpVersion() ?: "not started"}")
        appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), " +
            "${Build.MANUFACTURER} ${Build.MODEL}, ${Build.SUPPORTED_ABIS.firstOrNull()}")
        for (exit in exits()) {
            appendLine()
            appendLine("Exit ${Instant.ofEpochMilli(exit.timestamp)} ${exit.processName}: ${reasonName(exit.reason)} ${exit.description.orEmpty()}")
            // a native crash's trace is a binary tombstone; only an ANR's text trace goes in
            if (exit.reason == ApplicationExitInfo.REASON_ANR) {
                try {
                    exit.traceInputStream?.use { appendLine(it.readBytes().decodeToString().take(TRACE_MAX)) }
                } catch (e: IOException) {
                    appendLine("(trace unreadable: $e)")
                }
            }
        }
        if (crashFile.exists()) {
            appendLine()
            appendLine("Last Java crash:")
            appendLine(crashFile.readText())
        }
    }.take(REPORT_MAX)

    /** Opens an email to [REPORT_TO] with the report as its text, so the user sees it before it goes anywhere. */
    fun sendReport(from: Context, report: String) {
        fun Intent.filled() = putExtra(Intent.EXTRA_SUBJECT, "Antoine report").putExtra(Intent.EXTRA_TEXT, report)
        try {
            from.startActivity(Intent(Intent.ACTION_SENDTO, "mailto:$REPORT_TO".toUri()).filled())
        } catch (_: ActivityNotFoundException) {
            // no email app: the share sheet still lets the report out
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_EMAIL, arrayOf(REPORT_TO)).filled()
            from.startActivity(Intent.createChooser(send, null))
        }
    }

    private fun exits(): List<ApplicationExitInfo> =
        if (Build.VERSION.SDK_INT < 30) {
            emptyList()
        } else {
            context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, EXITS)
        }

    private companion object {
        const val REPORT_TO = "hello@polytonik.co"
        const val SEEN = "report_seen"
        const val EXITS = 5
        const val TRACE_MAX = 32_000

        // a share's text travels in one binder call, which fails near 1 MB
        const val REPORT_MAX = 200_000

        val UNEXPECTED = setOf(
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
        )

        /**
         * A crash, or a memory kill while the user could see the app or a download ran. Android kills cached apps
         * in the background for memory all the time; that is no fault and owes no report.
         */
        fun unexpected(exit: ApplicationExitInfo) = exit.reason in UNEXPECTED ||
            (exit.reason == ApplicationExitInfo.REASON_LOW_MEMORY && exit.importance <= RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE)

        fun reasonName(reason: Int) = when (reason) {
            ApplicationExitInfo.REASON_CRASH -> "Java crash"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
            ApplicationExitInfo.REASON_ANR -> "not responding"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "too many resources"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed to start"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "stopped by the user"
            ApplicationExitInfo.REASON_EXIT_SELF -> "exited"
            ApplicationExitInfo.REASON_SIGNALED -> "killed"
            else -> "reason $reason"
        }
    }
}
