package antoine.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import antoine.core.format.formatBytes

/** Every job, newest first, beside the flow on a wide window (docs/ANDROID-PLAN.md §3.7). */
@Composable
fun JobsPane(jobs: List<Job>, onCancel: (String) -> Unit, onRetry: (String) -> Unit, modifier: Modifier = Modifier) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    LazyColumn(modifier, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text(stringResource(R.string.jobs_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() }) }
        if (jobs.isEmpty()) item { Text(stringResource(R.string.no_jobs), style = MaterialTheme.typography.bodyMedium, color = quiet) }
        items(jobs.sortedByDescending { it.since }, key = { it.id }) { job ->
            Group(Modifier.animateItem()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(job.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    JobStatus(job.state, quiet)
                    when (job.state) {
                        is JobState.Queued, is JobState.Running -> Pill(stringResource(R.string.cancel), { onCancel(job.id) })
                        is JobState.Failed, is JobState.Cancelled -> Pill(stringResource(R.string.try_again), { onRetry(job.id) })
                        is JobState.Done -> Unit
                    }
                }
            }
        }
        // the last card scrolls clear of the gesture bar
        item { Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.safeDrawing)) }
    }
}

@Composable
private fun JobStatus(state: JobState, quiet: Color) {
    val small = MaterialTheme.typography.bodySmall
    when (state) {
        JobState.Queued -> Text(stringResource(R.string.queued_state), style = small, color = quiet)
        JobState.Cancelled -> Text(stringResource(R.string.cancelled), style = small, color = quiet)
        is JobState.Done -> Text(pluralStringResource(R.plurals.saved_files, state.files.size, state.files.size), style = small, color = quiet)
        // an error has words, not only a colour (§7.3)
        is JobState.Failed -> Text(failureText(state.failure), style = small, color = MaterialTheme.colorScheme.error)
        is JobState.Running -> {
            fraction(state)?.let { Bar(it) }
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
