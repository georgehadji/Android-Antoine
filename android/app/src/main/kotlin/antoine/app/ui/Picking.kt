package antoine.app.ui

import android.content.res.Resources
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import antoine.app.Quality
import antoine.app.R
import antoine.core.clip.ClipResult
import antoine.core.clip.parseClip
import antoine.core.flow.Event
import antoine.core.flow.FlowState
import antoine.core.format.formatBytes
import antoine.core.format.formatDuration
import antoine.core.ytdlp.Choice
import antoine.core.ytdlp.ChoiceKind
import antoine.core.ytdlp.PlaylistEntry
import antoine.core.ytdlp.VideoInfo
import kotlinx.coroutines.launch

/** What the picking screen holds while the user decides; saved with the screen, per link. */
class PickForm(
    val selected: MutableIntState,
    /** Ticked playlist videos, numbered from 1 as yt-dlp counts them. */
    val ticked: MutableState<List<Int>>,
    val from: MutableState<String>,
    val to: MutableState<String>,
    val problem: MutableState<String?>,
    /** The clip's [problem] is in its end, not its start. */
    val endWrong: MutableState<Boolean>,
)

@Composable
fun rememberPickForm(state: FlowState, quality: Quality): PickForm {
    val count = state.info?.entries?.size ?: 0
    return PickForm(
        rememberSaveable(state.url) { mutableIntStateOf(quality.pick(state.choices)) },
        // all ticked to start, as on the desktop
        rememberSaveable(state.url) { mutableStateOf((1..count).toList()) },
        rememberSaveable(state.url) { mutableStateOf("") },
        rememberSaveable(state.url) { mutableStateOf("") },
        rememberSaveable(state.url) { mutableStateOf<String?>(null) },
        rememberSaveable(state.url) { mutableStateOf(false) },
    )
}

/**
 * The event for the Download button, or null with [PickForm.problem] set. All videos of a playlist need no list:
 * yt-dlp takes the whole playlist. A clip is only for one video or its sound.
 */
fun pickEvent(state: FlowState, form: PickForm, res: Resources): Event.Pick? {
    val index = form.selected.intValue
    val entries = state.info?.takeIf { it.type == "playlist" }?.entries
    if (entries != null) {
        val ticked = form.ticked.value
        if (ticked.isEmpty()) {
            form.problem.value = res.getString(R.string.tick_one)
            return null
        }
        return Event.Pick(index, items = if (ticked.size == entries.size) null else ticked.sorted())
    }
    // the times may still hold text from before the subtitles were ticked
    if (!hasPart(state, form)) return Event.Pick(index)
    val result = parseClip(form.from.value, form.to.value, state.info?.duration)
    val problem = when (result) {
        ClipResult.All -> return Event.Pick(index)
        is ClipResult.Cut -> return Event.Pick(index, clip = result.clip)
        is ClipResult.StartNotATime -> res.getString(R.string.clip_start_not_time, result.text)
        is ClipResult.EndNotATime -> res.getString(R.string.clip_end_not_time, result.text)
        ClipResult.EndBeforeStart -> res.getString(R.string.clip_end_before_start)
        is ClipResult.StartPastEnd -> res.getString(R.string.clip_past_end, formatDuration(result.duration))
    }
    form.problem.value = problem
    form.endWrong.value = result is ClipResult.EndNotATime || result == ClipResult.EndBeforeStart
    return null
}

/** Only a video or its sound has a part to cut; subtitles don't. */
private fun hasPart(state: FlowState, form: PickForm) = state.choices.getOrNull(form.selected.intValue)?.kind != ChoiceKind.Subtitles

/** What to save. The list scrolls; Back and Download stay in reach above and below it. */
@Composable
fun PickingPane(state: FlowState, form: PickForm, onDownload: () -> Unit, onBack: () -> Unit) {
    val info = state.info ?: return
    val entries = info.entries?.takeIf { info.type == "playlist" }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val download = {
        onDownload()
        // what is wrong with a clip shows at its fields, the last item, which can be off the screen
        if (entries == null && form.problem.value != null) scope.launch { list.animateScrollToItem(list.layoutInfo.totalItemsCount - 1) }
    }
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BackBar(stringResource(R.string.back), onBack)
        EdgeLine(list.canScrollBackward)
        LazyColumn(
            Modifier.weight(1f).widthIn(max = COLUMN).fillMaxWidth(),
            state = list,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp),
        ) {
            item { Heading(info, entries?.size) }
            item { Choices(state.choices, form.selected) }
            // after the choices: a long list would hide them
            if (entries != null) videos(entries, form)
            if (entries == null && hasPart(state, form)) item { ClipFields(form, info.duration) }
        }
        EdgeLine(true)
        Column(
            Modifier.widthIn(max = COLUMN).fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (entries != null) form.problem.value?.let { Problem(it) }
            val count = if (entries == null) 0 else form.ticked.value.size
            val label = if (count == 0) stringResource(R.string.download) else pluralStringResource(R.plurals.download_videos, count, count)
            Pill(label, { download() }, Modifier.fillMaxWidth(), Kind.Accent, Icons.Download)
        }
    }
}

