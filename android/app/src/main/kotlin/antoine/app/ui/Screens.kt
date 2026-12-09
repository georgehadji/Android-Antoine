package antoine.app.ui

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import antoine.app.AntoineApp
import antoine.app.AppGraph
import antoine.app.Job
import antoine.app.JobState
import antoine.app.R
import antoine.app.SignInActivity
import antoine.app.Update
import antoine.app.Waiting
import antoine.core.Failure
import antoine.core.SavedFile
import antoine.core.flow.Event
import antoine.core.flow.FlowState
import antoine.core.flow.Phase
import antoine.core.format.formatBytes
import antoine.core.format.formatDuration
import antoine.core.url.firstUrl
import antoine.core.ytdlp.Choice
import antoine.core.ytdlp.ChoiceKind
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the screens can ask for besides core's events. */
class Actions(
    val onEvent: (Event) -> Unit,
    val onInput: (String) -> Unit,
    val onRetry: () -> Unit,
    val onAllowMobileData: () -> Unit,
    val onSignIn: () -> Unit = {},
    val onSettings: () -> Unit = {},
)

/** The one screen: the phase decides what shows, as in the desktop's App.tsx (docs/ANDROID-PLAN.md §3.7). */
@Composable
fun MainScreen(model: MainViewModel, graph: AppGraph) {
    val context = LocalContext.current
    val state by model.flow.collectAsStateWithLifecycle()
    val id by model.jobId.collectAsStateWithLifecycle()
    val refused by model.startRefused.collectAsStateWithLifecycle()
    // progress reaches the screen 4 times a second at most. Not sample(): its ticker woke the main thread 4 times a
    // second even with nothing running (§6 CPU). A StateFlow drops the values that come in during the pause.
    val sampled = remember(graph) { graph.jobs.jobs.transform { emit(it); delay(250.milliseconds) } }
    val list by sampled.collectAsStateWithLifecycle(remember(graph) { graph.jobs.jobs.value })
    var settings by rememberSaveable { mutableStateOf(false) }
    var about by rememberSaveable { mutableStateOf(false) }
    val signIn = { context.startActivity(Intent(context, SignInActivity::class.java)) }
    val scope = rememberCoroutineScope()
    // the report and the check read exit traces and files, so they stay off the main thread
    val report: () -> Unit = { scope.launch { context.startActivity(withContext(Dispatchers.IO) { graph.diagnostics.shareIntent() }) } }
    // the first start shows the fair-use note; a start after a crash offers the report
    var note by rememberSaveable { mutableStateOf(!graph.settings.noteSeen) }
    // null until checked
    var stopped by rememberSaveable { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) { if (stopped == null) stopped = withContext(Dispatchers.IO) { graph.diagnostics.stoppedUnexpectedly() } }
    // once a day at most (Updater); "Later" holds until the next start
    val update by graph.updater.available.collectAsStateWithLifecycle()
    var later by rememberSaveable { mutableStateOf(false) }
    var updating by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { graph.updater.checkIfDue() } }
    if (note) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.fair_use_title)) },
            text = { Text(stringResource(R.string.fair_use)) },
            confirmButton = { TextButton(onClick = { graph.settings.noteSeen = true; note = false }) { Text(stringResource(R.string.ok)) } },
        )
    } else if (stopped == true) {
        val close = { graph.diagnostics.markSeen(); stopped = false }
        AlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(R.string.stopped_title)) },
            text = { Text(stringResource(R.string.stopped_text)) },
            confirmButton = { TextButton(onClick = { report(); close() }) { Text(stringResource(R.string.share_report)) } },
            dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } },
        )
    } else if (update != null && !later) {
        // the daily check can clear the offer while the dialog is up
        val offer = update!!
        UpdateDialog(offer, updating, onLater = { later = true }) {
            updating = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { graph.updater.install(graph.updater.download(offer)) }
                } catch (e: IOException) {
                    Log.w(AntoineApp.TAG, "the update download failed", e)
                    Toast.makeText(context, R.string.update_failed, Toast.LENGTH_LONG).show()
                } catch (e: IllegalStateException) {
                    Log.w(AntoineApp.TAG, "the update failed a check", e)
                    Toast.makeText(context, R.string.update_failed, Toast.LENGTH_LONG).show()
                } catch (e: SecurityException) {
                    Log.w(AntoineApp.TAG, "Android refused the update", e)
                    Toast.makeText(context, R.string.update_failed, Toast.LENGTH_LONG).show()
                } finally {
                    updating = false
                    later = true
                }
            }
        }
    }
    if (about) {
        BackHandler { about = false }
        AboutScreen { about = false }
        return
    }
    if (settings) {
        val mobileData by graph.settings.mobileData.collectAsStateWithLifecycle()
        val signedIn by graph.cookies.signedIn.collectAsStateWithLifecycle()
        BackHandler { settings = false }
        var betas by remember { mutableStateOf(graph.settings.betas) }
        SettingsScreen(
            mobileData, signedIn, graph.settings::setMobileData, signIn, graph.cookies::signOut, report, { about = true },
            betas = betas,
            onBetas = { graph.settings.betas = it; betas = it; graph.updater.forget() },
        ) { settings = false }
        return
    }
    // Back while downloading leaves the app and the job goes on; elsewhere it steps back, as Event.Back says
    BackHandler(enabled = state.phase !is Phase.Input && state.phase !is Phase.Downloading) { model.onEvent(Event.Back) }
    val actions = Actions(model::onEvent, model::onInput, model::retry, model::allowMobileData, signIn) { settings = true }
    BoxWithConstraints {
        // a medium or wider window (600 dp, Material's breakpoint) has room for the jobs beside the flow
        if (maxWidth < 600.dp) {
            Screen(state, list.find { it.id == id }, refused, actions)
        } else {
            Row(Modifier.fillMaxSize()) {
                Screen(state, list.find { it.id == id }, refused, actions, Modifier.weight(1f))
                VerticalDivider()
                Surface(Modifier.weight(1f).fillMaxHeight()) {
                    JobsPane(
                        list,
                        onCancel = graph.jobs::cancel,
                        onRetry = { graph.jobs.retry(it); graph.startWork(context) },
                        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
                    )
                }
            }
        }
    }
}

