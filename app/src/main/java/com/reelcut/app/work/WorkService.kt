package com.reelcut.app.work

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.media3.common.util.UnstableApi
import com.reelcut.app.App
import com.reelcut.app.MainActivity
import com.reelcut.app.R
import com.reelcut.app.captions.Transcriber
import com.reelcut.app.cloud.DriveApi
import com.reelcut.app.cloud.GoogleAuth
import com.reelcut.app.cloud.NeedsConsent
import com.reelcut.app.media.Beats
import com.reelcut.app.media.CompositionFactory
import com.reelcut.app.media.Exporter
import com.reelcut.app.media.Importer
import com.reelcut.app.media.Measure
import com.reelcut.app.model.Origin
import com.reelcut.app.model.Timeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/**
 * Keeps downloads, analysis and rendering going while the app is in the
 * background, with a progress notification. Stops itself when idle.
 */
@UnstableApi
class WorkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val app get() = application as App
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground(notification("Working…", null))
        Jobs.serviceRunning = true
        if (!started) {
            started = true
            repeat(2) { lane(Jobs.downloads) }
            lane(Jobs.analysis)
            lane(Jobs.exports)
            scope.launch { watch() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Jobs.serviceRunning = false
        scope.cancel()
        super.onDestroy()
    }

    private fun goForeground(n: Notification) {
        val type = if (Build.VERSION.SDK_INT >= 35)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, n, type) else startForeground(NOTIFICATION_ID, n)
    }

    private fun lane(channel: Channel<Job>) = scope.launch {
        for (job in channel) {
            if (Jobs.isCancelled(job.key)) { Jobs.clearCancel(job.key); continue }
            Jobs.set(job.key) { it.copy(status = Status.RUNNING, detail = "") }
            // Each job runs as its own coroutine so Jobs.cancel can stop it, render included.
            val child = scope.launch {
                try {
                    run(job)
                    if (Jobs.states.value[job.key]?.status == Status.RUNNING) Jobs.set(job.key) { it.copy(status = Status.DONE, progress = 1f) }
                } catch (e: CancellationException) {
                    Jobs.set(job.key) { it.copy(status = Status.FAILED, error = "Cancelled") }
                } catch (e: Throwable) {
                    Jobs.set(job.key) { it.copy(status = Status.FAILED, error = friendly(e)) }
                    if (job is ExportJob) doneNotification(job, null, friendly(e))
                }
            }
            synchronized(Jobs.running) { Jobs.running[job.key] = child }
            child.join()
            synchronized(Jobs.running) { Jobs.running.remove(job.key) }
            Jobs.clearCancel(job.key)
        }
    }

    /** Updates the notification and stops once nothing is left. */
    private suspend fun watch() {
        var idleSince = 0L
        while (scope.isActive) {
            val running = Jobs.states.value.values.filter { it.status == Status.RUNNING || it.status == Status.QUEUED }
            if (running.isEmpty()) {
                if (idleSince == 0L) idleSince = System.currentTimeMillis()
                if (System.currentTimeMillis() - idleSince > 3000) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
            } else {
                idleSince = 0L
                val main = running.firstOrNull { it.job is ExportJob } ?: running.first()
                val more = if (running.size > 1) " · ${running.size - 1} more" else ""
                getSystemService(NotificationManager::class.java)
                    .notify(NOTIFICATION_ID, notification(main.job.label + more, main.progress))
            }
            delay(1000)
        }
    }

    private suspend fun run(job: Job) {
        val progress: (Float) -> Unit = { p -> Jobs.set(job.key) { it.copy(progress = p) } }
        val cancelled = { Jobs.isCancelled(job.key) }
        when (job) {
            is DownloadJob -> download(job, cancelled, progress)
            is AnalyzeJob -> analyze(job, cancelled, progress)
            is MotionJob -> motion(job, cancelled, progress)
            is CaptionsJob -> captions(job, cancelled, progress)
            is MusicJob -> music(job, cancelled)
            is ExportJob -> export(job, progress)
        }
    }

    private suspend fun download(job: DownloadJob, cancelled: () -> Boolean, progress: (Float) -> Unit) {
        val project = app.repo.get(job.projectId) ?: return
        val asset = project.asset(job.assetId) ?: return
        val file: File = withContext(Dispatchers.IO) {
            when (asset.origin) {
                Origin.DRIVE -> {
                    val target = File(app.store.mediaDir, "drive_${asset.remote}_${asset.name.replace(Regex("[^\\w.-]"), "_")}")
                    DriveApi.download(asset.remote, target, asset.sizeBytes, { force ->
                        try {
                            GoogleAuth.token(this@WorkService, asset.driveAccount, force)
                        } catch (e: NeedsConsent) {
                            throw IllegalStateException("Google needs you to sign in again. Open Add media → Google Drive.")
                        }
                    }, cancelled, progress)
                    target
                }
                Origin.LINK -> Importer.download(this@WorkService, asset.remote, cancelled, progress)
                Origin.CLOUD_APP -> Importer.copyToPhone(this@WorkService, Uri.parse(asset.remote), cancelled, progress)
                Origin.PHONE -> return@withContext null
            }
        } ?: return
        val probe = withContext(Dispatchers.IO) { Measure.probe(this@WorkService, Uri.fromFile(file)) }
        app.repo.update(job.projectId, touch = false) { p ->
            p.copy(assets = p.assets.map {
                if (it.id == asset.id) it.copy(
                    uri = Uri.fromFile(file).toString(), durationMs = probe.durationMs,
                    width = probe.width, height = probe.height, hasAudio = probe.hasAudio, sizeBytes = file.length(),
                ) else it
            })
        }
        Jobs.enqueue(this, AnalyzeJob(job.projectId, asset.id, asset.name))
    }

    /** Only what editing needs right away: loudness, for finding pauses. Seconds, not minutes. */
    private suspend fun analyze(job: AnalyzeJob, cancelled: () -> Boolean, progress: (Float) -> Unit) {
        val project = app.repo.get(job.projectId) ?: return
        val asset = project.asset(job.assetId)?.takeIf { it.ready } ?: return
        val existing = app.repo.analysis(asset.id)
        if (existing == null || (existing.loudness.isEmpty() && asset.hasAudio)) {
            val loud = withContext(Dispatchers.Default) {
                Measure.loudness(this@WorkService, Uri.parse(asset.uri), asset.durationMs, cancelled, progress)
            }
            app.repo.updateAnalysis(asset.id) { it.copy(loudness = loud) }
        }
        if (project.cutMode == com.reelcut.app.model.CutMode.DEAD && app.repo.analysis(asset.id)?.motion.isNullOrEmpty()) {
            Jobs.enqueue(this, MotionJob(job.projectId, asset.id, asset.name))
        }
    }

    private suspend fun motion(job: MotionJob, cancelled: () -> Boolean, progress: (Float) -> Unit) {
        val asset = app.repo.get(job.projectId)?.asset(job.assetId)?.takeIf { it.ready } ?: return
        if (!app.repo.analysis(asset.id)?.motion.isNullOrEmpty()) return
        val m = withContext(Dispatchers.Default) { Measure.motion(this@WorkService, Uri.parse(asset.uri), asset.durationMs, cancelled, progress) }
        app.repo.updateAnalysis(asset.id) { it.copy(motion = m) }
    }

    /**
     * Transcribes only the parts of the source videos that are in the edit and
     * haven't been transcribed yet, as one stream so Whisper keeps context.
     */
    private suspend fun captions(job: CaptionsJob, cancelled: () -> Boolean, progress: (Float) -> Unit) {
        val project = app.repo.get(job.projectId) ?: return
        val q = job.quality
        if (!Transcriber.isModelReady(this, q)) {
            Jobs.set(job.key) { it.copy(detail = "Downloading the ${q.label.lowercase()} speech model (one time, ${q.sizeLabel})") }
            withContext(Dispatchers.IO) { Transcriber.ensureModel(this@WorkService, q, cancelled) { p -> progress(p * 0.15f) } }
        }
        app.repo.warm(project.assets.map { it.id })
        val lang = project.captionLanguage
        val plan = Timeline.plan(project, app.repo.analyses.value)

        data class Part(val assetId: String, val uri: String, val start: Long, val end: Long, var offsetMs: Long = 0)
        val wanted = plan.pieces.groupBy { it.assetId }.flatMap { (assetId, pieces) ->
            val a = app.repo.analysis(assetId)
            val covered = if (a?.transcribeLanguage == lang) a.transcribed else emptyList()
            val asset = project.asset(assetId) ?: return@flatMap emptyList()
            val ranges = Timeline.merge(pieces.map { com.reelcut.app.model.Span((it.srcStartMs - 300).coerceAtLeast(0), (it.srcEndMs + 300).coerceAtMost(asset.durationMs)) }, 800)
            Timeline.subtract(ranges, covered).filter { it.lengthMs >= 400 }.map { Part(assetId, asset.uri, it.startMs, it.endMs) }
        }
        if (wanted.isEmpty()) return

        Jobs.set(job.key) { it.copy(detail = "Reading the audio") }
        val audio = com.reelcut.app.media.FloatList(1 shl 20)
        val gap = FloatArray(6400) // 0.4 s of silence between parts
        val total = wanted.sumOf { it.end - it.start }.coerceAtLeast(1)
        var done = 0L
        withContext(Dispatchers.Default) {
            for (part in wanted) {
                part.offsetMs = audio.size / 16L
                Transcriber.loadAudio(this@WorkService, Uri.parse(part.uri), part.start, part.end, audio, cancelled)
                for (v in gap) audio.add(v)
                done += part.end - part.start
                progress(0.15f + 0.15f * done / total)
            }
        }
        Jobs.set(job.key) { it.copy(detail = "Listening (${formatMinutes(total)} of speech)") }
        val poll = scope.launch {
            while (isActive) { progress(0.3f + com.reelcut.app.captions.WhisperNative.progress() / 100f * 0.7f); delay(600) }
        }
        val words = try {
            withContext(Dispatchers.Default) { Transcriber.transcribe(this@WorkService, q, audio.toArray(), lang) }
        } finally {
            poll.cancel()
        }

        // Map each line back to its source video and time.
        val byAsset = HashMap<String, MutableList<com.reelcut.app.model.Words>>()
        for (w in words) {
            val part = wanted.lastOrNull { w.startMs >= it.offsetMs } ?: continue
            val len = part.end - part.start
            val rel = w.startMs - part.offsetMs
            if (rel >= len) continue // inside a silence gap
            val s = part.start + rel
            val e = (part.start + (w.endMs - part.offsetMs)).coerceAtMost(part.end)
            byAsset.getOrPut(part.assetId) { ArrayList() } += com.reelcut.app.model.Words(s, maxOf(e, s + 300), w.text)
        }
        for ((assetId, parts) in wanted.groupBy { it.assetId }) {
            val newRanges = parts.map { com.reelcut.app.model.Span(it.start, it.end) }
            val fresh = byAsset[assetId].orEmpty()
            app.repo.updateAnalysis(assetId) { a ->
                val same = a.transcribeLanguage == lang
                val kept = if (same) a.words.orEmpty().filter { w -> newRanges.none { r -> w.startMs < r.endMs && w.endMs > r.startMs } } else emptyList()
                a.copy(
                    words = (kept + fresh).sortedBy { it.startMs },
                    transcribed = Timeline.merge((if (same) a.transcribed else emptyList()) + newRanges, 0),
                    transcribeLanguage = lang,
                )
            }
        }
    }

    private fun formatMinutes(ms: Long) = if (ms < 60_000) "${ms / 1000} s" else "${ms / 60_000} min"

    private suspend fun music(job: MusicJob, cancelled: () -> Boolean) {
        val m = app.repo.get(job.projectId)?.music ?: return
        val r = withContext(Dispatchers.Default) { Beats.analyze(this@WorkService, Uri.parse(m.uri), cancelled) }
        app.repo.update(job.projectId, touch = false) { p ->
            val cur = p.music
            if (cur == null || cur.uri != m.uri) p
            else p.copy(music = cur.copy(beatsMs = r.beatsMs, bpm = r.bpm, waveform = r.waveform,
                durationMs = if (cur.durationMs > 0) cur.durationMs else r.durationMs))
        }
    }

    private suspend fun export(job: ExportJob, progress: (Float) -> Unit) {
        val project = app.repo.get(job.projectId) ?: return
        app.repo.warm(project.assets.map { it.id })
        val plan = Timeline.plan(project, app.repo.analyses.value)
        val settings = project.export
        val hevc = settings.hevc && Exporter.hevcSupported()
        val out = CompositionFactory.build(project, plan, settings.resolution, settings.fps, burnCaptions = settings.captions == "burn")
        val file = File(cacheDir, "export_${project.id}.mp4")
        Exporter.render(this, out.composition, file, Exporter.bitrate(out.width, out.height, settings.fps, settings.quality, hevc), hevc, progress)
        Jobs.set(job.key) { it.copy(detail = "Saving to your gallery") }
        val name = "ReelCut_" + project.name.replace(Regex("[^\\w -]"), "").trim().replace(' ', '_').ifBlank { "video" } +
            "_" + System.currentTimeMillis() / 1000
        val uri = withContext(Dispatchers.IO) {
            if (settings.captions == "srt") Exporter.saveSrt(this@WorkService, plan.captions, name)
            Exporter.saveToGallery(this@WorkService, file, name).also { file.delete() }
        }
        Jobs.set(job.key) { it.copy(status = Status.DONE, progress = 1f, output = uri) }
        doneNotification(job, uri, null)
    }

    private fun notification(text: String, progress: Float?): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, App.CHANNEL_WORK)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("ReelCut")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(open)
            .setProgress(100, ((progress ?: 0f) * 100).toInt(), progress == null)
            .build()
    }

    private fun doneNotification(job: ExportJob, uri: Uri?, error: String?) {
        val intent = if (uri != null) Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        else Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(this, job.projectId.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(this, App.CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (error == null) "Your video is ready" else "Rendering stopped")
            .setContentText(error ?: "${job.name} is saved in Movies/ReelCut. Tap to watch.")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(job.projectId.hashCode(), n) }
    }

    private fun friendly(e: Throwable): String {
        val msg = e.message ?: e.javaClass.simpleName
        return when {
            msg.contains("ENOSPC", true) || msg.contains("No space", true) -> "Your phone ran out of storage. Free up some space and try again."
            e is java.net.UnknownHostException || e is java.net.SocketTimeoutException -> "Couldn't reach the internet. Check your connection and try again."
            else -> msg
        }
    }

    companion object {
        private const val NOTIFICATION_ID = 42
    }
}
