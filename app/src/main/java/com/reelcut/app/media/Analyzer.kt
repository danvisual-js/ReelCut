package com.reelcut.app.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.reelcut.app.CutMode
import com.reelcut.app.Range
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Finds the parts of a clip worth keeping.
 *
 * Loudness is measured in 50 ms windows; the "quiet" threshold adapts to each
 * clip (between its background noise and its speech level), so it works in a
 * silent room and on a noisy street alike. In DEAD mode a quiet stretch is only
 * cut when the picture is also nearly still.
 */
object Analyzer {
    private const val WINDOW_MS = 50

    fun keepRanges(
        context: Context,
        uri: Uri,
        durationMs: Long,
        mode: CutMode,
        strength: Float,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit,
    ): List<Range> {
        val whole = listOf(Range(0, durationMs))
        if (mode == CutMode.OFF || durationMs < 1500) return whole

        val loudness = loudnessDb(context, uri, durationMs, isCancelled) {
            onProgress(if (mode == CutMode.DEAD) it * 0.5f else it)
        }
        if (loudness.isEmpty()) return whole // no audio track: nothing to judge silence by

        var quietRuns = quietRuns(loudness, strength, mode)
        if (mode == CutMode.DEAD && quietRuns.isNotEmpty()) {
            val motion = motionPerSecond(context, uri, durationMs, isCancelled) { onProgress(0.5f + it * 0.5f) }
            val stillThreshold = lerp(3f, 7f, strength)
            quietRuns = quietRuns.filter { run -> averageMotion(motion, run) < stillThreshold }
        }
        onProgress(1f)

        // Keep a little breathing room either side of each cut.
        val pad = lerp(220f, 110f, strength).toLong()
        val cuts = quietRuns.mapNotNull { r ->
            val s = if (r.startMs == 0L) 0L else r.startMs + pad
            val e = if (r.endMs >= durationMs) durationMs else r.endMs - pad
            if (e - s >= 150) Range(s, e) else null
        }
        val keeps = complement(cuts, durationMs).filter { it.lengthMs >= 300 }
        return keeps.ifEmpty { whole }
    }

    private fun loudnessDb(
        context: Context, uri: Uri, durationMs: Long, isCancelled: () -> Boolean, onProgress: (Float) -> Unit,
    ): FloatArray {
        val out = FloatList((durationMs / WINDOW_MS + 16).toInt())
        var windowSize = 0
        var acc = 0.0
        var n = 0
        var samplesSeen = 0L
        val rate = AudioDecoder.decode(context, uri, isCancelled) { samples, count, sampleRate ->
            if (windowSize == 0) windowSize = sampleRate * WINDOW_MS / 1000
            for (i in 0 until count) {
                val s = samples[i]
                acc += s * s
                if (++n == windowSize) {
                    val rms = sqrt(acc / n)
                    out.add(if (rms < 1e-5) -100f else (20 * log10(rms)).toFloat())
                    acc = 0.0; n = 0
                }
            }
            samplesSeen += count
            if (out.size % 40 == 0) onProgress(min(1f, samplesSeen * 1000f / sampleRate / durationMs))
        }
        return if (rate == 0) FloatArray(0) else out.toArray()
    }

    private fun quietRuns(db: FloatArray, strength: Float, mode: CutMode): List<Range> {
        val sorted = db.sortedArray()
        val floor = sorted[(sorted.size * 0.10).toInt()]
        val peak = sorted[min(sorted.size - 1, (sorted.size * 0.95).toInt())]
        // Constant sound (music, wind) has no real pauses to find.
        if (peak - floor < 10f) return emptyList()
        val threshold = floor + lerp(0.18f, 0.42f, strength) * (peak - floor)
        val minRunMs = if (mode == CutMode.DEAD) lerp(2000f, 1000f, strength) else lerp(900f, 350f, strength)

        val runs = ArrayList<Range>()
        var start = -1
        for (i in 0..db.size) {
            val quiet = i < db.size && db[i] < threshold
            if (quiet && start < 0) start = i
            if (!quiet && start >= 0) {
                val r = Range(start.toLong() * WINDOW_MS, i.toLong() * WINDOW_MS)
                if (r.lengthMs >= minRunMs) runs.add(r)
                start = -1
            }
        }
        return runs
    }

    /** Mean absolute luma change between frames one second apart, 0–255. */
    private fun motionPerSecond(
        context: Context, uri: Uri, durationMs: Long, isCancelled: () -> Boolean, onProgress: (Float) -> Unit,
    ): FloatArray {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val seconds = (durationMs / 1000).toInt() + 1
            val motion = FloatArray(seconds)
            var previous: IntArray? = null
            for (s in 0 until seconds) {
                if (isCancelled()) throw CancellationException()
                val frame = retriever.getScaledFrameAtTime(
                    s * 1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 48, 48,
                )
                val luma = frame?.let { lumaOf(it) }
                frame?.recycle()
                motion[s] = if (luma != null && previous != null && luma.size == previous.size) {
                    var sum = 0L
                    for (i in luma.indices) sum += abs(luma[i] - previous[i])
                    sum.toFloat() / luma.size
                } else if (s > 0) motion[s - 1] else 255f
                if (luma != null) previous = luma
                onProgress(s.toFloat() / seconds)
            }
            if (seconds > 1) motion[0] = motion[1]
            return motion
        } finally {
            retriever.release()
        }
    }

    private fun lumaOf(bitmap: Bitmap): IntArray {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return IntArray(pixels.size) { i ->
            val p = pixels[i]
            ((p shr 16 and 0xFF) * 77 + (p shr 8 and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
        }
    }

    private fun averageMotion(motion: FloatArray, r: Range): Float {
        val a = (r.startMs / 1000).toInt().coerceIn(0, motion.size - 1)
        val b = ((r.endMs + 999) / 1000).toInt().coerceIn(a + 1, motion.size)
        var sum = 0f
        for (i in a until b) sum += motion[i]
        return sum / (b - a)
    }

    private fun complement(cuts: List<Range>, durationMs: Long): List<Range> {
        val keeps = ArrayList<Range>()
        var cursor = 0L
        for (c in cuts.sortedBy { it.startMs }) {
            if (c.startMs > cursor) keeps.add(Range(cursor, c.startMs))
            cursor = max(cursor, c.endMs)
        }
        if (cursor < durationMs) keeps.add(Range(cursor, durationMs))
        return keeps
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t.coerceIn(0f, 1f)
}
