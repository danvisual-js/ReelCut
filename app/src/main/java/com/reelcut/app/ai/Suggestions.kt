package com.reelcut.app.ai

import com.reelcut.app.model.Analysis
import com.reelcut.app.model.ClipItem
import com.reelcut.app.model.CutMode
import com.reelcut.app.model.OutCaption
import com.reelcut.app.model.Project
import com.reelcut.app.model.Span
import com.reelcut.app.model.Template
import com.reelcut.app.model.Timeline
import com.reelcut.app.model.energy
import com.reelcut.app.model.movement
import com.reelcut.app.model.newId
import com.reelcut.app.model.speechMs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** Advice from Claude, when the person has added an API key. */
data class ClaudeAdvice(val title: String?, val hookKey: String?, val keepKeys: Set<String>)

/**
 * On-device editing suggestions: free, offline and instant. They work from the
 * measured loudness, motion and transcript; Claude's advice, when present, is
 * folded in as a strong hint.
 */
object Suggestions {
    private val hookWords = listOf(
        "how", "why", "secret", "mistake", "never", "always", "best", "worst", "stop", "tip", "hack",
        "nobody", "everyone", "truth", "actually", "you need", "don't", "biggest", "first", "?",
    )

    /** A short window of source video with a score for how watchable it is. */
    private data class Window(val clipIndex: Int, val clipId: String, val assetId: String, val span: Span, val outMs: Long, var score: Float)

    /** Keeps the liveliest moments so the video fits [targetSec]. */
    fun trimToTarget(project: Project, analyses: Map<String, Analysis>, targetSec: Int, advice: ClaudeAdvice? = null): Project {
        val clean = project.copy(clips = project.clips.map { it.copy(extraCuts = emptyList()) })
        val plan = Timeline.plan(clean, analyses)
        val target = targetSec * 1000L
        if (target <= 0 || plan.durationMs <= target) return clean

        val windows = windows(clean, analyses, plan, maxLenMs = 3500)
        if (advice != null && advice.keepKeys.isNotEmpty()) {
            for (w in windows) {
                if (plan.captions.any { it.key in advice.keepKeys && overlapsOut(it, w) }) w.score += 3f
            }
        }
        // Keep the best windows (in output time, so sped-up clips count right), then
        // correct until the real timeline lands on the target length.
        val speedOf = clean.clips.associate { it.id to it.speed }
        fun outLen(w: Window, span: Span = w.span) = (span.lengthMs / (speedOf[w.clipId] ?: 1f)).toLong()
        val kept = LinkedHashMap<Window, Span>()
        var total = 0L
        val ranked = windows.sortedByDescending { it.score }
        for (w in ranked) {
            if (total >= target) break
            kept[w] = w.span
            total += outLen(w)
        }
        fun build(): Project {
            val cutsByClip = HashMap<String, MutableList<Span>>()
            for (w in windows) {
                val k = kept[w]
                when {
                    k == null -> cutsByClip.getOrPut(w.clipId) { ArrayList() } += w.span
                    k.endMs < w.span.endMs -> cutsByClip.getOrPut(w.clipId) { ArrayList() } += Span(k.endMs, w.span.endMs)
                }
            }
            return clean.copy(clips = clean.clips.map { c ->
                val cuts = cutsByClip[c.id] ?: return@map c
                c.copy(extraCuts = Timeline.merge(cuts, 0))
            })
        }
        var result = build()
        repeat(6) {
            val diff = Timeline.plan(result, analyses).durationMs - target
            if (kotlin.math.abs(diff) <= 60) return result
            if (diff > 0) {
                // Too long: shorten the weakest kept windows from their ends.
                var excess = diff
                for (w in kept.keys.sortedBy { it.score }) {
                    if (excess <= 0) break
                    val span = kept[w]!!
                    val speed = speedOf[w.clipId] ?: 1f
                    val canLose = outLen(w, span) - 400
                    if (canLose <= 0) { kept.remove(w); excess -= outLen(w, span); continue }
                    val lose = minOf(canLose, excess)
                    kept[w] = Span(span.startMs, span.endMs - (lose * speed).toLong())
                    excess -= lose
                }
            } else {
                // Too short: bring back part of the best unused window.
                var missing = -diff
                for (w in ranked) {
                    if (missing <= 0) break
                    val speed = speedOf[w.clipId] ?: 1f
                    val have = kept[w]
                    if (have != null && have.endMs >= w.span.endMs) continue
                    val start = have?.startMs ?: w.span.startMs
                    val currentEnd = have?.endMs ?: w.span.startMs
                    val add = minOf((w.span.endMs - currentEnd), (missing * speed).toLong())
                    if (add < 150 && have == null) continue
                    kept[w] = Span(start, currentEnd + add)
                    missing -= (add / speed).toLong()
                }
            }
            result = build()
        }
        return result
    }

