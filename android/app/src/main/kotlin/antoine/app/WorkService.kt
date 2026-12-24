package antoine.app

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import antoine.app.ui.MainActivity
import antoine.core.Failure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/**
 * The only place jobs run (docs/ANDROID-PLAN.md §3.6): a dataSync foreground service that runs queued jobs one at
 * a time, each under a partial wake lock, and stops when the queue is empty. Its state is the job list; it keeps
 * none of its own beyond the running loop.
 */
class WorkService : Service() {
    private val graph get() = (application as AntoineApp).graph
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val notifications get() = getSystemService(NotificationManager::class.java)

    // main thread only, so a job submitted just as the queue empties is never left behind
    private var loop: kotlinx.coroutines.Job? = null
    private var progress: kotlinx.coroutines.Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @OptIn(FlowPreview::class)
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // on every start: Android stops an app that calls startForegroundService and then not this within 5 s
        startForeground(ONGOING, ongoing(graph.jobs.jobs.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        intent?.getStringExtra(EXTRA_CANCEL)?.let { graph.jobs.cancel(it) }
        intent?.getStringExtra(EXTRA_MOBILE_DATA)?.let { graph.jobs.allowMobileData(it) }
        if (progress == null) {
            progress = scope.launch { graph.jobs.jobs.sample(1.seconds).collect { notifications.notify(ONGOING, ongoing(it)) } }
        }
        work()
        // Android never restarts it with nothing to run; the saved job list survives instead
        return START_NOT_STICKY
    }

    private fun work() {
        if (loop?.isActive == true) return
        val job = graph.jobs.next() ?: return stop()
        loop = scope.launch {
            withContext(Dispatchers.Default) { awake { graph.runner.run(job) } }
            graph.jobs.get(job.id)?.let(::notifyEnd)
            loop = null
            work()
        }
    }

    private fun stop() {
        progress?.cancel()
        progress = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Android 15's 6-hour budget for dataSync ran out: fail the job (Retry resumes it) and stop at once. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        graph.jobs.jobs.value.filter { it.state is JobState.Running }
            .forEach { graph.jobs.finish(it.id, JobState.Failed(Failure.TimeLimit)) }
        loop?.cancel()
        loop = null
        stop()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // the screen may go off mid-job; without the lock the CPU sleeps and the network goes with it (step 3)
    private suspend fun awake(block: suspend () -> Unit) {
        val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "antoine:job")
        lock.acquire(6.hours.inWholeMilliseconds)
        try {
            block()
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    private fun ongoing(list: List<Job>): Notification {
        val job = list.find { it.state is JobState.Running }
        val queued = list.count { it.state is JobState.Queued }
        val builder = Notification.Builder(this, AntoineApp.CHANNEL_RUNNING)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .setContentTitle(job?.title ?: getString(R.string.starting))
        val running = job?.state as? JobState.Running
        if (job != null && running != null) {
            val total = running.total
            val known = total != null && total > 0 && running.step == null && running.waiting == null
            builder.setProgress(100, if (known) (running.downloaded * 100 / total).toInt() else 0, !known)
            when {
                running.waiting == Waiting.Network -> builder.setContentText(getString(R.string.waiting_network))
                running.waiting == Waiting.Wifi -> builder.setContentText(getString(R.string.waiting_wifi))
                running.step != null -> builder.setContentText(getString(R.string.processing, running.step))
                running.item != null && running.items != null -> builder.setContentText(getString(R.string.item_of, running.item, running.items))
            }
            builder.addAction(action(R.string.cancel, EXTRA_CANCEL, job.id))
            if (running.waiting == Waiting.Wifi) builder.addAction(action(R.string.use_mobile_data, EXTRA_MOBILE_DATA, job.id))
        }
        if (queued > 0) builder.setSubText(resources.getQuantityString(R.plurals.queued, queued, queued))
        return builder.build()
    }

    private fun notifyEnd(job: Job) {
        val builder = Notification.Builder(this, AntoineApp.CHANNEL_DONE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(job.title)
            .setAutoCancel(true)
            .setContentIntent(openApp())
        when (val state = job.state) {
            is JobState.Done -> {
                builder.setContentText(getString(if (state.warning == null) R.string.saved else R.string.some_failed))
                state.files.firstOrNull()?.let { saved ->
                    val uri = Uri.parse(saved.location)
                    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, contentResolver.getType(uri))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    val pending = PendingIntent.getActivity(this, job.id.hashCode(), view, PendingIntent.FLAG_IMMUTABLE)
                    builder.setContentIntent(pending)
                    builder.addAction(Notification.Action.Builder(null, getString(R.string.open), pending).build())
                }
            }
            is JobState.Failed -> builder.setContentText(getString(R.string.failed))
            else -> return
        }
        // never the running notification's id, or this would replace it while the next job runs
        notifications.notify(job.id.hashCode().let { if (it == ONGOING) it + 1 else it }, builder.build())
    }

    /** An action that sends [extra] = [id] back to this service. Each extra needs its own request code. */
    private fun action(label: Int, extra: String, id: String): Notification.Action {
        val intent = Intent(this, WorkService::class.java).putExtra(extra, id)
        val code = (extra + id).hashCode()
        val pending = PendingIntent.getService(this, code, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(null, getString(label), pending).build()
    }

    private fun openApp() =
        PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    companion object {
        private const val ONGOING = 1
        private const val EXTRA_CANCEL = "cancel"
        private const val EXTRA_MOBILE_DATA = "mobile_data"
    }
}
