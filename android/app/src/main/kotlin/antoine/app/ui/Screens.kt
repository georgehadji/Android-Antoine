package antoine.app.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import antoine.app.AntoineApp
import antoine.app.AppGraph
import antoine.app.Job
import antoine.app.JobRunner
import antoine.app.JobState
import antoine.app.Quality
import antoine.app.R
import antoine.app.SignInActivity
import antoine.app.Update
import antoine.app.UpdateCheck
import antoine.app.Waiting
import antoine.app.isSubtitles
import antoine.app.progressText
import antoine.app.viewIntent
import antoine.core.Failure
import antoine.core.SavedFile
import antoine.core.flow.Event
import antoine.core.flow.FlowState
import antoine.core.flow.Phase
import antoine.core.flow.reduce
import antoine.core.url.firstUrl
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The widest a column of text and controls gets, on a tablet or a phone on its side. */
internal val COLUMN = 520.dp

/** What the screens can ask for besides core's events. */
class Actions(
    val onEvent: (Event) -> Unit,
    val onInput: (String) -> Unit,
    val onRetry: () -> Unit,
    val onAllowMobileData: () -> Unit,
    val onSignIn: () -> Unit = {},
    val onSettings: () -> Unit = {},
    val jobs: JobActions = JobActions(),
    /** Ends the download on screen. */
    val onCancel: () -> Unit = {},
    /** Leaves the download on screen, which goes on. */
    val onLeave: () -> Unit = {},
)

private enum class Page { Main, Settings, About }

/** The one screen: the phase decides what shows, as in the desktop's App.tsx (docs/ANDROID-PLAN.md §3.7). */
@Composable
fun MainScreen(model: MainViewModel, graph: AppGraph) {
    val context = LocalContext.current
    var page by rememberSaveable { mutableStateOf(Page.Main) }
    // a link shared while Settings is open would load behind it
    LaunchedEffect(Unit) { model.shared.collect { page = Page.Main } }
    val signIn = { context.startActivity(Intent(context, SignInActivity::class.java)) }
    val scope = rememberCoroutineScope()
    // the report and the check read exit traces and files, so they stay off the main thread
    val report: () -> Unit = {
        scope.launch { graph.diagnostics.sendReport(context, withContext(Dispatchers.IO) { graph.diagnostics.report() }) }
    }
    // the first start shows the fair-use note; a start after a crash offers the report
    var note by rememberSaveable { mutableStateOf(!graph.settings.noteSeen) }
    // null until checked
    var stopped by rememberSaveable { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) { if (stopped == null) stopped = withContext(Dispatchers.IO) { graph.diagnostics.stoppedUnexpectedly() } }
    // once a day at most (Updater); "Later" holds until the next start
    val update by graph.updater.available.collectAsStateWithLifecycle()
    var later by rememberSaveable { mutableStateOf(false) }
    // the user asked for this one: it shows even after "Later"
    val asked by graph.updater.asked.collectAsStateWithLifecycle()
    LaunchedEffect(asked) {
        if (asked == UpdateCheck.Found) {
            later = false
            graph.updater.clearAsked()
        }
    }
    val updating by graph.updater.updating.collectAsStateWithLifecycle()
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
    } else if (update != null && (updating || !later)) {
        // the daily check can clear the offer while the dialog is up
        val offer = update!!
        UpdateDialog(offer, updating, onLater = { later = true }) {
            graph.updater.start(offer)
            // the dialog stays while the update runs, and goes when it ends
            later = true
        }
    }
    val back = if (page == Page.About) Page.Settings else Page.Main
    Slides(page, { it.ordinal }, back.takeIf { it != page }, onBack = { page = back }) { shown ->
        when (shown) {
            Page.Main -> MainPage(model, graph, signIn) {
                // the last check's result is old news by now
                graph.updater.clearAsked()
                page = Page.Settings
            }
            Page.Settings ->
                SettingsHost(graph, model, signIn, report, onAbout = { page = Page.About }) { page = Page.Main }
            Page.About -> AboutScreen { page = Page.Settings }
        }
    }
}

