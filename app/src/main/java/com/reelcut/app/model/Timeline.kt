package com.reelcut.app.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** A continuous run of source video that plays in the output. */
data class Piece(
    val clipIndex: Int,
    val clipId: String,
    val assetId: String,
    val srcStartMs: Long,
    val srcEndMs: Long,
    val speed: Float,
    val outStartMs: Long,
    val volume: Float,
    val zoom: Float,
    val fit: Boolean = false,
    val panX: Float = 0f,
    val panY: Float = 0f,
    /** True for the first piece of a clip (where its transition plays). */
    val clipStart: Boolean = false,
) {
    val outLengthMs get() = ((srcEndMs - srcStartMs) / speed).roundToLong()
    val outEndMs get() = outStartMs + outLengthMs
}

/** A caption placed on the output timeline. */
data class OutCaption(val startMs: Long, val endMs: Long, val text: String, val key: String)

/** A cut between two clips and how it transitions. */
data class Cut(val outMs: Long, val transition: Transition, val durationMs: Int)

/** The clip as drawn on the timeline. */
data class ClipBlock(val clipIndex: Int, val outStartMs: Long, val outEndMs: Long, val cutMarksMs: List<Long>)

data class Plan(
    val pieces: List<Piece>,
    val blocks: List<ClipBlock>,
    val captions: List<OutCaption>,
    /** Where someone is talking, in output time; used to lower the music. */
    val speech: List<Span>,
    val durationMs: Long,
    /** Source-video length of all clips before any cutting. */
    val rawMs: Long,
    val cuts: List<Cut> = emptyList(),
)

/**
 * Turns a project plus per-asset measurements into exactly what plays.
 * Pure and fast, so the editor recomputes it on every change.
 */
object Timeline {

    fun plan(project: Project, analyses: Map<String, Analysis>): Plan {
        val beats = if (project.ai.beatSync) project.music?.beatsMs?.map { it - project.songStartMs }?.filter { it > 0 } else null
        val pieces = ArrayList<Piece>()
        val blocks = ArrayList<ClipBlock>()
        var cursor = 0L
        var raw = 0L

        project.clips.forEachIndexed { index, clip ->
            val asset = project.asset(clip.assetId) ?: return@forEachIndexed
            val end = if (clip.trimEndMs in 1..asset.durationMs) clip.trimEndMs else asset.durationMs
            val base = Span(clip.trimStartMs.coerceIn(0, end), end)
            raw += base.lengthMs
            val analysis = analyses[asset.id]
            val keeps = if (analysis == null) listOf(base) else
                CutPlanner.keeps(analysis, asset.durationMs, project.cutMode, project.cutStrength)
            var ranges = intersect(listOf(base), keeps)
            if (clip.extraCuts.isNotEmpty()) ranges = subtract(ranges, clip.extraCuts)
            ranges = ranges.filter { it.lengthMs >= 120 }
            if (ranges.isEmpty() && base.lengthMs > 0) ranges = listOf(Span(base.startMs, min(base.endMs, base.startMs + 1000)))

            val blockStart = cursor
            val marks = ArrayList<Long>()
            ranges.forEachIndexed { k, r ->
                var srcEnd = r.endMs
                if (beats != null) {
                    // Land the end of this piece on a beat by trimming a little off it.
                    val outEnd = cursor + ((r.endMs - r.startMs) / clip.speed).roundToLong()
                    val beat = beats.lastOrNull { it <= outEnd && outEnd - it <= 450 && it > cursor + 250 }
                    if (beat != null) srcEnd = r.startMs + ((beat - cursor) * clip.speed).roundToLong()
                }
                val p = Piece(index, clip.id, asset.id, r.startMs, srcEnd, clip.speed, cursor, clip.volume, clip.zoom,
                    clip.fit, clip.panX, clip.panY, clipStart = k == 0)
                pieces += p
                cursor = p.outEndMs
                if (k < ranges.size - 1) marks += cursor
            }
            blocks += ClipBlock(index, blockStart, cursor, marks)
        }

        val captions = ArrayList<OutCaption>()
        for (p in pieces) {
            val words = analyses[p.assetId]?.words ?: continue
            for (w in words) {
                if (w.endMs <= p.srcStartMs || w.startMs >= p.srcEndMs) continue
                // Mostly cut away: drop rather than flash a fragment.
                val overlap = min(w.endMs, p.srcEndMs) - max(w.startMs, p.srcStartMs)
                if (overlap < (w.endMs - w.startMs) * 0.45) continue
                val key = "${p.assetId}@${w.startMs}"
                val text = project.captionEdits[key] ?: w.text
                if (text.isBlank()) continue
                val s = p.outStartMs + ((max(w.startMs, p.srcStartMs) - p.srcStartMs) / p.speed).roundToLong()
                val e = p.outStartMs + ((min(w.endMs, p.srcEndMs) - p.srcStartMs) / p.speed).roundToLong()
                if (captions.lastOrNull()?.key == key) continue
                captions += OutCaption(s, max(e, s + 400), text, key)
            }
        }
        // No overlaps, so one caption shows at a time.
        for (i in 0 until captions.size - 1) {
            if (captions[i].endMs > captions[i + 1].startMs) captions[i] = captions[i].copy(endMs = captions[i + 1].startMs)
        }

        val speech = if (captions.isNotEmpty()) merge(captions.map { Span(it.startMs, it.endMs) }, 400)
        else loudSpans(pieces, analyses)
        val cuts = blocks.drop(1).mapNotNull { b ->
            val t = project.clips[b.clipIndex].transitionIn ?: project.transition
            if (t == Transition.NONE) null else Cut(b.outStartMs, t, project.transitionMs.coerceIn(60, 1200))
        }
        return Plan(pieces, blocks, captions.filter { it.endMs > it.startMs }, speech, cursor, raw, cuts)
    }

