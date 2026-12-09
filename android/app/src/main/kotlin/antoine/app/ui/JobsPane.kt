package antoine.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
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
    LazyColumn(modifier, contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text(stringResource(R.string.jobs_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() }) }
        if (jobs.isEmpty()) item { Text(stringResource(R.string.no_jobs), style = MaterialTheme.typography.bodyMedium) }
        items(jobs.sortedByDescending { it.since }, key = { it.id }) { job ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(job.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                JobStatus(job.state)
                when (job.state) {
                    is JobState.Queued, is JobState.Running ->
                        OutlinedButton(onClick = { onCancel(job.id) }) { Text(stringResource(R.string.cancel)) }
                    is JobState.Failed, is JobState.Cancelled ->
                        OutlinedButton(onClick = { onRetry(job.id) }) { Text(stringResource(R.string.try_again)) }
                    is JobState.Done -> Unit
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun JobStatus(state: JobState) {
    val small = MaterialTheme.typography.bodySmall
    when (state) {
        JobState.Queued -> Text(stringResource(R.string.queued_state), style = small)
        JobState.Cancelled -> Text(stringResource(R.string.cancelled), style = small)
        is JobState.Done -> Text(pluralStringResource(R.plurals.saved_files, state.files.size, state.files.size), style = small)
        // an error has words, not only a colour (§7.3)
        is JobState.Failed -> Text(failureText(state.failure), style = small, color = MaterialTheme.colorScheme.error)
        is JobState.Running -> {
            val total = state.total
            when {
                state.waiting == Waiting.Network -> Text(stringResource(R.string.waiting_network), style = small)
                state.waiting == Waiting.Wifi -> Text(stringResource(R.string.waiting_wifi), style = small)
                state.step != null -> Text(stringResource(R.string.processing, state.step), style = small)
                total != null && total > 0 -> {
                    LinearProgressIndicator(progress = { (state.downloaded.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    Text(
                        stringResource(R.string.downloaded_of, formatBytes(state.downloaded.toDouble()), formatBytes(total.toDouble())),
                        style = small,
                    )
                }
                else -> Text(stringResource(R.string.downloaded, formatBytes(state.downloaded.toDouble())), style = small)
            }
        }
    }
}