/** The flow, with the jobs under its link box or beside it. */
@Composable
private fun MainPage(model: MainViewModel, graph: AppGraph, onSignIn: () -> Unit, onSettings: () -> Unit) {
    val state by model.flow.collectAsStateWithLifecycle()
    val id by model.jobId.collectAsStateWithLifecycle()
    val refused by model.startRefused.collectAsStateWithLifecycle()
    val quality by graph.settings.quality.collectAsStateWithLifecycle()
    // progress reaches the screen 4 times a second at most. Not sample(): its ticker woke the main thread 4 times a
    // second even with nothing running (§6 CPU). A StateFlow drops the values that come in during the pause.
    val sampled = remember(graph) { graph.jobs.jobs.transform { emit(it); delay(250.milliseconds) } }
    val list by sampled.collectAsStateWithLifecycle(remember(graph) { graph.jobs.jobs.value })
    val latest by model.undoable.offer.collectAsStateWithLifecycle()
    val notices = remember { SnackbarHostState() }
    val cancelled = stringResource(R.string.cancelled_notice)
    val removed = stringResource(R.string.removed_notice)
    val undo = stringResource(R.string.undo)
    // a newer offer takes the place of the one on show
    LaunchedEffect(latest) {
        val offer = latest ?: return@LaunchedEffect
        // back from Settings much later, a cancelled download's files are gone
        val late = offer is Undo.Cancelled &&
            System.currentTimeMillis() - (graph.jobs.get(offer.id)?.since ?: 0) >= JobRunner.UNDO_TIME.inWholeMilliseconds
        val words = if (offer is Undo.Cancelled) cancelled else removed
        val takeBack = !late && notices.showSnackbar(words, undo, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed
        model.undoable.end(offer, takeBack)
    }
    AskForNotifications(state.phase is Phase.Downloading, graph.settings)
    val jobActions = JobActions(
        onCancel = model.undoable::cancel,
        onRetry = model::retry,
        onAllowMobileData = graph.jobs::allowMobileData,
        onShow = model::show,
        onRemove = { model.undoable.remove(setOf(it)) },
        onClear = model.undoable::removeFinished,
    )
    val actions = Actions(
        model::onEvent, model::onInput, model::retry, model::allowMobileData, onSignIn, onSettings, jobActions,
        onCancel = { id?.let(model.undoable::cancel) },
        onLeave = model::leave,
    )
    BoxWithConstraints {
        // a medium or wider window (600 dp, Material's breakpoint) has room for the jobs beside the flow
        if (maxWidth < 600.dp) {
            Screen(state, list.find { it.id == id }, refused, actions, jobs = startScreenJobs(list), quality = quality)
        } else {
            Row(Modifier.fillMaxSize()) {
                Screen(state, list.find { it.id == id }, refused, actions, Modifier.weight(1f), quality = quality)
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Surface(Modifier.weight(1f).fillMaxHeight()) {
                    JobsPane(
                        list,
                        jobActions,
                        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.End)),
                    )
                }
            }
        }
        // at the end: on a wide window, over the jobs and not over the Download button
        SnackbarHost(notices, Modifier.align(Alignment.BottomEnd).windowInsetsPadding(WindowInsets.safeDrawing).widthIn(max = COLUMN)) {
            Snackbar(it, shape = CardShape)
        }
    }
}

