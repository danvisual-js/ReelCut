package com.reelcut.app.ai

import com.reelcut.app.model.Analysis
import com.reelcut.app.model.ClipItem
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
        // Keep the best windows, then put them back in story order.
        val chosen = HashSet<Window>()
        var total = 0L
        for (w in windows.sortedByDescending { it.score }) {
            if (total >= target) break
            chosen += w
            total += w.span.lengthMs
        }
        val cutsByClip = windows.filter { it !in chosen }.groupBy { it.clipId }
        return clean.copy(clips = clean.clips.map { c ->
            val cuts = cutsByClip[c.id]?.map { it.span } ?: return@map c
            c.copy(extraCuts = Timeline.merge(cuts, 0))
        })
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
     * Applies a template's pacing to the original clips. The original clip list
     * is kept by the caller so the template can be removed again.
     */
    fun applyTemplate(base: Project, t: Template, analyses: Map<String, Analysis>, platformTargetSec: Int): Project {
        var p = base.copy(
            templateId = t.id,
            cutStrength = t.cutStrength,
            captionStyle = t.captionStyle,
            transition = t.transition,
            ai = base.ai.copy(beatSync = t.beatSync || base.ai.beatSync),
        )
        val target = (if (t.targetSec > 0) t.targetSec else platformTargetSec) * 1000L
        if (t.maxShotSec <= 0f) {
            return if (target > 0) trimToTarget(p, analyses, (target / 1000).toInt()) else p
        }
        // Chop into short shots and keep the best ones until the target length.
        val plan = Timeline.plan(p, analyses)
        val windows = windows(p, analyses, plan, maxLenMs = (t.maxShotSec * 1000).toLong())
        val keep = if (target > 0 && plan.durationMs > target) {
            val chosen = HashSet<Window>()
            var total = 0L
            for (w in windows.sortedByDescending { it.score }) {
                if (total >= target) break
                chosen += w; total += w.span.lengthMs
            }
            windows.filter { it in chosen }
        } else windows
        var zoomIn = false
        val clips = keep.map { w ->
            val src = p.clips[w.clipIndex]
            zoomIn = !zoomIn
            ClipItem(
                assetId = w.assetId,
                trimStartMs = w.span.startMs,
                trimEndMs = w.span.endMs,
                speed = src.speed,
                volume = src.volume,
                zoom = if (t.punchIn && !zoomIn) 1.18f else 1f,
            )
        }
        p = p.copy(clips = clips.ifEmpty { p.clips })
        return p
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