    /** Maps an output time to (clip index, source time) for seeking from the timeline. */
    fun locate(plan: Plan, outMs: Long): Pair<Int, Long>? {
        val p = plan.pieces.firstOrNull { outMs < it.outEndMs } ?: plan.pieces.lastOrNull() ?: return null
        return p.clipIndex to (p.srcStartMs + ((outMs - p.outStartMs).coerceAtLeast(0) * p.speed).roundToLong())
    }

    private fun loudSpans(pieces: List<Piece>, analyses: Map<String, Analysis>): List<Span> {
        val spans = ArrayList<Span>()
        for (p in pieces) {
            val loud = analyses[p.assetId]?.loudness ?: continue
            if (loud.isEmpty()) continue
            val sorted = loud.sorted()
            val floor = sorted[(sorted.size * 0.1).toInt()]
            val peak = sorted[min(sorted.size - 1, (sorted.size * 0.95).toInt())]
            val threshold = floor + (peak - floor) * 0.4
            var w = (p.srcStartMs / 100).toInt()
            while (w * 100L < p.srcEndMs && w < loud.size) {
                if (loud[w] > threshold) {
                    val s = p.outStartMs + ((w * 100L - p.srcStartMs).coerceAtLeast(0) / p.speed).roundToLong()
                    spans += Span(s, s + (100 / p.speed).roundToLong())
                }
                w++
            }
        }
        return merge(spans, 500)
    }

    fun intersect(a: List<Span>, b: List<Span>): List<Span> {
        val out = ArrayList<Span>()
        for (x in a) for (y in b) {
            val s = max(x.startMs, y.startMs)
            val e = min(x.endMs, y.endMs)
            if (e > s) out += Span(s, e)
        }
        return out.sortedBy { it.startMs }
    }

    fun subtract(a: List<Span>, cuts: List<Span>): List<Span> {
        var result = a
        for (c in cuts) {
            result = result.flatMap { r ->
                when {
                    c.endMs <= r.startMs || c.startMs >= r.endMs -> listOf(r)
                    else -> listOfNotNull(
                        Span(r.startMs, c.startMs).takeIf { it.lengthMs > 0 },
                        Span(c.endMs, r.endMs).takeIf { it.lengthMs > 0 },
                    )
                }
            }
        }
        return result
    }

