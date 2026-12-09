package antoine.app

import android.Manifest
import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import antoine.core.flow.DownloadRequest
import antoine.core.ytdlp.BEST_CHOICE
import antoine.core.ytdlp.Choice
import antoine.core.ytdlp.MP3_CHOICE
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Temporary, until step 6's screens: submit a link, watch the job list, retry and cancel. Its words are not in
 * strings.xml because it goes away.
 */
class DebugActivity : Activity() {
    private val graph get() = (application as AntoineApp).graph
    private var scope: CoroutineScope? = null
    private lateinit var list: TextView
    private lateinit var note: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        // the launcher is exported, so any app can send it extras: only a debuggable build reads them (for adb)
        val extras = if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) intent?.extras else null
        val url = EditText(this).apply {
            hint = "https://…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(extras?.getString("url"))
        }
        fun button(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            setOnClickListener { onClick() }
        }
        note = TextView(this)
        list = TextView(this).apply { setTextIsSelectable(true) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(url)
            addView(button("Download video") { submit(url.text.toString(), BEST_CHOICE) })
            addView(button("Download mp3") { submit(url.text.toString(), MP3_CHOICE) })
            addView(button("Retry failed", ::retryFailed))
            addView(button("Cancel all") { graph.jobs.jobs.value.forEach { graph.jobs.cancel(it.id) } })
            addView(button("Use mobile data for waiting jobs") { waitingForWifi().forEach { graph.jobs.allowMobileData(it.id) } })
            addView(button(mobileDataLabel()) {}.apply {
                setOnClickListener {
                    val all = MobileData.entries
                    graph.settings.setMobileData(all[(graph.settings.mobileData.value.ordinal + 1) % all.size])
                    text = mobileDataLabel()
                }
            })
            addView(note)
            addView(list)
        }
        // targetSdk 35+ draws under the system bars
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime()).let { listOf(it.left, it.top, it.right, it.bottom) }
            } else {
                listOf(0, 0, 0, 0)
            }
            view.setPadding(PAD + bars[0], PAD + bars[1], PAD + bars[2], PAD + bars[3])
            insets
        }
        setContentView(ScrollView(this).apply { addView(root) })
        // for adb: am start ... --es url <link> --es go video|mp3|720|retry, or --es go update --es api <releases url>
        if (savedInstanceState == null) {
            when (extras?.getString("go")) {
                "video" -> submit(url.text.toString(), BEST_CHOICE)
                "mp3" -> submit(url.text.toString(), MP3_CHOICE)
                // a smaller file for the kill-and-retry check
                "retry" -> retryFailed()
                "720" -> submit(url.text.toString(), BEST_CHOICE.copy(args = listOf("-f", "bv*[height<=720]+ba/b", "--merge-output-format", "mp4")))
                // the whole updater against a test server: check, download, verify, install
                "update" -> extras.getString("api")?.let(::update)
            }
        }
    }

    private fun update(api: String) {
        val updater = Updater(this, betas = { true }, api = api)
        Thread {
            val result = runCatching {
                updater.checkIfDue()
                val update = checkNotNull(updater.available.value) { "no update offered" }
                updater.download(update).also { runOnUiThread { updater.install(it) } }
            }
            runOnUiThread { note.text = result.fold({ "update: installing ${it.length()} bytes" }, { "update: $it" }) }
        }.start()
    }

    override fun onStart() {
        super.onStart()
        scope = MainScope().apply { launch { graph.jobs.jobs.collect { list.text = it.asReversed().joinToString("\n\n", transform = ::describe) } } }
        // queued jobs wait for the app to be on screen: a foreground service can't start from the background
        if (graph.jobs.next() != null) start()
    }

    override fun onStop() {
        scope?.cancel()
        scope = null
        super.onStop()
    }

    private fun submit(url: String, choice: Choice) {
        if (url.isBlank()) return
        val request = DownloadRequest(url.trim(), choice, null, playlist = false, items = null, clip = null)
        // the queue holds at most 50 jobs still to run
        runCatching { graph.jobs.submit(request, url.trim()) }.onFailure { note.text = it.message; return }
        start()
    }

    private fun retryFailed() {
        graph.jobs.jobs.value.filter { it.state is JobState.Failed }.forEach { graph.jobs.retry(it.id) }
        start()
    }

    private fun waitingForWifi() = graph.jobs.jobs.value.filter { (it.state as? JobState.Running)?.waiting == Waiting.Wifi }

    private fun mobileDataLabel() = "Mobile data: ${graph.settings.mobileData.value}"

    private fun start() {
        note.text = if (graph.startWork(this)) "" else "Android did not let the download start. Open Antoine to continue."
    }

    private fun describe(job: Job): String {
        val state = when (val s = job.state) {
            is JobState.Running -> "${s.waiting?.let { "waiting for $it, " }.orEmpty()}running ${mb(s.downloaded)}${s.total?.let { " / ${mb(it)}" }.orEmpty()}${s.step?.let { ", $it" }.orEmpty()}"
            is JobState.Done -> "done: ${s.files.joinToString { it.location }}"
            is JobState.Failed -> "failed: ${s.failure}"
            else -> s.toString().lowercase()
        }
        return "${job.title}\n$state"
    }

    private fun mb(bytes: Long) = "%.1f MB".format(bytes / 1e6)

    private companion object {
        const val PAD = 32
    }
}
