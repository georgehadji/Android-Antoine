package antoine.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.util.Log
import antoine.ytdlp.YtDlp
import java.io.File
import kotlin.concurrent.thread

class AntoineApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        graph.diagnostics.install()
        getSystemService(NotificationManager::class.java).createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_RUNNING, getString(R.string.channel_running), NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(CHANNEL_DONE, getString(R.string.channel_done), NotificationManager.IMPORTANCE_DEFAULT),
            ),
        )
        thread(name = "antoine-start") {
            graph.runner.sweep(graph.infoDir)
            // Python's first start takes about a second. A failure here comes back, in yt-dlp's words, in the first job
            runCatching { graph.ytdlp.warm() }.onFailure { Log.w(TAG, "yt-dlp did not start", it) }
            // at most once a day; a new version loads at the next start
            try {
                graph.ytdlp.update()?.let { Log.i(TAG, "yt-dlp update downloaded: ${it.name}") }
            } catch (e: Exception) {
                Log.w(TAG, "yt-dlp update check failed: $e")
            }
        }
    }

    companion object {
        const val TAG = "Antoine"
        const val CHANNEL_RUNNING = "running"
        const val CHANNEL_DONE = "done"
    }
}

/** Every long-lived object, built once (docs/ANDROID-PLAN.md §4: manual injection). */
class AppGraph(context: Context) {
    val infoDir = File(context.filesDir, "info")
    val jobs = JobRepository(File(context.filesDir, "jobs.json"))
    val ytdlp = YtDlp(context, infoDir)
    val settings = Settings(context)
    val connection = ConnectionMonitor(context).connection
    val cookies = Cookies(context)
    val diagnostics = Diagnostics(context) { ytdlp.version() }
    val updater = Updater(context, settings::betas)

    // filesDir, not the cache: Android may clear the cache mid-download, or delete a .part kept for Retry
    val runner = JobRunner(
        jobs,
        ytdlp,
        Saver(context.contentResolver),
        File(context.filesDir, "work"),
        connection = connection,
        mobileData = settings.mobileData,
        cookies = cookies::path,
    )

    /**
     * Starts the service for the queued jobs. Android allows that only while an activity is on screen: false when
     * it refused, and the jobs wait until the app is opened.
     */
    fun startWork(context: Context): Boolean = try {
        context.startForegroundService(Intent(context, WorkService::class.java))
        true
    } catch (e: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException, or the app is in the background below API 31
        Log.w(AntoineApp.TAG, "the service could not start: ${e.javaClass.simpleName}")
        false
    }
}
