package antoine.ytdlp

import android.content.Context
import antoine.core.DownloadEvent
import antoine.core.FailureException
import antoine.core.MediaSource
import antoine.core.Probe
import antoine.core.flow.DownloadRequest
import android.util.Log
import com.chaquo.python.PyException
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
    private val updater = YtDlpUpdater(File(context.filesDir, "yt-dlp-updates"))

    /** The yt-dlp file Python imported. */
    @Volatile
    private var loaded: File? = null

    /** The version Python imported, or null before [warm]. For the diagnostics report. */
    fun version(): String? = loaded?.let(YtDlpUpdater::versionOf)

    /** Starts Python and imports yt-dlp: about a second. Call it off the main thread when the app starts. */
    fun warm() {
        bridge
    }

    /**
     * Fetches a newer yt-dlp if the last check is a day old; it loads at the next start. Blocking: call it off the
     * main thread, after [warm]. Throws when the network, the signature or the hash fails.
     */
    fun update(): File? = updater.updateIfDue(loaded ?: bundledYtDlp())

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
        // Python ends the process, with no exception to catch, when its unpacked library is damaged: a power cut soon
        // after the first start can do that, and then the app would die at every start. The marker outlives such a
        // start, and the next one unpacks everything again
        val starting = File(context.filesDir, "python-starting")
        if (!Python.isStarted()) {
            if (!starting.createNewFile()) {
                File(context.filesDir, "chaquopy").deleteRecursively()
                File(context.filesDir, BUNDLED).delete()
            }
            Python.start(AndroidPlatform(context))
        }
        val py = Python.getInstance()
        val bundled = bundledYtDlp()
        // the newest copy wins, but a download is used only once it imports and builds a YoutubeDL
        val download = updater.newest(bundled)
        loaded = if (download != null && imports(py, download)) {
            download
        } else {
            download?.let(updater::discard)
            py.getModule("sys")["path"]!!.callAttr("insert", 0, bundled.path)
            bundled
        }
        // ffmpeg checks certificates against this file too (plan §3.2); its child processes inherit the variable
        val certificates = py.getModule("certifi").callAttr("where").toString()
        py.getModule("os")["environ"]!!.callAttr("__setitem__", "SSL_CERT_FILE", certificates)
        return py.getModule("antoine_bridge").also { starting.delete() }
    }

    /** The smoke check: false, with no trace of [file] left in Python, when yt-dlp from it doesn't import or start. */
    private fun imports(py: Python, file: File): Boolean {
        val sys = py.getModule("sys")
        sys["path"]!!.callAttr("insert", 0, file.path)
        return try {
            py.getModule("yt_dlp").callAttr("YoutubeDL", py.builtins.callAttr("dict")).callAttr("close")
            true
        } catch (e: PyException) {
            Log.w(TAG, "the downloaded yt-dlp does not start; using the bundled one", e)
            sys["path"]!!.callAttr("remove", file.path)
            sys["path_importer_cache"]!!.callAttr("pop", file.path, null)
            // half-imported modules would shadow the bundled copy's (yt_dlp_ejs too)
            val modules = sys["modules"]!!
            py.builtins.callAttr("list", modules).asList().map { it.toString() }
                .filter { it.startsWith("yt_dlp") }
                .forEach { modules.callAttr("pop", it, null) }
            false
        }
    }

    /** The APK's yt-dlp, copied out once per install or update: Python imports it from a file. */
    private fun bundledYtDlp(): File {
        val file = File(context.filesDir, BUNDLED)
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        if (!file.exists() || file.lastModified() < installed) {
            val temp = File(file.path + ".tmp")
            context.assets.open("yt-dlp").use { input -> temp.outputStream().use { input.copyTo(it) } }
            check(temp.renameTo(file)) { "could not move the bundled yt-dlp into place" }
        }
        return file
    }
}

private const val TAG = "Antoine"
private const val BUNDLED = "yt-dlp-bundled"

/** What Python calls back with each event. A plain public class, so Chaquopy can see its method. */
class EventSink(private val onEvent: (String) -> Unit) {
    fun event(json: String) = onEvent(json)
}
