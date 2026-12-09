package antoine.app.ui

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import antoine.app.R
import antoine.core.clip.ClipResult
import antoine.core.clip.parseClip
import antoine.core.flow.Event
import antoine.core.flow.FlowState
import antoine.core.format.formatDuration
import antoine.core.ytdlp.ChoiceKind

/** What the picking screen holds while the user decides; saved with the screen, per link. */
class PickForm(
    val selected: MutableIntState,
    /** Ticked playlist videos, numbered from 1 as yt-dlp counts them. */
    val ticked: MutableState<List<Int>>,
    val from: MutableState<String>,
    val to: MutableState<String>,
    val problem: MutableState<String?>,
)

@Composable
fun rememberPickForm(state: FlowState): PickForm {
    val count = state.info?.entries?.size ?: 0
    return PickForm(
        rememberSaveable(state.url) { mutableIntStateOf(0) },
        // all ticked to start, as on the desktop
        rememberSaveable(state.url) { mutableStateOf((1..count).toList()) },
        rememberSaveable(state.url) { mutableStateOf("") },
        rememberSaveable(state.url) { mutableStateOf("") },
        rememberSaveable(state.url) { mutableStateOf<String?>(null) },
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
    val problem = when (val result = parseClip(form.from.value, form.to.value, state.info?.duration)) {
        ClipResult.All -> return Event.Pick(index)
        is ClipResult.Cut -> return Event.Pick(index, clip = result.clip)
        is ClipResult.StartNotATime -> res.getString(R.string.clip_start_not_time, result.text)
        is ClipResult.EndNotATime -> res.getString(R.string.clip_end_not_time, result.text)
        ClipResult.EndBeforeStart -> res.getString(R.string.clip_end_before_start)
        is ClipResult.StartPastEnd -> res.getString(R.string.clip_past_end, formatDuration(result.duration))
    }
    form.problem.value = problem
    return null
}

/** The picking screen as list items, so a playlist of 1,000 videos builds only the rows on screen (plan §3.7). */
fun LazyListScope.picking(state: FlowState, form: PickForm, onDownload: () -> Unit, onBack: () -> Unit) {
    val info = state.info ?: return
    val entries = info.entries?.takeIf { info.type == "playlist" }
    item {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            info.thumbnail?.let { Thumbnail(it) }
            Text(info.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            val detail = listOfNotNull(
                entries?.let { stringResource(R.string.playlist_count, it.size) } ?: info.uploader,
                info.duration?.takeIf { entries == null }?.let(::formatDuration),
            )
            if (detail.isNotEmpty()) Text(detail.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (entries != null) {
        item {
            val ticked = form.ticked.value
            val all = ticked.size == entries.size
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.videos_ticked, ticked.size, entries.size),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                TextButton(onClick = {
                    form.ticked.value = if (all) emptyList() else (1..entries.size).toList()
                    form.problem.value = null
                }) { Text(stringResource(if (all) R.string.select_none else R.string.select_all)) }
            }
        }
        items(entries.size) { index ->
            val number = index + 1
            val entry = entries[index]
            val on = number in form.ticked.value
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(on, role = Role.Checkbox) {
                        form.ticked.value = if (on) form.ticked.value - number else form.ticked.value + number
                        form.problem.value = null
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Checkbox(checked = on, onCheckedChange = null)
                Text(entry.title ?: stringResource(R.string.video_n, number), modifier = Modifier.weight(1f))
                entry.duration?.let { Text(formatDuration(it), style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    item {
        Column(Modifier.selectableGroup().padding(top = 8.dp)) {
            for ((kind, label) in listOf(ChoiceKind.Video to R.string.videos, ChoiceKind.Audio to R.string.audio)) {
                val rows = state.choices.withIndex().filter { it.value.kind == kind }
                if (rows.isEmpty()) continue
                Text(
                    stringResource(label),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 8.dp).semantics { heading() },
                )
                for ((index, choice) in rows) {
                    val on = index == form.selected.intValue
                    Row(
                        Modifier
                            .fillMaxWidth()
                            // 48 dp touch targets (plan §7.3)
                            .heightIn(min = 48.dp)
                            .selectable(selected = on, onClick = { form.selected.intValue = index }, role = Role.RadioButton),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = on, onClick = null)
                        Text(choiceLabel(choice), modifier = Modifier.weight(1f))
                        // the top choice is the best a format offered by name, as on the desktop
                        if (index == 0 && choice.height != null) Text(stringResource(R.string.best), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
    if (entries == null) item { ClipFields(form, info.duration) }
    item {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            form.problem.value?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = onDownload, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.download)) }
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
    }
}

@Composable
private fun ClipFields(form: PickForm, duration: Double?) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.only_part), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = form.from.value,
                onValueChange = { form.from.value = it; form.problem.value = null },
                label = { Text(stringResource(R.string.clip_start)) },
                placeholder = { Text("0:00") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = form.to.value,
                onValueChange = { form.to.value = it; form.problem.value = null },
                label = { Text(stringResource(R.string.clip_end)) },
                placeholder = { Text(duration?.let(::formatDuration) ?: stringResource(R.string.clip_end_hint)) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        Text(stringResource(R.string.clip_note), style = MaterialTheme.typography.bodySmall)
    }
}
