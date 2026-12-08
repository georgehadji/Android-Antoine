package antoine.app

import antoine.core.Failure
import antoine.core.SavedFile
import antoine.core.flow.DownloadRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.time.Duration.Companion.days

@Serializable
data class Job(
    val id: String,
    val request: DownloadRequest,
    /** The video's title, or the link when the job was submitted without a probe. */
    val title: String,
    val state: JobState,
    /** When the state last changed, in ms since the epoch. Progress does not count. */
    val since: Long,
)

@Serializable
sealed interface JobState {
    @Serializable
    @SerialName("queued")
    data object Queued : JobState

    /** [step] is set once yt-dlp is past the download, by its postprocessor's name. */
    @Serializable
    @SerialName("running")
    data class Running(
        val downloaded: Long = 0,
        val total: Long? = null,
        val bytesPerSecond: Double? = null,
        val item: Int? = null,
        val items: Int? = null,
        val step: String? = null,
    ) : JobState

    @Serializable
    @SerialName("done")
    data class Done(val files: List<SavedFile>) : JobState

    @Serializable
    @SerialName("failed")
    data class Failed(val failure: Failure) : JobState

    @Serializable
    @SerialName("cancelled")
    data object Cancelled : JobState
}

val JobState.finished get() = this is JobState.Done || this is JobState.Failed || this is JobState.Cancelled

/**
 * The one source of truth for jobs (docs/ANDROID-PLAN.md §3.6). Every state change is saved to [file] at once
 * (a temp file, then a rename); progress ticks are not. A job that was running when the process died comes back
 * as Failed(Interrupted): Retry runs it again in the same work folder, so yt-dlp resumes from its `.part` file.
 */
class JobRepository(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    private val lock = Any()
    private val state = MutableStateFlow(load())
    val jobs: StateFlow<List<Job>> = state.asStateFlow()

    /** Throws IllegalStateException when [MAX_JOBS] jobs are still to run. */
    fun submit(request: DownloadRequest, title: String): Job = synchronized(lock) {
        val list = state.value
        check(list.count { !it.state.finished } < MAX_JOBS) { "the queue is full" }
        val job = Job(UUID.randomUUID().toString(), request, title, JobState.Queued, now())
        // over the bound, the oldest finished jobs go first
        val finished = list.filter { it.state.finished }.sortedBy { it.since }
        val drop = finished.take((list.size + 1 - MAX_JOBS).coerceAtLeast(0)).map { it.id }.toSet()
        write(list.filter { it.id !in drop } + job)
        job
    }

    fun retry(id: String) = set(id, JobState.Queued) { it is JobState.Failed || it is JobState.Cancelled }

    fun cancel(id: String) = set(id, JobState.Cancelled) { it is JobState.Queued || it is JobState.Running }

    /** The oldest queued job. */
    fun next(): Job? = state.value.firstOrNull { it.state is JobState.Queued }

    fun get(id: String): Job? = state.value.find { it.id == id }

    // the runner's writes
    internal fun start(id: String) = set(id, JobState.Running()) { it is JobState.Queued }

    internal fun finish(id: String, end: JobState) = set(id, end) { it is JobState.Running }

    /** Not saved: a tick every few hundred ms would wear the flash for nothing. */
    internal fun progress(id: String, change: (JobState.Running) -> JobState.Running) = synchronized(lock) {
        state.value = state.value.map { job ->
            val running = job.state as? JobState.Running
            if (job.id == id && running != null) job.copy(state = change(running)) else job
        }
    }

    private fun set(id: String, to: JobState, allowed: (JobState) -> Boolean): Boolean = synchronized(lock) {
        val job = get(id)
        if (job == null || !allowed(job.state)) return false
        write(state.value.map { if (it.id == id) it.copy(state = to, since = now()) else it })
        true
    }

    private fun write(list: List<Job>) {
        state.value = list
        val tmp = File(file.path + ".tmp")
        file.parentFile?.mkdirs()
        tmp.writeText(json.encodeToString(serializer, list))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun load(): List<Job> {
        if (!file.exists()) return emptyList()
        // shortcut: an unreadable file starts an empty list, so the app still opens; keep a copy if it ever matters
        val saved = runCatching { json.decodeFromString(serializer, file.readText()) }.getOrElse { return emptyList() }
        val oldest = now() - KEEP_FINISHED.inWholeMilliseconds
        return saved
            .filter { !it.state.finished || it.since >= oldest }
            .map { if (it.state is JobState.Running) it.copy(state = JobState.Failed(Failure.Interrupted)) else it }
    }

    companion object {
        const val MAX_JOBS = 50
        val KEEP_FINISHED = 7.days
        private val json = Json { ignoreUnknownKeys = true }
        private val serializer = ListSerializer(Job.serializer())
    }
}