/** Stateless, for previews and UI tests. [jobs] show under the link box; empty where the jobs have a pane of their own. */
@Composable
fun Screen(
    state: FlowState,
    job: Job?,
    refused: Boolean,
    actions: Actions,
    modifier: Modifier = Modifier,
    jobs: List<Job> = emptyList(),
    quality: Quality = Quality.Best,
) {
    val now = Shown(state, job, refused)
    val leave = { if (state.phase is Phase.Downloading) actions.onLeave() else actions.onEvent(Event.Back) }
    // every phase came from the link box and goes back to it; between themselves they change in place
    Slides(
        state.phase::class,
        depth = { if (it == Phase.Input::class) 0 else 1 },
        back = Phase.Input::class.takeIf { state.phase !is Phase.Input },
        onBack = leave,
        modifier = modifier.fillMaxSize(),
    ) { phase ->
        val current = phase == state.phase::class
        // the one that leaves keeps what it showed; the one a back gesture uncovers shows what Back leads to
        val held = remember { mutableStateOf(if (current) now else now.copy(state = reduce(state, Event.Back).state)) }
        if (current) held.value = now
        Surface(Modifier.fillMaxSize()) { PhasePane(held.value, jobs, quality, actions) }
    }
}

/** What a phase's screen shows of the flow and its job. */
private data class Shown(val state: FlowState, val job: Job?, val refused: Boolean)

@Composable
private fun PhasePane(shown: Shown, jobs: List<Job>, quality: Quality, actions: Actions) {
    val res = LocalResources.current
    val state = shown.state
    when (val phase = state.phase) {
        is Phase.Input -> InputPane(state, phase, jobs, actions)
        is Phase.Probing -> Centred(Alignment.TopCenter) { ProbingPane(state, actions) }
        Phase.Picking -> {
            val form = rememberPickForm(state, quality)
            PickingPane(state, form, { pickEvent(state, form, res)?.let(actions.onEvent) }) { actions.onEvent(Event.Back) }
        }
        is Phase.Downloading -> Centred { DownloadingPane(state, shown.job, shown.refused, actions) }
        is Phase.Done -> Centred { DonePane(phase, actions) }
        is Phase.Error -> Centred { ErrorPane(phase, actions) }
    }
}

/** One thing in the middle of the screen, in a comfortable column; it scrolls when the text is large or the window low. */
@Composable
private fun Centred(place: Alignment = Alignment.Center, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = place) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).widthIn(max = COLUMN).fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
private fun Title(text: String, style: TextStyle = MaterialTheme.typography.headlineMedium) {
    // a new phase is read out once by TalkBack (§7.3); progress text is not a live region, so ticks stay quiet
    Text(text, style = style, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
}

@Composable
private fun InputPane(state: FlowState, phase: Phase.Input, jobs: List<Job>, actions: Actions) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val typed = state.urlInput.isNotBlank()
    val low = lowWindow()
    val submit = { if (typed) actions.onEvent(Event.Submit(state.urlInput)) }
    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .verticalScroll(rememberScrollState())
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
            IconButton(actions.onSettings) {
                Icon(
                    Icons.Gear,
                    contentDescription = stringResource(R.string.settings),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.iconSize(24),
                )
            }
        }
        Column(
            Modifier.widthIn(max = COLUMN).fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = if (low) 0.dp else 40.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(painterResource(R.drawable.logo), contentDescription = null, modifier = Modifier.padding(bottom = if (low) 0.dp else 16.dp))
            Title(stringResource(R.string.input_title))
            Quiet(stringResource(R.string.input_subhead))
            Field(
                value = state.urlInput,
                onValue = actions.onInput,
                label = stringResource(R.string.link_label),
                hint = stringResource(R.string.link_hint),
                icon = Icons.Link,
                wrong = phase.warning != null,
                keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                onKeyboard = KeyboardActions(onGo = { submit() }),
                modifier = Modifier.fillMaxWidth().padding(top = if (low) 0.dp else 20.dp),
            )
            if (phase.warning != null) Problem(stringResource(R.string.not_a_link))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // the next step is the blue one: Paste for an empty box, then Go
                Pill(stringResource(R.string.paste), {
                    scope.launch {
                        val text = clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                        if (text.isNullOrBlank()) {
                            Toast.makeText(context, R.string.paste_empty, Toast.LENGTH_SHORT).show()
                        } else {
                            actions.onEvent(Event.Submit(firstUrl(text) ?: text))
                        }
                    }
                }, Modifier.weight(1f), if (typed) Kind.Quiet else Kind.Accent, Icons.Clipboard)
                Pill(stringResource(R.string.go), submit, Modifier.weight(1f), Kind.Accent, enabled = typed)
            }
            if (jobs.isNotEmpty()) Downloads(jobs, actions.jobs)
            if (state.history.isNotEmpty()) Recent(state.history) { actions.onEvent(Event.Submit(it)) }
        }
    }
}

