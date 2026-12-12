package com.reelcut.app

import android.app.Application
import android.content.ContentValues
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.reelcut.app.captions.Transcriber
import com.reelcut.app.captions.WhisperNative
import com.reelcut.app.media.Analyzer
import com.reelcut.app.media.Importer
import com.reelcut.app.media.Renderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

@UnstableApi
class EditorViewModel(app: Application) : AndroidViewModel(app) {
    private val context get() = getApplication<Application>()

    val clips = mutableStateListOf<Clip>()
    val thumbnails = mutableStateMapOf<Uri, Bitmap>()
    var settings by mutableStateOf(Settings())
    var stage by mutableStateOf<Stage>(Stage.Editing)
        private set

    private var job: Job? = null
    private var cutFile: File? = null
    private var outSize = 1080 to 1920
    private var originalMs = 0L
    private var cutMs = 0L

    // ---- Clip list -------------------------------------------------------

    /** Adds clips from the gallery or any file/cloud app; cloud files are copied to the phone first. */
    fun addClips(uris: List<Uri>) {
        job = viewModelScope.launch {
            try {
                uris.forEachIndexed { i, uri ->
                    val local = if (Importer.isLocal(uri)) uri else {
                        val (name, _) = Importer.nameAndSize(context, uri)
                        val step = if (uris.size > 1) "Copying from the cloud (${i + 1}/${uris.size})" else "Copying from the cloud"
                        stage = Stage.Working(step, 0f, name)
                        val file = work { cancelled ->
                            Importer.copyToPhone(context, uri, cancelled) { p -> post { stage = Stage.Working(step, p, name) } }
                        }
                        Uri.fromFile(file)
                    }
                    addProbed(local, nameOverride = if (local != uri) Importer.nameAndSize(context, uri).first else null)
                }
                if (stage is Stage.Working) stage = Stage.Editing
            } catch (e: CancellationException) {
                stage = Stage.Editing
            } catch (e: Throwable) {
                stage = Stage.Failed(friendly(e))
            }
        }
    }

    /** Downloads a video from a link (a public Google Drive link or any direct file URL). */
    fun addFromLink(link: String) {
        job = viewModelScope.launch {
            try {
                stage = Stage.Working("Downloading video", null, link.take(60))
                val file = work { cancelled ->
                    Importer.download(context, link, cancelled) { p ->
                        post { stage = Stage.Working("Downloading video", p, link.take(60)) }
                    }
                }
                addProbed(Uri.fromFile(file), null)
                stage = Stage.Editing
            } catch (e: CancellationException) {
                stage = Stage.Editing
            } catch (e: Throwable) {
                stage = Stage.Failed(friendly(e))
            }
        }
    }

    private suspend fun addProbed(uri: Uri, nameOverride: String?) {
        val clip = withContext(Dispatchers.IO) { runCatching { probe(uri) }.getOrNull() }
            ?: throw IllegalStateException("Couldn't read one of the videos. It may be a format this phone can't decode.")
        clips += if (nameOverride != null) clip.copy(name = nameOverride) else clip
        viewModelScope.launch(Dispatchers.IO) {
            thumbnail(uri)?.let { withContext(Dispatchers.Main) { thumbnails[uri] = it } }
        }
    }

    fun move(index: Int, by: Int) {
        val to = index + by
        if (to in clips.indices) clips.add(to, clips.removeAt(index))
    }

    fun remove(index: Int) {
        clips.removeAt(index)
        cleanImports()
    }

    private fun cleanImports() {
        val keep = clips.mapNotNull { if (it.uri.scheme == "file") it.uri.path else null }.toSet()
        Importer.cleanUp(context, keep)
    }

    fun setMusic(uri: Uri?) {
        settings = settings.copy(musicUri = uri, musicName = uri?.let { displayName(it) } ?: "")
    }

    // ---- Pipeline --------------------------------------------------------

    fun start() {
        if (clips.isEmpty()) return
        val snapshot = clips.toList()
        val s = settings
        job = viewModelScope.launch {
            try {
                val cache = context.cacheDir
                cache.listFiles()?.filter { it.name.endsWith(".mp4") }?.forEach { it.delete() }

                // 1. Decide what to keep in every clip.
                val keeps = snapshot.mapIndexed { i, clip ->
                    val label = if (snapshot.size > 1) "Finding the good parts (${i + 1}/${snapshot.size})"
                    else "Finding the good parts"
                    stage = Stage.Working(label, 0f, "Listening for pauses${if (s.cutMode == CutMode.DEAD) " and stillness" else ""}")
                    work { cancelled ->
                        Analyzer.keepRanges(context, clip.uri, clip.durationMs, s.cutMode, s.cutStrength, cancelled) { p ->
                            post { stage = Stage.Working(label, p, (stage as? Stage.Working)?.detail ?: "") }
                        }
                    }
                }
                originalMs = snapshot.sumOf { it.durationMs }
                cutMs = keeps.sumOf { list -> list.sumOf { it.lengthMs } }

                // 2. Cut, merge and reframe.
                val pieces = keeps.sumOf { it.size }
                val detail = "Keeping ${formatTime(cutMs)} of ${formatTime(originalMs)} in $pieces pieces"
                stage = Stage.Working("Cutting & merging", 0f, detail)
                outSize = Renderer.outputSize(s.format, snapshot.first())
                val cut = File(cache, "cut.mp4")
                Renderer.cutAndMerge(context, snapshot, keeps, s.format, cut) { p ->
                    stage = Stage.Working("Cutting & merging", p, detail)
                }
                cutFile = cut

                // 3. Captions, which the user reviews before the final render.
                if (s.captions) {
                    if (!Transcriber.isModelReady(context)) {
                        stage = Stage.Working("Downloading caption model", 0f, "One-time download, about 57 MB")
                        work { cancelled ->
                            Transcriber.ensureModel(context, cancelled) { p ->
                                post { stage = Stage.Working("Downloading caption model", p, "One-time download, about 57 MB") }
                            }
                        }
                    }
                    stage = Stage.Working("Writing captions", null, "Listening to the audio on your phone")
                    val audio = work { cancelled -> Transcriber.loadAudio(context, Uri.fromFile(cut), cancelled) }
                    val poller = launch {
                        while (isActive) {
                            delay(500)
                            stage = Stage.Working("Writing captions", WhisperNative.progress() / 100f, "Transcribing on your phone")
                        }
                    }
                    val captions = try {
                        work { _ -> Transcriber.transcribe(context, audio, s.captionLanguage) }
                    } finally {
                        poller.cancel()
                    }
                    stage = Stage.ReviewCaptions(captions)
                } else {
                    finish(emptyList())
                }
            } catch (e: CancellationException) {
                stage = Stage.Editing
            } catch (e: Throwable) {
                stage = Stage.Failed(friendly(e))
            }
        }
    }

