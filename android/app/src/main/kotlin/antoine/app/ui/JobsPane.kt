package antoine.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import antoine.app.Job
import antoine.app.JobState
import antoine.app.R
import antoine.app.Waiting
import antoine.app.finished
import antoine.core.SavedFile
import antoine.core.format.formatBytes
import antoine.core.ytdlp.ChoiceKind

/** What a job's card can ask for, by the job's id. */
class JobActions(
    val onCancel: (String) -> Unit = {},
    val onRetry: (String) -> Unit = {},
    val onAllowMobileData: (String) -> Unit = {},
)

private const val ENDED_SHOWN = 3

/** The start screen's jobs on a phone: all that run or wait, then the last few that ended. A cancelled one is no news. */
internal fun startScreenJobs(jobs: List<Job>): List<Job> {
    val (ended, active) = jobs.sortedByDescending { it.since }.partition { it.state.finished }
    return active + ended.filter { it.state !is JobState.Cancelled }.take(ENDED_SHOWN)
}

/** Every job, newest first, beside the flow on a wide window (docs/ANDROID-PLAN.md §3.7). */
@Composable
fun JobsPane(jobs: List<Job>, actions: JobActions, modifier: Modifier = Modifier) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    LazyColumn(modifier, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text(stringResource(R.string.jobs_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() }) }
        if (jobs.isEmpty()) item { Text(stringResource(R.string.no_jobs), style = MaterialTheme.typography.bodyMedium, color = quiet) }
        items(jobs.sortedByDescending { it.since }, key = { it.id }) { job ->
            JobCard(job, actions, Modifier.animateItem())
        }
        // the last card scrolls clear of the gesture bar
        item { Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.safeDrawing)) }
    }
}

/** The jobs in a plain column, for a screen that scrolls as a whole. */
@Composable
internal fun Downloads(jobs: List<Job>, actions: JobActions) {
    Column(Modifier.fillMaxWidth()) {
        GroupLabel(stringResource(R.string.jobs_title))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (job in jobs) key(job.id) { JobCard(job, actions) }
        }
    }
}

internal fun fileIcon(file: SavedFile, subtitles: Boolean) = when {
    subtitles -> Icons.Subtitles
    file.isAudio -> Icons.Music
    else -> Icons.Film
}

/** One job: its title, how it is going, and what can be done about it. */
@Composable
internal fun JobCard(job: Job, actions: JobActions, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val file = (job.state as? JobState.Done)?.files?.singleOrNull()
    Group(modifier) {
        if (file != null) {
            val icon = fileIcon(file, job.request.choice.kind == ChoiceKind.Subtitles)
            FileCell(icon, job.title, onOpen = { open(context, file) }, onShare = { share(context, file) }) {
                JobTitle(job)
                JobStatus(job.state, quiet)
            }
            return@Group
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            JobTitle(job)
            JobStatus(job.state, quiet)
            when (val state = job.state) {
                is JobState.Queued, is JobState.Running -> {
                    if ((state as? JobState.Running)?.waiting == Waiting.Wifi) {
                        Pill(stringResource(R.string.use_mobile_data), { actions.onAllowMobileData(job.id) }, kind = Kind.Accent, about = job.title)
                    }
                    Pill(stringResource(R.string.cancel), { actions.onCancel(job.id) }, about = job.title)
                }
                is JobState.Failed, is JobState.Cancelled -> Pill(stringResource(R.string.try_again), { actions.onRetry(job.id) }, about = job.title)
                // a playlist's files are in the folder; one card can't offer them all
                is JobState.Done -> Unit
            }
        }
    }
}

@Composable
private fun JobTitle(job: Job) = Text(job.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)

@Composable
private fun JobStatus(state: JobState, quiet: Color) {
    val small = MaterialTheme.typography.bodySmall
    when (state) {
        JobState.Queued -> Text(stringResource(R.string.queued_state), style = small, color = quiet)
        JobState.Cancelled -> Text(stringResource(R.string.cancelled), style = small, color = quiet)
        is JobState.Done -> {
            val saved = pluralStringResource(R.plurals.saved_files, state.files.size, state.files.size, folder(state.files))
            // not in red: most of it worked
            Text(if (state.warning == null) saved else "$saved ${stringResource(R.string.some_missing)}", style = small, color = quiet)
        }
        // an error has words, not only a colour (§7.3)
        is JobState.Failed -> Text(failureText(state.failure), style = small, color = MaterialTheme.colorScheme.error)
        is JobState.Running -> {
            // waiting for the phone's network isn't progress, so it has no bar
            if (state.waiting == null) Bar(fraction(state))
            Text(runningText(state), style = small, color = quiet)
        }
    }
}

/** How far a running download is; null while waiting, processing, or when the site gives no size. */
internal fun fraction(state: JobState.Running): Float? {
    val total = state.total ?: return null
    if (total <= 0 || state.waiting != null || state.step != null) return null
    return (state.downloaded.toFloat() / total).coerceIn(0f, 1f)
}

@Composable
internal fun runningText(state: JobState.Running): String {
    val total = state.total
    return when {
        state.waiting == Waiting.Network -> stringResource(R.string.waiting_network)
        state.waiting == Waiting.Wifi -> stringResource(R.string.waiting_wifi)
        state.step != null -> stringResource(R.string.processing, state.step)
        state.downloaded <= 0 -> stringResource(R.string.starting)
        total != null && total > 0 ->
            stringResource(R.string.downloaded_of, formatBytes(state.downloaded.toDouble()), formatBytes(total.toDouble()))
        else -> stringResource(R.string.downloaded, formatBytes(state.downloaded.toDouble()))
    }
}
