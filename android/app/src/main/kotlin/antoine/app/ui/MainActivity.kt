package antoine.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import antoine.app.AntoineApp
import antoine.core.url.firstUrl

/** The app's one screen, and where shared links come in (docs/ANDROID-PLAN.md §3.7). */
class MainActivity : ComponentActivity() {
    private val graph get() = (application as AntoineApp).graph

    private val model: MainViewModel by viewModels {
        viewModelFactory {
            initializer {
                val graph = graph
                MainViewModel(
                    createSavedStateHandle(),
                    graph.ytdlp,
                    graph.jobs,
                    graph.settings.history,
                    graph.settings::setHistory,
                    startWork = { graph.startWork(application) },
                    cookies = graph.cookies::path,
                )
            }
        }
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // the activity has no application yet
        takeTheme((base.applicationContext as AntoineApp).graph.settings.theme)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { AntoineTheme { MainScreen(model, graph) } }
        // a recreated activity already handled its intent; the saved state has what came of it
        if (savedInstanceState == null) {
            shared(intent)?.let(model::share)
            // progress and "saved" live in notifications; Android shows this prompt at most twice
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shared(intent)?.let(model::share)
    }

    // Esc is Back on a hardware keyboard (§3.7); Android leaves it to the app
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_ESCAPE) return super.onKeyUp(keyCode, event)
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    override fun onStart() {
        super.onStart()
        // queued jobs wait for the app to be on screen: a foreground service can't start from the background
        if (graph.jobs.next() != null) graph.startWork(this)
    }

    /** The link in a share: plain text from another app, at most 4 KB read; anything else is ignored. */
    private fun shared(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return null
        return intent.getStringExtra(Intent.EXTRA_TEXT)?.let(::firstUrl)
    }
}