    /** Runs pass 2 (if anything needs adding) and saves the result to the gallery. */
    fun finish(captions: List<Caption>) {
        val cut = cutFile ?: return
        val s = settings
        job = viewModelScope.launch {
            try {
                val needsPass2 = captions.isNotEmpty() || s.titleText.isNotBlank() || s.musicUri != null
                val final = if (needsPass2) {
                    val out = File(context.cacheDir, "final.mp4")
                    stage = Stage.Working("Adding captions, title & music", 0f)
                    Renderer.finish(
                        context, cut, outSize.first, outSize.second,
                        captions.filter { it.text.isNotBlank() }, s.captionStyle,
                        s.titleText, s.titleSeconds,
                        s.musicUri, s.musicVolume, s.originalVolume,
                        out,
                    ) { p -> stage = Stage.Working("Adding captions, title & music", p) }
                    out
                } else cut

                stage = Stage.Working("Saving to your gallery", null)
                val saved = withContext(Dispatchers.IO) { saveToGallery(final) }
                val removed = originalMs - cutMs
                val summary = if (removed > 500)
                    "${formatTime(originalMs)} → ${formatTime(cutMs)}  (cut ${formatTime(removed)})"
                else "${formatTime(cutMs)} video"
                stage = Stage.Done(final.absolutePath, summary, saved)
            } catch (e: CancellationException) {
                stage = Stage.Editing
            } catch (e: Throwable) {
                stage = Stage.Failed(friendly(e))
            }
        }
    }

    fun cancel() {
        WhisperNative.cancel()
        job?.cancel()
        stage = Stage.Editing
    }

    fun backToEditing() {
        stage = Stage.Editing
    }

    fun startOver() {
        clips.clear()
        thumbnails.clear()
        cleanImports()
        settings = Settings(
            cutMode = settings.cutMode, cutStrength = settings.cutStrength, format = settings.format,
            captions = settings.captions, captionStyle = settings.captionStyle, captionLanguage = settings.captionLanguage,
        )
        stage = Stage.Editing
    }

    // ---- Helpers ---------------------------------------------------------

    /** Runs blocking work off the main thread, with a cancellation check it can poll. */
    private suspend fun <T> work(block: (cancelled: () -> Boolean) -> T): T = withContext(Dispatchers.Default) {
        val ctx = coroutineContext
        block { !ctx.isActive }
    }

    private fun post(action: () -> Unit) {
        viewModelScope.launch(Dispatchers.Main) { action() }
    }

    private fun probe(uri: Uri): Clip {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            val duration = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: 0
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: 0
            val rotation = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
            if (rotation == 90 || rotation == 270) w = h.also { h = w }
            require(duration > 0 && w > 0 && h > 0)
            return Clip(uri, displayName(uri), duration, w, h, size(uri))
        } finally {
            r.release()
        }
    }

    private fun thumbnail(uri: Uri): Bitmap? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            r.getScaledFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 160)
        } finally {
            r.release()
        }
    }.getOrNull()

    private fun displayName(uri: Uri): String = if (uri.scheme == "file") uri.lastPathSegment ?: "video" else runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment ?: "video"

    private fun size(uri: Uri): Long = if (uri.scheme == "file") java.io.File(uri.path!!).length() else runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }
    }.getOrNull() ?: 0L

    private fun saveToGallery(file: File): Uri? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "ReelCut_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/ReelCut")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 20) } }
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri
    }

    private fun friendly(e: Throwable): String {
        val msg = e.message ?: e.javaClass.simpleName
        return when {
            msg.contains("ENOSPC", true) || msg.contains("No space", true) ->
                "Your phone ran out of storage while rendering. Free up some space and try again."
            e is java.net.UnknownHostException || e is java.net.SocketTimeoutException ->
                "Couldn't reach the internet. Check your connection and try again."
            e is java.io.IOException || e is IllegalStateException -> msg
            else -> "Something went wrong: $msg"
        }
    }
}

fun formatTime(ms: Long): String {
    val total = ms / 1000
    return if (total >= 3600) "%d:%02d:%02d".format(total / 3600, total / 60 % 60, total % 60)
    else "%d:%02d".format(total / 60, total % 60)
}

fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toFloat())
    bytes >= 1L shl 20 -> "%d MB".format(bytes / (1L shl 20))
    else -> ""
}