    /** Puts the most attention-grabbing line at the very start. */
    fun hookFirst(project: Project, analyses: Map<String, Analysis>, advice: ClaudeAdvice? = null): Project {
        val base = removeHook(project)
        val plan = Timeline.plan(base, analyses)
        if (plan.captions.size < 3) return base
        val best = advice?.hookKey?.let { k -> plan.captions.firstOrNull { it.key == k } }
            ?: plan.captions.drop(1).maxByOrNull { hookScore(it, plan.captions.indexOf(it)) } ?: return base
        val assetId = best.key.substringBefore('@')
        val words = analyses[assetId]?.words ?: return base
        val startSrc = best.key.substringAfter('@').toLongOrNull() ?: return base
        val idx = words.indexOfFirst { it.startMs == startSrc }
        if (idx < 0) return base
        // Take the line plus the next one if it finishes the thought.
        val end = words.getOrNull(idx + 1)?.takeIf { it.startMs - words[idx].endMs < 600 }?.endMs ?: words[idx].endMs
        val hook = ClipItem(
            assetId = assetId,
            trimStartMs = max(0, startSrc - 150),
            trimEndMs = end + 250,
            isHook = true,
        )
        return base.copy(clips = listOf(hook) + base.clips)
    }

    fun removeHook(project: Project) = project.copy(clips = project.clips.filterNot { it.isHook })

    /** A short title from what's said. */
    fun title(project: Project, analyses: Map<String, Analysis>): String {
        val plan = Timeline.plan(project, analyses)
        val lines = plan.captions.map { it.text.trim() }
        if (lines.isEmpty()) return project.name.takeIf { it != "Untitled" } ?: ""
        // Prefer a line with a number or a hook word near the start.
        val pick = lines.take(12).maxByOrNull { l ->
            val lower = l.lowercase()
            (if (lower.any { it.isDigit() }) 2 else 0) + hookWords.count { lower.contains(it) } - (if (l.length > 42) 2 else 0)
        } ?: lines.first()
        val words = pick.trim('.', ',', ' ').split(' ').filter { it.isNotBlank() }.take(7)
        return words.joinToString(" ").replaceFirstChar { it.uppercase() }.take(42)
    }

    /**
     * Applies a trend template. Montage styles build shots in turn from each
     * video (so every cut shows different footage), picking each video's
     * liveliest unused moments. Talking styles keep what's said.
     */
    fun applyTemplate(base: Project, t: Template, analyses: Map<String, Analysis>, platformTargetSec: Int): Project {
        var p = base.copy(
            templateId = t.id,
            captionStyle = t.captionStyle,
            transition = t.transition,
            transitionMs = t.transitionMs.coerceAtLeast(60),
            grade = t.grade,
            letterbox = t.letterbox,
            ai = base.ai.copy(beatSync = t.beatSync),
        )
        val target = (if (t.targetSec > 0) t.targetSec else platformTargetSec) * 1000L

        if (t.keepSpeech) {
            if (p.cutMode == CutMode.OFF) p = p.copy(cutMode = CutMode.PAUSES)
            if (target > 0) p = trimToTarget(p, analyses, (target / 1000).toInt())
            // Each spoken stretch becomes its own clip so zoom can alternate between them.
            val plan = Timeline.plan(p, analyses)
            val clips = plan.pieces.mapIndexed { i, pc ->
                ClipItem(assetId = pc.assetId, trimStartMs = pc.srcStartMs, trimEndMs = pc.srcEndMs, speed = pc.speed,
                    volume = pc.volume, zoom = t.zooms[i % t.zooms.size])
            }
            return p.copy(clips = clips.ifEmpty { p.clips }, cutMode = CutMode.OFF)
        }

        val assets = base.clips.mapNotNull { base.asset(it.assetId) }.filter { it.ready }.distinctBy { it.id }
        if (assets.isEmpty()) return p
        val total = if (target > 0) target else min(60_000L, assets.sumOf { it.durationMs })

        // Shot list: optional intro, then the repeating pattern.
        data class Slot(val outMs: Long, val speed: Float, val zoom: Float)
        val slots = ArrayList<Slot>()
        var sum = 0L
        if (t.introSec > 0) { slots += Slot((t.introSec * 1000).toLong(), t.introSpeed, 1f); sum += slots[0].outMs }
        var k = 0
        while (sum < total && slots.size < 80) {
            val len = (t.shots[k % t.shots.size] * 1000).toLong()
            slots += Slot(len, t.speeds[k % t.speeds.size], t.zooms[k % t.zooms.size])
            sum += len; k++
        }

        val scores = assets.associate { it.id to MomentScores(analyses[it.id], it.durationMs) }
        val used = HashMap<String, MutableList<Span>>()
        val clips = slots.mapIndexed { i, slot ->
            val asset = assets[i % assets.size]
            val srcLen = (slot.outMs * slot.speed).toLong().coerceAtMost(asset.durationMs)
            val taken = used.getOrPut(asset.id) { ArrayList() }
            var start = scores[asset.id]!!.best(srcLen, taken)
            if (start == null) { taken.clear(); start = scores[asset.id]!!.best(srcLen, taken) ?: 0L }
            taken += Span(start, start + srcLen)
            ClipItem(assetId = asset.id, trimStartMs = start, trimEndMs = start + srcLen, speed = slot.speed, zoom = slot.zoom)
        }
        return p.copy(clips = clips, cutMode = CutMode.OFF)
    }