@Composable
private fun Recent(links: List<String>, onPick: (String) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        GroupLabel(stringResource(R.string.recent))
        Group {
            links.forEachIndexed { index, link ->
                Cell(first = index == 0, Modifier.clickable(role = Role.Button) { onPick(link) }) {
                    Text(shortLink(link), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Chevron()
                }
            }
        }
    }
}

/** The shape of what comes next, breathing while the link is looked at. */
@Composable
private fun ProbingPane(state: FlowState, actions: Actions) {
    val breath by rememberInfiniteTransition(label = "breath")
        .animateFloat(1f, 0.45f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "breath")
    val blank = MaterialTheme.colorScheme.secondaryContainer
    val lines = @Composable {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.fillMaxWidth(0.8f).height(18.dp).background(blank, CircleShape))
            Box(Modifier.fillMaxWidth(0.45f).height(14.dp).background(blank, CircleShape))
        }
    }
    // where the picture and the title will be (Picking.kt): the picking screen has Back above them
    val look = Modifier.padding(top = 24.dp).fillMaxWidth().graphicsLayer { alpha = breath }
    if (lowWindow()) {
        Row(look, Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Box(Modifier.width(160.dp).aspectRatio(16f / 9f).background(blank, CardShape))
            lines()
        }
    } else {
        Column(look, Arrangement.spacedBy(16.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(blank, CardShape))
            lines()
        }
    }
    // not the phase's status: those are yt-dlp's own words, for a terminal
    Title(stringResource(R.string.probing), MaterialTheme.typography.titleMedium)
    Text(
        shortLink(state.url),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Pill(stringResource(R.string.cancel), { actions.onEvent(Event.Back) }, Modifier.padding(top = 12.dp))
}

@Composable
private fun DownloadingPane(state: FlowState, job: Job?, refused: Boolean, actions: Actions) {
    val running = job?.state as? JobState.Running
    state.info?.thumbnail?.let { Thumbnail(it) }
    Title(job?.title ?: shortLink(state.url), MaterialTheme.typography.headlineSmall)
    val done = running?.let(::fraction)
    if (done != null) Text(stringResource(R.string.percent, (done * 100).toInt()), style = MaterialTheme.typography.displaySmall)
    // waiting for its turn or for the phone's network isn't progress, so it has no bar
    if (running != null && running.waiting == null) Bar(done, Modifier.padding(vertical = 4.dp))
    Quiet(if (running == null) stringResource(R.string.queued_state) else progressText(LocalResources.current, running))
    if (running?.waiting == Waiting.Wifi) {
        Pill(stringResource(R.string.use_mobile_data), actions.onAllowMobileData, Modifier.fillMaxWidth(), Kind.Accent)
    }
    // opening the app again starts the job, and then this is no longer true
    if (refused && running == null) Problem(stringResource(R.string.start_refused))
    NotificationsOff()
    Pill(stringResource(R.string.another), actions.onLeave, Modifier.padding(top = 12.dp))
    Pill(stringResource(R.string.cancel), actions.onCancel, kind = Kind.Plain)
}

