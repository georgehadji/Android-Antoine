package antoine.ytdlp

import android.content.Context
import antoine.core.DownloadEvent
import antoine.core.FailureException
import antoine.core.MediaSource
import antoine.core.Probe
import antoine.core.flow.DownloadRequest
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * MediaSource on yt-dlp, in this process through Chaquopy (docs/ANDROID-PLAN.md §3.3). A call holds a thread from
 * Dispatchers.IO while yt-dlp runs; cancelling the caller makes yt-dlp stop at its next hook or log line.
 * Probe info files go to [workDir]; whoever runs the flow deletes them (core's DiscardInfo effect).
 */
class YtDlp(private val context: Context, private val workDir: File) : MediaSource {
    private val tools by lazy {
        toolArgs(context.applicationInfo.nativeLibraryDir, File(context.cacheDir, "yt-dlp").path)
    }
    private val bridge: PyObject by lazy { start() }

    /** Starts Python and imports yt-dlp: about a second. Call it off the main thread when the app starts. */
    fun warm() {
        bridge
    }

    override suspend fun probe(url: String, cookies: String?, onStatus: (String) -> Unit): Probe {
        workDir.mkdirs()
        val info = File(workDir, "info-${UUID.randomUUID()}.json")
        val sink = EventSink { (parseEvent(it) as? Bridged.Status)?.let { status -> onStatus(status.text) } }
        val cancel = AtomicBoolean()
        val result = call(cancel) {
            bridge.callAttr("probe", probeArgv(url, tools).toTypedArray(), cookies.orEmpty(), info.path, sink, cancel)
        }
        return when (val outcome = parseOutcome(result)) {
            is Outcome.Ok -> Probe(checkNotNull(outcome.info) { "a probe without info" }, info.path)
            is Outcome.Failed -> throw FailureException(outcome.failure)
            Outcome.Cancelled -> throw CancellationException("the probe was cancelled")
        }
    }

    override fun download(request: DownloadRequest, outDir: String, cookies: String?): Flow<DownloadEvent> =
        channelFlow {
            val sink = EventSink { (parseEvent(it) as? Bridged.Event)?.let { e -> trySend(e.event) } }
            val cancel = AtomicBoolean()
            val result = call(cancel) {
                val argv = downloadArgv(request, outDir, tools).toTypedArray()
                bridge.callAttr("download", argv, cookies.orEmpty(), sink, cancel)
            }
            when (val outcome = parseOutcome(result)) {
                is Outcome.Ok -> Unit
                is Outcome.Failed -> throw FailureException(outcome.failure)
                Outcome.Cancelled -> throw CancellationException("the download was cancelled")
            }
            // a file event sent from yt-dlp's thread must never be dropped: the buffer has no limit
        }.buffer(Channel.UNLIMITED)

    /** Runs [block] on an IO thread. On cancel, tells yt-dlp to stop and waits until it has. */
    private suspend fun call(cancel: AtomicBoolean, block: () -> PyObject): String = coroutineScope {
        val work = async(Dispatchers.IO) { block().toString() }
        try {
            work.await()
        } catch (e: CancellationException) {
            cancel.set(true)
            throw e
        }
    }

    private fun start(): PyObject {
        if (!Python.isStarted()) Python.start(AndroidPlatform(context))
        val py = Python.getInstance()
        py.getModule("sys")["path"]!!.callAttr("insert", 0, bundledYtDlp().path)
        // ffmpeg checks certificates against this file too (plan §3.2); its child processes inherit the variable
        val certificates = py.getModule("certifi").callAttr("where").toString()
        py.getModule("os")["environ"]!!.callAttr("__setitem__", "SSL_CERT_FILE", certificates)
        return py.getModule("antoine_bridge")
    }

    /** The APK's yt-dlp, copied out once per install or update: Python imports it from a file. */
    private fun bundledYtDlp(): File {
        val file = File(context.filesDir, "yt-dlp-bundled")
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        if (!file.exists() || file.lastModified() < installed) {
            val temp = File(file.path + ".tmp")
            context.assets.open("yt-dlp").use { input -> temp.outputStream().use { input.copyTo(it) } }
            check(temp.renameTo(file)) { "could not move the bundled yt-dlp into place" }
        }
        return file
    }
}

/** What Python calls back with each event. A plain public class, so Chaquopy can see its method. */
class EventSink(private val onEvent: (String) -> Unit) {
    fun event(json: String) = onEvent(json)
}
