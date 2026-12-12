package com.reelcut.app.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.reelcut.app.model.Analysis
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Measures loudness (100 ms windows) and motion (once a second) for a video. */
object Measure {

    fun analyze(
        context: Context, uri: Uri, durationMs: Long, isCancelled: () -> Boolean, onProgress: (Float) -> Unit,
    ): Analysis {
        val loudness = loudness(context, uri, durationMs, isCancelled) { onProgress(it * 0.5f) }
        val motion = motion(context, uri, durationMs, isCancelled) { onProgress(0.5f + it * 0.5f) }
        return Analysis(loudness = loudness, motion = motion)
    }

    fun loudness(context: Context, uri: Uri, durationMs: Long, isCancelled: () -> Boolean, onProgress: (Float) -> Unit): List<Int> {
        val out = ArrayList<Int>((durationMs / 100 + 16).toInt())
        var windowSize = 0
        var acc = 0.0
        var n = 0
        var seen = 0L
        var chunks = 0
        val rate = AudioDecoder.decode(context, uri, isCancelled) { samples, count, sampleRate ->
            if (windowSize == 0) windowSize = sampleRate / 10
            for (i in 0 until count) {
                val s = samples[i]
                acc += s * s
                if (++n == windowSize) {
                    val rms = sqrt(acc / n)
                    out += if (rms < 1e-5) -100 else (20 * log10(rms)).roundToInt().coerceIn(-100, 0)
                    acc = 0.0; n = 0
                }
            }
            seen += count
            if (++chunks % 50 == 0 && durationMs > 0) onProgress(min(1f, seen * 1000f / sampleRate / durationMs))
        }
        return if (rate == 0) emptyList() else out
    }

    /** Mean absolute luma change between frames a second apart, 0–255. */
    fun motion(context: Context, uri: Uri, durationMs: Long, isCancelled: () -> Boolean, onProgress: (Float) -> Unit): List<Float> {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            val seconds = (durationMs / 1000).toInt() + 1
            val motion = FloatArray(seconds)
            var previous: IntArray? = null
            for (s in 0 until seconds) {
                if (isCancelled()) throw CancellationException()
                val frame = runCatching {
                    r.getScaledFrameAtTime(s * 1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 48, 48)
                }.getOrNull()
                val luma = frame?.let { lumaOf(it) }
                frame?.recycle()
                motion[s] = if (luma != null && previous != null && luma.size == previous.size) {
                    var sum = 0L
                    for (i in luma.indices) sum += abs(luma[i] - previous[i])
                    sum.toFloat() / luma.size
                } else if (s > 0) motion[s - 1] else 255f
                if (luma != null) previous = luma
                if (s % 5 == 0) onProgress(s.toFloat() / seconds)
            }
            if (seconds > 1) motion[0] = motion[1]
            return motion.toList()
        } finally {
            r.release()
        }
    }

    private fun lumaOf(bitmap: Bitmap): IntArray {
        val px = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(px, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return IntArray(px.size) { i ->
            val p = px[i]
            ((p shr 16 and 0xFF) * 77 + (p shr 8 and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
        }
    }

    /** Reads duration, display size (rotation applied) and whether there's sound. */
    fun probe(context: Context, uri: Uri): Probe {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            val duration = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: 0
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: 0
            val rotation = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
            if (rotation == 90 || rotation == 270) w = h.also { h = w }
            val audio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            require(duration > 0 && w > 0 && h > 0) { "Couldn't read that video. It may be a format this phone can't play." }
            return Probe(duration, w, h, audio)
        } finally {
            r.release()
        }
    }

    data class Probe(val durationMs: Long, val width: Int, val height: Int, val hasAudio: Boolean)
}