@Composable
private fun DonePane(phase: Phase.Done, actions: Actions) {
    val context = LocalContext.current
    Mark(Icons.Check, MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.tertiaryContainer)
    Title(stringResource(R.string.done_title))
    Quiet(stringResource(R.string.done_where, folder(phase.files)))
    phase.warning?.let {
        Problem(stringResource(R.string.some_failed))
        Details(toolWords(it) ?: failureText(it))
    }
    val file = phase.files.singleOrNull()
    if (file == null) {
        Group(Modifier.padding(top = 8.dp)) {
            phase.files.forEachIndexed { index, one ->
                val name = fileName(one)
                val icon = fileIcon(one, name.isSubtitles)
                FileCell(icon, name, onOpen = { open(context, one) }, onShare = { share(context, one) }, first = index == 0) {
                    Text(name, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    } else {
        val name = fileName(file)
        Group(Modifier.padding(top = 8.dp)) {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    fileIcon(file, name.isSubtitles),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.iconSize(24),
                )
                Text(name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            }
            Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Pill(stringResource(R.string.open), { open(context, file) }, Modifier.weight(1f), Kind.Accent, about = name)
                Pill(stringResource(R.string.share), { share(context, file) }, Modifier.weight(1f), icon = Icons.Share, about = name)
            }
        }
    }
    Pill(stringResource(R.string.another), { actions.onEvent(Event.Back) }, kind = Kind.Plain)
}

@Composable
private fun ErrorPane(phase: Phase.Error, actions: Actions) {
    Mark(Icons.Alert, MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.errorContainer)
    Title(stringResource(R.string.error_title), MaterialTheme.typography.titleLarge)
    Quiet(failureText(phase.failure))
    // signed in, YouTube trusts the request; then Try again
    val bot = phase.failure == Failure.BotCheck
    val wide = Modifier.fillMaxWidth()
    if (bot) Pill(stringResource(R.string.sign_in), actions.onSignIn, wide.padding(top = 12.dp), Kind.Accent)
    Pill(stringResource(R.string.try_again), actions.onRetry, if (bot) wide else wide.padding(top = 12.dp), if (bot) Kind.Quiet else Kind.Accent)
    Pill(stringResource(R.string.back), { actions.onEvent(Event.Back) }, kind = Kind.Plain)
    toolWords(phase.failure)?.let { Details(it) }
}

/** The tool's own words, for whoever wants to look further or report it. */
@Composable
private fun Details(words: String) {
    var open by rememberSaveable { mutableStateOf(false) }
    if (open) {
        SelectionContainer { Quiet(words, MaterialTheme.typography.bodySmall) }
    } else {
        Pill(stringResource(R.string.details), { open = true }, kind = Kind.Plain)
    }
}

/** "https://www.youtube.com/watch?v=x" → "youtube.com/watch?v=x". */
fun shortLink(link: String) = link.replaceFirst(Regex("^https?://(www\\.)?", RegexOption.IGNORE_CASE), "")

/** Where a download's [files] are, as the phone's file app names it. All of them are of one kind. */
@Composable
internal fun folder(files: List<SavedFile>) =
    stringResource(if (files.firstOrNull()?.isAudio == true) R.string.folder_audio else R.string.folder_video)

internal val SavedFile.isAudio get() = "/audio/" in location

/** The file's name as Android shows it; its number until that is known. */
@Composable
private fun fileName(file: SavedFile): String {
    val context = LocalContext.current
    val uri = Uri.parse(file.location)
    val name by produceState(uri.lastPathSegment.orEmpty(), uri) {
        withContext(Dispatchers.IO) {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }?.let { value = it }
    }
    return name
}

internal fun open(context: Context, file: SavedFile) {
    start(context, viewIntent(context.contentResolver, file))
}

/** Read access is granted by hand, with ClipData too: Android 18 stops granting it for EXTRA_STREAM (plan §3.7). */
internal fun share(context: Context, file: SavedFile) {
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
        Toast.makeText(context, R.string.no_app, Toast.LENGTH_LONG).show()
    } catch (e: SecurityException) {
        // a file that was deleted, or saved before a reinstall: Android won't let the app hand it over
        Log.w(AntoineApp.TAG, "Android refused to open a file", e)
        Toast.makeText(context, R.string.file_gone, Toast.LENGTH_LONG).show()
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