    fun merge(spans: List<Span>, gapMs: Long): List<Span> {
        val out = ArrayList<Span>()
        for (s in spans.sortedBy { it.startMs }) {
            val last = out.lastOrNull()
            if (last != null && s.startMs - last.endMs <= gapMs) out[out.size - 1] = Span(last.startMs, max(last.endMs, s.endMs))
            else out += s
        }
        return out
    }
}

/**
 * Decides which parts of a clip to keep from its loudness and motion.
 * The quiet threshold adapts to each clip, between its background noise and its speech level.
 */
object CutPlanner {
    private const val WINDOW = 100L
    private val cache = object : LinkedHashMap<String, List<Span>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Span>>?) = size > 64
    }

    fun keeps(a: Analysis, durationMs: Long, mode: CutMode, strength: Float): List<Span> {
        val whole = listOf(Span(0, durationMs))
        if (mode == CutMode.OFF || a.loudness.isEmpty() || durationMs < 1500) return whole
        val key = "${System.identityHashCode(a.loudness)}:$mode:${(strength * 20).toInt()}"
        synchronized(cache) { cache[key]?.let { return it } }

        val db = a.loudness
        val sorted = db.sorted()
        val floor = sorted[(sorted.size * 0.10).toInt()]
        val peak = sorted[min(sorted.size - 1, (sorted.size * 0.95).toInt())]
        if (peak - floor < 10) return whole // constant sound: no real pauses to find
        val threshold = floor + lerp(0.18f, 0.42f, strength) * (peak - floor)
        val minRun = if (mode == CutMode.DEAD) lerp(2000f, 1000f, strength) else lerp(900f, 350f, strength)
        val pad = lerp(220f, 110f, strength).toLong()
        val still = lerp(3f, 7f, strength)

        val cuts = ArrayList<Span>()
        var start = -1
        for (i in 0..db.size) {
            val quiet = i < db.size && db[i] < threshold
            if (quiet && start < 0) start = i
            if (!quiet && start >= 0) {
                val r = Span(start * WINDOW, min(durationMs, i * WINDOW))
                start = -1
                if (r.lengthMs < minRun) continue
                if (mode == CutMode.DEAD && a.motion.isNotEmpty() && averageMotion(a.motion, r) >= still) continue
                val s = if (r.startMs == 0L) 0L else r.startMs + pad
                val e = if (r.endMs >= durationMs) durationMs else r.endMs - pad
                if (e - s >= 150) cuts += Span(s, e)
            }
        }
        val keeps = Timeline.subtract(whole, cuts).filter { it.lengthMs >= 300 }.ifEmpty { whole }
        synchronized(cache) { cache[key] = keeps }
        return keeps
    }

    private fun averageMotion(motion: List<Float>, r: Span): Float {
        val a = (r.startMs / 1000).toInt().coerceIn(0, motion.size - 1)
        val b = ((r.endMs + 999) / 1000).toInt().coerceIn(a + 1, motion.size)
        var sum = 0f
        for (i in a until b) sum += motion[i]
        return sum / (b - a)
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t.coerceIn(0f, 1f)
}

/** Loudness of a source range, used to score moments. */
fun Analysis.energy(span: Span): Float {
    if (loudness.isEmpty()) return 0f
    val a = (span.startMs / 100).toInt().coerceIn(0, loudness.size - 1)
    val b = (span.endMs / 100).toInt().coerceIn(a + 1, loudness.size)
    var sum = 0f
    for (i in a until b) sum += loudness[i]
    return sum / (b - a)
}

fun Analysis.movement(span: Span): Float {
    if (motion.isEmpty()) return 0f
    val a = (span.startMs / 1000).toInt().coerceIn(0, motion.size - 1)
    val b = ((span.endMs + 999) / 1000).toInt().coerceIn(a + 1, motion.size)
    var sum = 0f
    for (i in a until b) sum += motion[i]
    return sum / (b - a)
}

fun Analysis.speechMs(span: Span): Long = words.orEmpty().sumOf { w ->
    max(0L, min(w.endMs, span.endMs) - max(w.startMs, span.startMs))
}

@Suppress("unused")
private fun nearest(list: List<Long>, t: Long) = list.minByOrNull { abs(it - t) }