@Composable
private fun Heading(info: VideoInfo, count: Int?) {
    val length = info.duration?.takeIf { count == null }?.let(::formatDuration)
    // in a low window a picture of full width would hide the title and every choice
    val picture = info.thumbnail
    if (picture != null && lowWindow()) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(160.dp)) { Thumbnail(picture, badge = length) }
            HeadingText(info, count, length, Modifier.weight(1f))
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            picture?.let { Thumbnail(it, badge = length) }
            HeadingText(info, count, length)
        }
    }
}

@Composable
private fun HeadingText(info: VideoInfo, count: Int?, length: String?, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            info.title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
        )
        // the length is on the picture; without one it goes here
        val detail = listOfNotNull(
            count?.let { stringResource(R.string.playlist_count, it) } ?: info.uploader,
            length.takeIf { info.thumbnail == null },
        )
        if (detail.isNotEmpty()) {
            Text(detail.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A playlist's videos as list items, so 1,000 of them build only the rows on screen (plan §3.7). */
private fun LazyListScope.videos(entries: List<PlaylistEntry>, form: PickForm) {
    item {
        val ticked = form.ticked.value
        val all = ticked.size == entries.size
        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.videos_ticked, ticked.size, entries.size),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(start = 16.dp).semantics { heading() },
            )
            Pill(stringResource(if (all) R.string.select_none else R.string.select_all), {
                form.ticked.value = if (all) emptyList() else (1..entries.size).toList()
                form.problem.value = null
            }, kind = Kind.Plain)
        }
    }
    items(entries.size) { index ->
        val number = index + 1
        val entry = entries[index]
        val on = number in form.ticked.value
        Box(Modifier.groupRow(index, entries.size)) {
            Cell(
                first = index == 0,
                Modifier.toggleable(on, role = Role.Checkbox) {
                    form.ticked.value = if (on) form.ticked.value - number else form.ticked.value + number
                    form.problem.value = null
                },
            ) {
                Tick(on)
                Text(entry.title ?: stringResource(R.string.video_n, number), modifier = Modifier.weight(1f))
                entry.duration?.let {
                    Text(formatDuration(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private val GROUPS =
    listOf(ChoiceKind.Video to R.string.videos, ChoiceKind.Audio to R.string.audio, ChoiceKind.Subtitles to R.string.subtitles)

@Composable
private fun Choices(choices: List<Choice>, selected: MutableIntState) {
    Column(Modifier.selectableGroup()) {
        for ((kind, label) in GROUPS) {
            val rows = choices.withIndex().filter { it.value.kind == kind }
            if (rows.isEmpty()) continue
            GroupLabel(stringResource(label))
            Group {
                for ((index, choice) in rows) {
                    val on = index == selected.intValue
                    Cell(
                        first = index == rows.first().index,
                        Modifier.selectable(selected = on, onClick = { selected.intValue = index }, role = Role.RadioButton),
                    ) {
                        val quiet = MaterialTheme.colorScheme.onSurfaceVariant
                        // with large text "Best" goes under the quality
                        FlowRow(Modifier.weight(1f), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                            Text(choiceName(choice))
                            // the top choice is the best a format offered by name, as on the desktop
                            if (index == 0 && choice.height != null) {
                                Text(stringResource(R.string.best), style = MaterialTheme.typography.labelMedium, color = quiet)
                            }
                        }
                        choice.approxBytes?.let {
                            Text(stringResource(R.string.about_size, formatBytes(it)), style = MaterialTheme.typography.bodyMedium, color = quiet)
                        }
                        Chosen(on)
                    }
                }
            }
        }
    }
}

@Composable
private fun choiceName(choice: Choice) = when {
    choice.kind == ChoiceKind.Audio -> stringResource(R.string.mp3)
    choice.kind == ChoiceKind.Subtitles -> choice.track.orEmpty().let { if (choice.automatic) stringResource(R.string.automatic, it) else it }
    choice.height != null -> "${choice.height}p"
    else -> stringResource(R.string.best_available)
}

/** Android's own keyboard for a time. Compose offers a number keyboard at most, and many of those have no colon. */
@OptIn(ExperimentalComposeUiApi::class)
private val timeKeyboard = PlatformTextInputInterceptor { request, next ->
    next.startInputMethod(object : PlatformTextInputMethodRequest {
        override fun createInputConnection(outAttributes: EditorInfo) = request.createInputConnection(outAttributes).also {
            outAttributes.inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
        }
    })
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ClipFields(form: PickForm, duration: Double?) = InterceptPlatformTextInput(timeKeyboard) {
    val problem = form.problem.value
    Column {
        GroupLabel(stringResource(R.string.only_part))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Field(
                value = form.from.value,
                onValue = { form.from.value = it; form.problem.value = null },
                label = stringResource(R.string.clip_start),
                hint = "0:00",
                wrong = problem != null && !form.endWrong.value,
                keyboard = KeyboardOptions(imeAction = ImeAction.Next),
                modifier = Modifier.weight(1f),
            )
            Field(
                value = form.to.value,
                onValue = { form.to.value = it; form.problem.value = null },
                label = stringResource(R.string.clip_end),
                hint = duration?.let(::formatDuration) ?: stringResource(R.string.clip_end_hint),
                wrong = problem != null && form.endWrong.value,
                keyboard = KeyboardOptions(imeAction = ImeAction.Done),
                modifier = Modifier.weight(1f),
            )
        }
        if (problem != null) Box(Modifier.padding(top = 8.dp)) { Problem(problem) }
        GroupNote(stringResource(R.string.clip_note))
    }
}
