package com.reelcut.app.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodecList
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.reelcut.app.model.OutCaption
import com.reelcut.app.model.Project
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Renders a composition to an MP4 on the phone's hardware encoder, then saves it to the gallery. */
@UnstableApi
object Exporter {

    fun hevcSupported(): Boolean = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
        info.isEncoder && info.supportedTypes.any { it.equals(MimeTypes.VIDEO_H265, ignoreCase = true) }
    }

    fun bitrate(width: Int, height: Int, fps: Int, quality: String, hevc: Boolean): Int {
        val perPixel = when (quality) { "std" -> 3.5; "max" -> 10.0; else -> 6.0 }
        var b = width.toDouble() * height * perPixel * (if (fps >= 50) 1.4 else 1.0)
        if (hevc) b *= 0.6
        return b.toInt().coerceIn(2_000_000, 80_000_000)
    }

    /** Rough output size for the export screen. */
    fun estimateBytes(project: Project, durationMs: Long): Long {
        val (w, h) = CompositionFactory.size(project, project.export.resolution)
        val video = bitrate(w, h, project.export.fps, project.export.quality, project.export.hevc && hevcSupported())
        return (video + 192_000L) * durationMs / 8000
    }

    suspend fun render(
        context: Context,
        composition: Composition,
        out: File,
        bitrate: Int,
        hevc: Boolean,
        onProgress: (Float) -> Unit,
    ): ExportResult = withContext(Dispatchers.Main) {
        out.delete()
        suspendCancellableCoroutine { cont ->
            val handler = Handler(Looper.getMainLooper())
            val holder = ProgressHolder()
            lateinit var poll: Runnable
            val transformer = Transformer.Builder(context)
                .setVideoMimeType(if (hevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(
                    DefaultEncoderFactory.Builder(context)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                        .setEnableFallback(true)
                        .build()
                )
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        handler.removeCallbacks(poll)
                        if (cont.isActive) cont.resume(exportResult)
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        handler.removeCallbacks(poll)
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                })
                .build()
            poll = Runnable {
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100f)
                handler.postDelayed(poll, 400)
            }
            transformer.start(composition, out.absolutePath)
            handler.post(poll)
            cont.invokeOnCancellation {
                handler.post { handler.removeCallbacks(poll); transformer.cancel() }
            }
        }
    }

    fun saveToGallery(context: Context, file: File, name: String): Uri? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$name.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/ReelCut")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        resolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o, 1 shl 20) } }
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri
    }

    /** Writes captions as an .srt into Downloads/ReelCut. */
    fun saveSrt(context: Context, captions: List<OutCaption>, name: String): Uri? {
        if (captions.isEmpty()) return null
        fun ts(ms: Long) = "%02d:%02d:%02d,%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
        val text = captions.mapIndexed { i, c -> "${i + 1}\n${ts(c.startMs)} --> ${ts(c.endMs)}\n${c.text}\n" }.joinToString("\n")
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "$name.srt")
            put(MediaStore.Downloads.MIME_TYPE, "application/x-subrip")
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/ReelCut")
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
        return uri
    }
}
