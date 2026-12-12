package com.reelcut.app.media

import android.content.Context
import android.net.Uri
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Finds the beat of a song: an onset-strength envelope, its tempo by
 * autocorrelation (70–180 BPM), then the grid phase that best fits the onsets.
 * Also returns a coarse waveform for drawing.
 */
object Beats {
    private const val HOP_MS = 20

    data class Result(val beatsMs: List<Long>, val bpm: Float, val durationMs: Long, val waveform: List<Float>)

    fun analyze(context: Context, uri: Uri, isCancelled: () -> Boolean): Result {
        val energy = ArrayList<Float>(20_000)
        var hop = 0
        var acc = 0.0
        var n = 0
        var rate = 0
        rate = AudioDecoder.decode(context, uri, isCancelled) { samples, count, sampleRate ->
            if (hop == 0) hop = sampleRate * HOP_MS / 1000
            for (i in 0 until count) {
                acc += samples[i] * samples[i]
                if (++n == hop) {
                    energy += (acc / n).toFloat()
                    acc = 0.0; n = 0
                }
            }
        }
        if (rate == 0 || energy.size < 200) return Result(emptyList(), 0f, energy.size.toLong() * HOP_MS, emptyList())

        // Onset strength: rise in log energy.
        val logE = FloatArray(energy.size) { ln(energy[it] + 1e-7f) }
        val onset = FloatArray(energy.size)
        for (i in 1 until logE.size) onset[i] = max(0f, logE[i] - logE[i - 1])
        val mean = onset.average().toFloat()
        for (i in onset.indices) onset[i] = max(0f, onset[i] - mean)

        // Tempo: autocorrelation over plausible beat periods, mildly preferring ~120 BPM.
        val minLag = (60_000 / 180 / HOP_MS)
        val maxLag = (60_000 / 70 / HOP_MS)
        var bestLag = minLag
        var best = -1.0
        val limit = minOf(onset.size, 3000) // first minute is plenty
        for (lag in minLag..maxLag) {
            var sum = 0.0
            for (i in lag until limit) sum += onset[i] * onset[i - lag]
            val bpm = 60_000.0 / (lag * HOP_MS)
            val weight = 1.0 / (1.0 + ((bpm - 120) / 60).let { it * it })
            if (sum * weight > best) { best = sum * weight; bestLag = lag }
        }

        // Phase: grid offset with the most onset energy on it.
        var bestPhase = 0
        var bestScore = -1.0
        for (phase in 0 until bestLag) {
            var s = 0.0
            var i = phase
            while (i < onset.size) { s += onset[i]; i += bestLag }
            if (s > bestScore) { bestScore = s; bestPhase = phase }
        }
        val beats = ArrayList<Long>()
        var i = bestPhase
        while (i < onset.size) { beats += i.toLong() * HOP_MS; i += bestLag }

        // ~4 points a second for the waveform strip.
        val step = 12
        val wave = ArrayList<Float>(energy.size / step + 1)
        val peak = energy.maxOrNull()?.coerceAtLeast(1e-6f) ?: 1f
        var k = 0
        while (k < energy.size) {
            var m = 0f
            for (j in k until minOf(k + step, energy.size)) m = max(m, energy[j])
            wave += kotlin.math.sqrt(m / peak)
            k += step
        }
        return Result(beats, (60_000.0 / (bestLag * HOP_MS)).toFloat(), (energy.size.toLong() * HOP_MS), wave)
    }

    @Suppress("unused")
    private fun ms(frames: Int) = (frames * HOP_MS.toDouble()).roundToLong()
}