/** Stateless, for previews and UI tests. */
@Composable
fun Screen(state: FlowState, job: Job?, refused: Boolean, actions: Actions, modifier: Modifier = Modifier) {
    val res = LocalContext.current.resources
    // a playlist's rows are list items; every other phase is one item
    val form = if (state.phase == Phase.Picking) rememberPickForm(state) else null
    Surface(modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
            contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (form != null) {
                picking(state, form, onDownload = { pickEvent(state, form, res)?.let(actions.onEvent) }, onBack = { actions.onEvent(Event.Back) })
            } else {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        when (val phase = state.phase) {
                            is Phase.Input -> InputPane(state, phase, actions)
                            is Phase.Probing -> ProbingPane(phase, actions)
                            is Phase.Downloading -> DownloadingPane(state, job, refused, actions)
                            is Phase.Done -> DonePane(phase, actions)
                            is Phase.Error -> ErrorPane(phase, actions)
                            Phase.Picking -> Unit
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Title(text: String) {
    // a new phase is read out once by TalkBack (§7.3); progress text is not a live region, so ticks stay quiet
    Text(text, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
}

@Composable
private fun InputPane(state: FlowState, phase: Phase.Input, actions: Actions) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val submit = { actions.onEvent(Event.Submit(state.urlInput)) }
    Title(stringResource(R.string.input_title))
    Text(stringResource(R.string.input_subhead), style = MaterialTheme.typography.bodyLarge)
    OutlinedTextField(
        value = state.urlInput,
        onValueChange = actions.onInput,
        label = { Text(stringResource(R.string.link_label)) },
        placeholder = { Text(stringResource(R.string.link_hint)) },
        singleLine = true,
        isError = phase.warning != null,
        supportingText = phase.warning?.let { { Text(stringResource(R.string.not_a_link)) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { submit() }),
        modifier = Modifier.fillMaxWidth(),
    )
    // buttons wrap to a new line at a large font size (§7.3)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = {
            scope.launch {
                val text = clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                if (text != null) actions.onEvent(Event.Submit(firstUrl(text) ?: text))
            }
        }) { Text(stringResource(R.string.paste)) }
        Button(onClick = submit) { Text(stringResource(R.string.go)) }
        TextButton(onClick = actions.onSettings) { Text(stringResource(R.string.settings)) }
    }
    if (state.history.isNotEmpty()) {
        Text(stringResource(R.string.recent), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        for (link in state.history) {
            TextButton(onClick = { actions.onEvent(Event.Submit(link)) }, modifier = Modifier.fillMaxWidth()) {
                Text(shortLink(link), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun ProbingPane(phase: Phase.Probing, actions: Actions) {
    CircularProgressIndicator()
    Text(phase.status?.let(::sentence) ?: stringResource(R.string.probing), style = MaterialTheme.typography.bodyLarge)
    OutlinedButton(onClick = { actions.onEvent(Event.Back) }) { Text(stringResource(R.string.cancel)) }
}

@Composable
internal fun Thumbnail(url: String) {
    val width = with(androidx.compose.ui.platform.LocalDensity.current) { 480.dp.roundToPx() }
    val bitmap by produceState<Bitmap?>(null, url) { value = withContext(Dispatchers.IO) { Thumbnails.load(url, width) } }
    bitmap?.let {
        // decorative: the title next to it says what it is
        Image(
            it.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth().aspectRatio(16f / 9f),
        )
    }
}

@Composable
internal fun choiceLabel(choice: Choice): String {
    val name = when {
        choice.kind == ChoiceKind.Audio -> stringResource(R.string.mp3)
        choice.height != null -> "${choice.height}p"
        else -> stringResource(R.string.best_available)
    }
    return choice.approxBytes?.let { "$name · ${stringResource(R.string.about_size, formatBytes(it))}" } ?: name
}

@Composable
private fun DownloadingPane(state: FlowState, job: Job?, refused: Boolean, actions: Actions) {
    Title(job?.title ?: state.url)
    val running = job?.state as? JobState.Running
    when {
        running == null -> {
            Text(stringResource(R.string.queued_state))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        running.waiting == Waiting.Network -> Text(stringResource(R.string.waiting_network))
        running.waiting == Waiting.Wifi -> {
            Text(stringResource(R.string.waiting_wifi))
            Button(onClick = actions.onAllowMobileData) { Text(stringResource(R.string.use_mobile_data)) }
        }
        running.step != null -> {
            Text(stringResource(R.string.processing, running.step))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        else -> {
            val total = running.total
            if (total != null && total > 0) {
                LinearProgressIndicator(progress = { (running.downloaded.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.downloaded_of, formatBytes(running.downloaded.toDouble()), formatBytes(total.toDouble())))
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stringResource(R.string.downloaded, formatBytes(running.downloaded.toDouble())))
            }
        }
    }
    if (running?.item != null && running.items != null) Text(stringResource(R.string.item_of, running.item, running.items))
    if (refused) Text(stringResource(R.string.start_refused), color = MaterialTheme.colorScheme.error)
    val context = LocalContext.current
    if (!context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
        Text(stringResource(R.string.notifications_off), style = MaterialTheme.typography.bodySmall)
    }
    OutlinedButton(onClick = { actions.onEvent(Event.Back) }) { Text(stringResource(R.string.cancel)) }
}

@Composable
private fun DonePane(phase: Phase.Done, actions: Actions) {
    val context = LocalContext.current
    Title(stringResource(R.string.done_title))
    val audio = phase.files.firstOrNull()?.location?.contains("/audio/") == true
    Text(stringResource(if (audio) R.string.done_where_audio else R.string.done_where_video))
    for (file in phase.files) {
        val uri = Uri.parse(file.location)
        val name by produceState(uri.lastPathSegment.orEmpty(), uri) { withContext(Dispatchers.IO) { displayName(context, uri) }?.let { value = it } }
        Text(name, style = MaterialTheme.typography.bodyLarge)
        // buttons wrap to a new line at a large font size (§7.3)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { open(context, file) }) { Text(stringResource(R.string.open)) }
            OutlinedButton(onClick = { share(context, file) }) { Text(stringResource(R.string.share)) }
        }
    }
    phase.warning?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    OutlinedButton(onClick = { actions.onEvent(Event.Back) }) { Text(stringResource(R.string.another)) }
}

@Composable
private fun ErrorPane(phase: Phase.Error, actions: Actions) {
    Title(stringResource(R.string.error_title))
    Text(failureText(phase.failure), style = MaterialTheme.typography.bodyLarge)
    // signed in, YouTube trusts the request; then Try again
    if (phase.failure == Failure.BotCheck) Button(onClick = actions.onSignIn) { Text(stringResource(R.string.sign_in)) }
    // buttons wrap to a new line at a large font size (§7.3)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = actions.onRetry) { Text(stringResource(R.string.try_again)) }
        OutlinedButton(onClick = { actions.onEvent(Event.Back) }) { Text(stringResource(R.string.back)) }
    }
}

@Composable
internal fun failureText(failure: Failure): String = when (failure) {
    Failure.BotCheck -> stringResource(R.string.failure_bot_check)
    Failure.ExpiredLink -> stringResource(R.string.failure_expired_link)
    is Failure.Stalled -> stringResource(R.string.failure_stalled, failure.seconds)
    Failure.NoSpace -> stringResource(R.string.failure_no_space)
    Failure.TimeLimit -> stringResource(R.string.failure_time_limit)
    Failure.Interrupted -> stringResource(R.string.failure_interrupted)
    is Failure.Network -> stringResource(R.string.failure_network)
    is Failure.Tool -> failure.message.ifBlank { stringResource(R.string.failure_tool) }
}

/** The shared flow writes lower-case messages for a terminal; a screen starts them with a capital. */
fun sentence(text: String) = text.replaceFirstChar { it.uppercase() }

/** "https://www.youtube.com/watch?v=x" → "youtube.com/watch?v=x". */
fun shortLink(link: String) = link.replaceFirst(Regex("^https?://(www\\.)?", RegexOption.IGNORE_CASE), "")

private fun displayName(context: Context, uri: Uri): String? =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }

private fun open(context: Context, file: SavedFile) {
    val uri = Uri.parse(file.location)
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, context.contentResolver.getType(uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    start(context, view)
}

/** Read access is granted by hand, with ClipData too: Android 18 stops granting it for EXTRA_STREAM (plan §3.7). */
private fun share(context: Context, file: SavedFile) {
    val uri = Uri.parse(file.location)
    val send = Intent(Intent.ACTION_SEND)
        .setType(context.contentResolver.getType(uri) ?: "*/*")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(null, uri)
    start(context, Intent.createChooser(send, null))
}

internal fun start(context: Context, intent: Intent) {
    try {
        context.startActivity(intent)
    } catch (ignored: ActivityNotFoundException) {
        // no app opens this type; nothing else to do here
    }
}

/** A newer release: update now, or later. When another installer manages the app, it only says so. */
@Composable
private fun UpdateDialog(update: Update, updating: Boolean, onLater: () -> Unit, onUpdate: () -> Unit) {
    AlertDialog(
        onDismissRequest = { if (!updating) onLater() },
        title = { Text(stringResource(R.string.update_title, update.version)) },
        text = {
            Text(
                stringResource(
                    when {
                        update.apk == null -> R.string.update_elsewhere
                        updating -> R.string.update_downloading
                        else -> R.string.update_text
                    },
                ),
            )
        },
        confirmButton = {
            if (update.apk == null) {
                TextButton(onClick = onLater) { Text(stringResource(R.string.ok)) }
            } else {
                TextButton(onClick = onUpdate, enabled = !updating) { Text(stringResource(R.string.update_now)) }
            }
        },
        dismissButton = if (update.apk == null) null else ({
            TextButton(onClick = onLater, enabled = !updating) { Text(stringResource(R.string.update_later)) }
        }),
    )
}
