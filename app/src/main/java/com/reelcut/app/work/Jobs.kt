package com.reelcut.app.work

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Background work the app keeps doing when you leave it. */
sealed interface Job {
    val key: String
    val projectId: String
    val label: String
}

data class DownloadJob(override val projectId: String, val assetId: String, val name: String) : Job {
    override val key get() = "dl:$assetId"
    override val label get() = "Downloading $name"
}

data class AnalyzeJob(override val projectId: String, val assetId: String, val name: String) : Job {
    override val key get() = "an:$assetId"
    override val label get() = "Finding pauses in $name"
}

data class MotionJob(override val projectId: String, val assetId: String, val name: String) : Job {
    override val key get() = "mo:$assetId"
    override val label get() = "Finding still moments in $name"
}

/** Captions for whatever is currently in the edit (not whole source videos). */
data class CaptionsJob(override val projectId: String, val quality: com.reelcut.app.captions.CaptionQuality) : Job {
    override val key get() = "tx:$projectId"
    override val label get() = "Writing captions"
}

data class MusicJob(override val projectId: String) : Job {
    override val key get() = "mu:$projectId"
    override val label get() = "Finding the beat"
}

data class ExportJob(override val projectId: String, val name: String) : Job {
    override val key get() = "ex:$projectId"
    override val label get() = "Rendering $name"
}

enum class Status { QUEUED, RUNNING, DONE, FAILED }

data class JobState(
    val job: Job,
    val status: Status,
    val progress: Float? = null,
    val detail: String = "",
    val error: String? = null,
    val output: Uri? = null,
)

object Jobs {
    private val _states = MutableStateFlow<Map<String, JobState>>(emptyMap())
    val states: StateFlow<Map<String, JobState>> = _states.asStateFlow()

    internal val downloads = Channel<Job>(Channel.UNLIMITED)
    internal val analysis = Channel<Job>(Channel.UNLIMITED)
    internal val exports = Channel<Job>(Channel.UNLIMITED)

    fun enqueue(context: Context, job: Job) {
        val existing = _states.value[job.key]
        if (existing != null && (existing.status == Status.QUEUED || existing.status == Status.RUNNING)) return
        _states.update { it + (job.key to JobState(job, Status.QUEUED, detail = "Waiting")) }
        when (job) {
            is DownloadJob -> downloads.trySend(job)
            is ExportJob -> exports.trySend(job)
            else -> analysis.trySend(job)
        }
        // Starting a foreground service from the background isn't allowed, but a running one
        // picks new work up from the channels by itself.
        if (!serviceRunning) ContextCompat.startForegroundService(context, Intent(context, WorkService::class.java))
    }

    @Volatile
    internal var serviceRunning = false

    internal val running = HashMap<String, kotlinx.coroutines.Job>()

    private val cancelled = HashSet<String>()

    fun cancel(key: String) {
        synchronized(cancelled) { cancelled += key }
        synchronized(running) { running[key]?.cancel() }
        _states.update { m -> m[key]?.let { m + (key to it.copy(status = Status.FAILED, error = "Cancelled")) } ?: m }
    }

    internal fun isCancelled(key: String) = synchronized(cancelled) { key in cancelled }

    internal fun clearCancel(key: String) = synchronized(cancelled) { cancelled -= key }

    internal fun set(key: String, change: (JobState) -> JobState) {
        _states.update { m -> m[key]?.let { m + (key to change(it)) } ?: m }
    }

    fun dismiss(key: String) {
        _states.update { it - key }
    }

    val active: Boolean get() = _states.value.values.any { it.status == Status.QUEUED || it.status == Status.RUNNING }
}