    /** How lively each quarter-second of a video is (movement and sound), for picking shots. */
    private class MomentScores(a: Analysis?, private val durationMs: Long) {
        private val step = 250L
        private val prefix: DoubleArray

        init {
            val n = (durationMs / step).toInt().coerceAtLeast(1)
            val raw = DoubleArray(n) { i ->
                val ms = i * step
                val loud = a?.loudness?.getOrNull((ms / 100).toInt())?.toDouble() ?: -40.0
                val move = a?.motion?.getOrNull((ms / 1000).toInt())?.toDouble() ?: 4.0
                // Gently prefer the middle over the first/last second (camera handling).
                val edge = if (ms < 800 || ms > durationMs - 800) -0.5 else 0.0
                (loud + 60) / 60 + move / 12 + edge
            }
            prefix = DoubleArray(n + 1)
            for (i in 0 until n) prefix[i + 1] = prefix[i] + raw[i]
        }

        /** Start of the liveliest window of [lenMs] that doesn't overlap [taken], or null. */
        fun best(lenMs: Long, taken: List<Span>): Long? {
            val w = (lenMs / step).toInt().coerceAtLeast(1)
            val n = prefix.size - 1
            var bestStart: Long? = null
            var bestScore = Double.NEGATIVE_INFINITY
            var i = 0
            while (i + w <= n) {
                val s = i * step
                val e = s + lenMs
                if (taken.none { s < it.endMs + 300 && e > it.startMs - 300 }) {
                    val score = (prefix[i + w] - prefix[i]) / w
                    if (score > bestScore) { bestScore = score; bestStart = s }
                }
                i++
            }
            if (bestStart == null && n < w && taken.isEmpty()) return 0L
            return bestStart
        }
    }

    private fun windows(project: Project, analyses: Map<String, Analysis>, plan: com.reelcut.app.model.Plan, maxLenMs: Long): List<Window> {
        val out = ArrayList<Window>()
        val energies = ArrayList<Float>()
        val motions = ArrayList<Float>()
        for (piece in plan.pieces) {
            val a = analyses[piece.assetId]
            // Prefer to split where a spoken line ends, so sentences aren't chopped.
            val boundaries = a?.words.orEmpty().map { it.endMs }.filter { it > piece.srcStartMs && it < piece.srcEndMs }
            var s = piece.srcStartMs
            while (s < piece.srcEndMs - 200) {
                val hardEnd = min(piece.srcEndMs, s + maxLenMs)
                val soft = boundaries.lastOrNull { it in (s + maxLenMs / 2)..hardEnd }
                val e = if (hardEnd == piece.srcEndMs) hardEnd else soft ?: hardEnd
                val span = Span(s, e)
                val outMs = piece.outStartMs + ((s - piece.srcStartMs) / piece.speed).roundToLong()
                out += Window(piece.clipIndex, piece.clipId, piece.assetId, span, outMs, 0f)
                energies += a?.energy(span) ?: -60f
                motions += a?.movement(span) ?: 0f
                s = e
            }
        }
        if (out.isEmpty()) return out
        val eMin = energies.minOrNull() ?: 0f
        val eMax = energies.maxOrNull() ?: 1f
        val mMax = (motions.maxOrNull() ?: 1f).coerceAtLeast(1f)
        out.forEachIndexed { i, w ->
            val a = analyses[w.assetId]
            val speech = (a?.speechMs(w.span) ?: 0L).toFloat() / w.span.lengthMs.coerceAtLeast(1)
            val energy = if (eMax > eMin) (energies[i] - eMin) / (eMax - eMin) else 0.5f
            w.score = speech * 2f + energy + motions[i] / mMax * 0.6f + (if (i == 0) 0.6f else 0f)
        }
        return out
    }

    private fun overlapsOut(c: OutCaption, w: Window): Boolean = c.startMs < w.outMs + w.span.lengthMs && c.endMs > w.outMs

    private fun hookScore(c: OutCaption, index: Int): Float {
        val lower = c.text.lowercase()
        var s = hookWords.count { lower.contains(it) } * 1.5f
        if (lower.any { it.isDigit() }) s += 1.5f
        if (lower.contains("?")) s += 1f
        if (c.text.length in 12..60) s += 0.5f
        return s - index * 0.02f
    }
}
