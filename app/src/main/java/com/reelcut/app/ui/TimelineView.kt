package com.reelcut.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reelcut.app.media.Thumbnails
import com.reelcut.app.model.Plan
import com.reelcut.app.model.Project
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val RULER = 16.dp
private val VIDEO = 52.dp
private val CAPS = 18.dp
private val MUSIC = 26.dp
private val GAP = 5.dp

enum class TrimEdge { START, END }

/**
 * A scrolling, pinch-to-zoom timeline with the playhead fixed in the middle,
 * like phone editors. Scrolling scrubs; tapping selects a clip, the caption
 * track or the music; dragging a selected clip's handles trims it.
 */
@Composable
fun TimelineView(
    project: Project,
    plan: Plan,
    positionMs: Long,
    playing: Boolean,
    selectedClip: Int?,
    musicSelected: Boolean,
    captionsSelected: Boolean,
    onScrub: (Long) -> Unit,
    onScrubEnd: () -> Unit,
    onUserScrollStart: () -> Unit,
    onSelectClip: (Int) -> Unit,
    onSelectMusic: () -> Unit,
    onSelectCaptions: () -> Unit,
    onDeselect: () -> Unit,
    onTrim: (clipIndex: Int, edge: TrimEdge, deltaOutMs: Long) -> Unit,
    onTrimStart: () -> Unit,
    onTrimEnd: () -> Unit,
    onAddMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val context = LocalContext.current
    val pxPerSecState = remember { mutableFloatStateOf(with(density) { 44.dp.toPx() }) }
    var pxPerSec by pxPerSecState
    val minPps = with(density) { 6.dp.toPx() }
    val maxPps = with(density) { 420.dp.toPx() }
    val scroll = rememberScrollState()
    val dragged by scroll.interactionSource.collectIsDraggedAsState()
    val measurer = rememberTextMeasurer()
    val thumbs = remember { mutableStateMapOf<String, ImageBitmap>() }
    val latestPlan by rememberUpdatedState(plan)
    val trimNow by rememberUpdatedState(onTrim)
    // While dragging a clip's start edge: its length when the drag began, so the
    // clip (and everything after it) can be drawn with its end held still.
    val startDrag = remember { mutableStateOf<Pair<Int, Long>?>(null) }

    BoxWithConstraints(modifier.fillMaxWidth().background(C.Bg)) {
        val viewW = constraints.maxWidth.toFloat()
        val half = viewW / 2f
        val contentW = (plan.durationMs / 1000f * pxPerSec + viewW).coerceAtLeast(viewW + 1)
        val ruler = with(density) { RULER.toPx() }
        val videoH = with(density) { VIDEO.toPx() }
        val capsH = with(density) { CAPS.toPx() }
        val musicH = with(density) { MUSIC.toPx() }
        val gap = with(density) { GAP.toPx() }
        val videoTop = ruler
        val capsTop = videoTop + videoH + gap
        val musicTop = capsTop + capsH + gap
        val totalH = musicTop + musicH + gap

        fun xOf(ms: Long) = half + ms / 1000f * pxPerSec

        // Follow the player while it plays (and when edits move the playhead),
        // unless the person is scrolling or flinging the timeline themselves.
        val programmatic = remember { booleanArrayOf(false) }
        LaunchedEffect(positionMs, pxPerSec, playing) {
            if (scroll.isScrollInProgress && !programmatic[0]) return@LaunchedEffect
            programmatic[0] = true
            scroll.scrollTo((positionMs / 1000f * pxPerSec).roundToInt())
            programmatic[0] = false
        }
        // Scrubbing: the person drags or flings the timeline, the preview follows.
        val pps by rememberUpdatedState(pxPerSec)
        LaunchedEffect(Unit) {
            snapshotFlow { scroll.value }.collectLatest { v ->
                if (scroll.isScrollInProgress && !programmatic[0]) onScrub((v / pps * 1000).roundToLong())
            }
        }
        LaunchedEffect(dragged) { if (dragged) onUserScrollStart() }
        LaunchedEffect(Unit) {
            snapshotFlow { scroll.isScrollInProgress }.collectLatest { moving -> if (!moving && !programmatic[0]) onScrubEnd() }
        }

        // Load filmstrip frames for the visible stretch.
        val tileW = videoH * 0.75f
        LaunchedEffect(scroll.value / 200, pxPerSec, plan) {
            val left = scroll.value - half
            val right = left + viewW * 2
            for (p in latestPlan.pieces) {
                val a = project.asset(p.assetId) ?: continue
                val x0 = xOf(p.outStartMs)
                val x1 = xOf(p.outEndMs)
                if (x1 < left + half - viewW || x0 > right + half) continue
                var x = x0
                while (x < x1) {
                    val outMs = ((x - half) / pxPerSec * 1000).roundToLong()
                    val src = p.srcStartMs + ((outMs - p.outStartMs) * p.speed).roundToLong()
                    val key = "${a.uri}#${src / 2000}"
                    if (key !in thumbs) Thumbnails.frame(context, a.uri, src)?.let { thumbs[key] = it.asImageBitmap() }
                    x += tileW
                }
            }
        }

        Box(
            Modifier.fillMaxWidth().height(with(density) { totalH.toDp() })
                .pointerInput(Unit) {
                    // Two fingers zoom; one finger is left to the scroll.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } >= 2) {
                                val z = event.calculateZoom()
                                if (z != 1f) {
                                    pxPerSec = (pxPerSec * z).coerceIn(minPps, maxPps)
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                .horizontalScroll(scroll),
        ) {
            Canvas(
                Modifier.width(with(density) { contentW.toDp() }).fillMaxHeight()
                    .pointerInput(plan, pxPerSec) {
                        detectTapGestures { o ->
                            val ms = ((o.x - half) / pxPerSec * 1000).roundToLong()
                            when {
                                o.y in videoTop..(videoTop + videoH) -> {
                                    val b = latestPlan.blocks.firstOrNull { ms in it.outStartMs until it.outEndMs }
                                    if (b != null) onSelectClip(b.clipIndex) else onDeselect()
                                }
                                o.y in capsTop..(capsTop + capsH) -> onSelectCaptions()
                                o.y in musicTop..(musicTop + musicH) -> if (project.music != null) onSelectMusic() else onSelectMusic()
                                else -> onDeselect()
                            }
                        }
                    },
            ) {
                drawRuler(measurer, plan.durationMs, pxPerSec, half, ruler)
                // Video blocks with filmstrips.
                val shift = startShiftPx(startDrag.value, plan, pxPerSec)
                fun offFor(i: Int) = if (startDrag.value != null && i >= startDrag.value!!.first) shift else 0f
                plan.blocks.forEach { b ->
                    val off = offFor(b.clipIndex)
                    val x0 = xOf(b.outStartMs) + off
                    val x1 = xOf(b.outEndMs) + off
                    val tint = C.Tints[b.clipIndex % C.Tints.size]
                    drawRect(tint, Offset(x0, videoTop), Size((x1 - x0 - 2f).coerceAtLeast(1f), videoH))
                    clipRect(x0, videoTop, x1 - 2f, videoTop + videoH) {
                        var x = x0
                        while (x < x1) {
                            val outMs = ((x - off - half) / pxPerSec * 1000).roundToLong()
                            val piece = plan.pieces.firstOrNull { outMs < it.outEndMs && it.clipIndex == b.clipIndex }
                            val a = piece?.let { project.asset(it.assetId) }
                            if (piece != null && a != null) {
                                val src = piece.srcStartMs + ((outMs - piece.outStartMs) * piece.speed).roundToLong()
                                thumbs["${a.uri}#${src / 2000}"]?.let { img ->
                                    drawImage(img, dstOffset = IntOffset(x.roundToInt(), videoTop.roundToInt()), dstSize = IntSize(tileW.roundToInt(), videoH.roundToInt()))
                                }
                            }
                            x += tileW
                        }
                    }
                    // Where auto-cut removed something inside this clip.
                    b.cutMarksMs.forEach { m ->
                        val x = xOf(m) + off
                        drawLine(C.Bg, Offset(x, videoTop), Offset(x, videoTop + videoH), strokeWidth = 3f)
                    }
                    val clip = project.clips.getOrNull(b.clipIndex)
                    val label = buildString {
                        project.asset(clip?.assetId ?: "")?.let { append(it.origin.name.lowercase().replaceFirstChar { c -> c.uppercase() }.replace("_app", "")) }
                        if (clip != null && clip.speed != 1f) append(" · ${clip.speed}x")
                        if (clip != null && clip.volume == 0f) append(" · muted")
                        if (clip?.isHook == true) append(" · hook")
                    }
                    if (x1 - x0 > 40) drawLabel(measurer, label, Offset(x0 + 4f, videoTop + 3f))
                    if (b.clipIndex == selectedClip) {
                        drawRect(Color.White, Offset(x0, videoTop), Size(x1 - x0 - 2f, videoH), style = Stroke(width = 4f))
                        drawLabel(measurer, formatPrecise(b.outEndMs - b.outStartMs), Offset(x1 - 70f, videoTop + videoH - 26f))
                    }
                }
                // Clips still downloading.
                val pending = project.clips.withIndex().filter { (_, c) -> project.asset(c.assetId)?.ready != true }
                var px = xOf(plan.durationMs) + 6f
                pending.forEach { (_, c) ->
                    drawRect(C.Raised, Offset(px, videoTop), Size(120f, videoH))
                    drawLabel(measurer, "Downloading…", Offset(px + 6f, videoTop + videoH / 2 - 10f))
                    px += 126f
                }
                // Captions.
                if (captionsSelected) drawRect(C.GreenDim, Offset(half, capsTop), Size(contentW - viewW, capsH))
                plan.captions.forEach { c ->
                    val x0 = xOf(c.startMs)
                    val x1 = xOf(c.endMs)
                    val active = positionMs >= c.startMs && positionMs < c.endMs
                    val fill = when { !project.captionsOn -> Color(0xFF242427); active -> C.Green; else -> Color(0xFF3A3A3F) }
                    drawRoundRect(fill, Offset(x0, capsTop + 1f), Size((x1 - x0 - 2f).coerceAtLeast(2f), capsH - 2f), CornerRadius(3f))
                    if (x1 - x0 > 30) clipRect(x0, capsTop, x1 - 3f, capsTop + capsH) { drawLabel(measurer, c.text, Offset(x0 + 3f, capsTop + 1f)) }
                }
                if (plan.captions.isEmpty()) drawLabel(measurer, if (project.captionsOn) "No captions yet: open Captions → Generate" else "Captions off · tap to add", Offset(half + 4f, capsTop))
                // Music.
                drawMusic(project, plan, measurer, half, pxPerSec, musicTop, musicH, contentW - viewW, musicSelected)
            }
        }

        // Trim handles for the selected clip, draggable.
        val sel = selectedClip?.let { i -> plan.blocks.firstOrNull { it.clipIndex == i } }
        if (sel != null) {
            val handleW = 14.dp
            val hw = with(density) { handleW.toPx() }
            val selShift = if (startDrag.value != null) startShiftPx(startDrag.value, plan, pxPerSec) else 0f
            listOf(TrimEdge.START to xOf(sel.outStartMs) + selShift, TrimEdge.END to xOf(sel.outEndMs) - hw + selShift).forEach { (edge, x) ->
                val screenX = x - scroll.value
                if (screenX > -hw && screenX < viewW) {
                    // Trims live: the clip shortens under your finger and the preview shows the new edge frame.
                    val remainder = remember(sel.clipIndex, edge) { floatArrayOf(0f) }
                    Box(
                        Modifier.offset { IntOffset(screenX.roundToInt(), videoTop.roundToInt()) }
                            .size(handleW, VIDEO)
                            .background(Color.White)
                            .pointerInput(sel.clipIndex, edge) {
                                detectHorizontalDragGestures(
                                    onDragStart = {
                                        remainder[0] = 0f
                                        if (edge == TrimEdge.START) startDrag.value = sel.clipIndex to (sel.outEndMs - sel.outStartMs)
                                        onTrimStart()
                                    },
                                    onDragEnd = { startDrag.value = null; onTrimEnd() },
                                    onDragCancel = { startDrag.value = null; onTrimEnd() },
                                ) { change, amount ->
                                    change.consume()
                                    val exact = amount / pxPerSecState.floatValue * 1000f + remainder[0]
                                    val ms = exact.toLong()
                                    remainder[0] = exact - ms
                                    if (ms != 0L) trimNow(sel.clipIndex, edge, ms)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) { Box(Modifier.size(2.dp, 16.dp).background(C.Bg)) }
                }
            }
        }

        // Add-more button sits just after the end of the last clip.
        val addX = xOf(plan.durationMs) + 10f - scroll.value + project.clips.count { project.asset(it.assetId)?.ready != true } * 126f
        if (addX < viewW - 10) {
            Box(
                Modifier.offset { IntOffset(addX.coerceAtLeast(half + 6f).roundToInt(), videoTop.roundToInt()) }
                    .size(VIDEO).border(1.dp, C.Line).background(C.Panel).clickable(onClick = onAddMore),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Default.Add, "Add more videos", tint = C.Text) }
        }

        // Fixed playhead.
        Box(Modifier.offset { IntOffset((half - 1).roundToInt(), 0) }.width(2.dp).height(with(density) { totalH.toDp() }).background(Color.White))
        Text(
            formatPrecise(positionMs), Modifier.align(Alignment.TopCenter).offset(y = (-1).dp).background(C.Bg),
            fontSize = 9.sp, color = C.Text,
        )
    }
}

private fun DrawScope.drawRuler(measurer: TextMeasurer, durationMs: Long, pps: Float, half: Float, h: Float) {
    val stepSec = when {
        pps > 200 -> 1
        pps > 80 -> 2
        pps > 30 -> 5
        pps > 12 -> 10
        else -> 30
    }
    var s = 0
    while (s * 1000L <= durationMs + stepSec * 1000) {
        val x = half + s * pps
        drawLine(Color(0xFF3A3A3F), Offset(x, h - 5f), Offset(x, h), strokeWidth = 2f)
        if (s % (stepSec * 2) == 0) drawText(measurer, formatTime(s * 1000L), Offset(x + 3f, 0f), TextStyle(fontSize = 9.sp, color = Color(0xFF6E6E75)))
        s += stepSec
    }
}

private fun DrawScope.drawLabel(measurer: TextMeasurer, text: String, at: Offset) {
    if (text.isEmpty()) return
    drawText(measurer, text, at, TextStyle(fontSize = 9.sp, color = Color(0xE6FFFFFF)))
}

private fun DrawScope.drawMusic(
    project: Project, plan: Plan, measurer: TextMeasurer, half: Float, pps: Float,
    top: Float, h: Float, width: Float, selected: Boolean,
) {
    val m = project.music
    if (m == null) {
        drawRect(C.Panel, Offset(half, top), Size(width.coerceAtLeast(200f), h))
        drawLabel(measurer, "+ Add music", Offset(half + 6f, top + h / 2 - 10f))
        return
    }
    drawRect(C.GreenDim, Offset(half, top), Size(width, h))
    // Waveform points are ~4 a second in song time.
    if (m.waveform.isNotEmpty()) {
        val step = 250L
        var t = 0L
        while (t < plan.durationMs) {
            val songMs = (project.songStartMs + t) % m.durationMs.coerceAtLeast(1)
            val v = m.waveform.getOrElse((songMs / step).toInt()) { 0f }
            val x = half + t / 1000f * pps
            val bar = (v * (h - 6f)).coerceAtLeast(2f)
            drawRect(C.GreenLine, Offset(x, top + (h - bar) / 2), Size((pps * step / 1000f - 1f).coerceAtLeast(1f), bar))
            t += step
        }
    }
    if (project.ai.beatSync) {
        m.beatsMs.forEach { b ->
            val t = b - project.songStartMs
            if (t in 0..plan.durationMs) {
                val x = half + t / 1000f * pps
                drawLine(Color(0x90FFFFFF), Offset(x, top), Offset(x, top + h), strokeWidth = 1f)
            }
        }
    }
    drawLabel(measurer, m.title, Offset(half + 4f, top + 2f))
    if (selected) drawRect(Color.White, Offset(half, top), Size(width, h), style = Stroke(width = 4f))
}

/** How far right to draw a clip whose start is being trimmed, so its end stays put until you let go. */
private fun startShiftPx(drag: Pair<Int, Long>?, plan: Plan, pxPerSec: Float): Float {
    val (index, startLen) = drag ?: return 0f
    val b = plan.blocks.firstOrNull { it.clipIndex == index } ?: return 0f
    return (startLen - (b.outEndMs - b.outStartMs)) / 1000f * pxPerSec
}
