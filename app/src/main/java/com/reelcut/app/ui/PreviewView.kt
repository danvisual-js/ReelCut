package com.reelcut.app.ui

import android.graphics.Matrix
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import com.reelcut.app.model.CaptionStyle
import com.reelcut.app.model.Plan
import com.reelcut.app.model.Project
import com.reelcut.app.model.Transition
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The video, cropped to the output shape like the export, with captions,
 * title, dips and countdown numbers drawn live at the playhead.
 */
@UnstableApi
@Composable
fun PreviewView(
    player: androidx.media3.exoplayer.ExoPlayer,
    videoW: Int,
    videoH: Int,
    piece: com.reelcut.app.model.Piece?,
    project: Project,
    plan: Plan,
    outMs: Long,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.clipToBounds().background(Color.Black)) {
        val density = LocalDensity.current
        val frameW = constraints.maxWidth.toFloat()
        val frameH = constraints.maxHeight.toFloat()
        val textureHolder = remember { arrayOfNulls<TextureView>(1) }
        // Clip zoom plus the "Zoom in" transition at the start of a clip.
        val zoomCut = if (piece?.clipStart == true) plan.cuts.firstOrNull { it.outMs == piece.outStartMs && it.transition == Transition.ZOOM } else null
        val zoom = (piece?.zoom ?: 1f) * (zoomCut?.let { com.reelcut.app.media.Look.transitionZoom(outMs - piece!!.outStartMs, it.durationMs) } ?: 1f)

        AndroidView(
            factory = { ctx ->
                TextureView(ctx).also { tv ->
                    textureHolder[0] = tv
                    player.setVideoTextureView(tv)
                    tv.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                        (v.tag as? Frame)?.let { f -> applyFrame(v as TextureView, f) }
                    }
                }
            },
            modifier = Modifier.fillMaxSize(),
            update = { tv ->
                val f = Frame(videoW, videoH, piece?.fit ?: false, zoom, piece?.panX ?: 0f, piece?.panY ?: 0f, project.grade)
                if (tv.tag != f) { tv.tag = f; applyFrame(tv, f) }
            },
        )
        DisposableEffect(player) { onDispose { textureHolder[0]?.let { player.clearVideoTextureView(it) } } }

        val short = min(frameW, frameH)
        fun sp(px: Float): TextUnit = with(density) { px.toSp() }

        // Fade and flash transitions.
        plan.cuts.minByOrNull { abs(it.outMs - outMs) }?.let { c ->
            val a = com.reelcut.app.media.TransitionMath.alpha(c, outMs)
            if (a > 0f) Box(Modifier.fillMaxSize().alpha(a).background(if (c.transition == Transition.FLASH) Color.White else Color.Black))
        }

        // Letterbox bars.
        if (project.letterbox) {
            val bar = com.reelcut.app.media.Letterbox.barFraction(frameW.toInt(), frameH.toInt())
            Box(Modifier.fillMaxWidth().fillMaxHeight(bar).background(Color.Black).align(Alignment.TopCenter))
            Box(Modifier.fillMaxWidth().fillMaxHeight(bar).background(Color.Black).align(Alignment.BottomCenter))
        }

        // Intro title.
        val titleSec = project.titleSeconds
        if (project.titleText.isNotBlank() && outMs < titleSec * 1000) {
            val t = outMs / 1000f
            val a = min(1f, min(t / 0.3f, (titleSec - t) / 0.4f)).coerceIn(0f, 1f)
            CenteredAt(0.4f, Modifier.alpha(a)) {
                StyledText(project.titleText.trim(), CaptionStyle.OUTLINE, sp(short * 0.105f), maxWidthFraction = 0.86f)
            }
        }

        // Captions.
        if (project.captionsOn && project.export.captions != "off") {
            plan.captions.firstOrNull { outMs >= it.startMs && outMs < it.endMs }?.let { c ->
                CenteredAt(project.captionY) { StyledText(c.text, project.captionStyle, sp(short * 0.062f), maxWidthFraction = 0.84f) }
            }
        }
    }
}

/** Places content so its centre is [fraction] of the way down the frame. */
@Composable
private fun CenteredAt(fraction: Float, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier.fillMaxSize()) { measurables, constraints ->
        val p = measurables.first().measure(constraints.copy(minWidth = 0, minHeight = 0))
        layout(constraints.maxWidth, constraints.maxHeight) {
            val y = (constraints.maxHeight * fraction - p.height / 2f).roundToInt().coerceIn(0, max(0, constraints.maxHeight - p.height))
            p.place((constraints.maxWidth - p.width) / 2, y)
        }
    }
}

/** Mirrors TextArt (the export's caption renderer) in Compose. */
@Composable
private fun StyledText(text: String, style: CaptionStyle, size: TextUnit, maxWidthFraction: Float = 0.84f) {
    val shown = if (style == CaptionStyle.POP) text.uppercase() else text
    val color = if (style == CaptionStyle.POP) Color(0xFFFFE14D) else Color.White
    val weight = if (style == CaptionStyle.MINIMAL) FontWeight.Normal else FontWeight.Bold
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val maxW = maxWidth * maxWidthFraction
        val pad = with(LocalDensity.current) { (size.toPx() * 0.42f).toDp() }
        val base = TextStyle(fontSize = size, fontWeight = weight, textAlign = TextAlign.Center, lineHeight = size * 1.15f)
        Box(
            Modifier.wrapContentSize()
                .then(if (style == CaptionStyle.BOLD_BOX) Modifier.background(Color(0xBE000000), RoundedCornerShape(pad * 0.4f)) else Modifier)
                .padding(pad)
                .widthIn(max = maxW),
        ) {
            when (style) {
                CaptionStyle.OUTLINE, CaptionStyle.POP -> {
                    val strokePx = with(LocalDensity.current) { size.toPx() * 0.14f }
                    Text(shown, style = base.copy(color = Color.Black, drawStyle = Stroke(width = strokePx, join = androidx.compose.ui.graphics.StrokeJoin.Round)))
                    Text(shown, style = base.copy(color = color))
                }
                CaptionStyle.MINIMAL -> Text(shown, style = base.copy(color = color, shadow = Shadow(Color(0xC8000000), Offset(0f, 2f), 8f)))
                CaptionStyle.BOLD_BOX -> Text(shown, style = base.copy(color = color))
            }
        }
    }
}

private data class Frame(val videoW: Int, val videoH: Int, val fit: Boolean, val zoom: Float, val panX: Float, val panY: Float, val grade: com.reelcut.app.model.Grade)

/** Frames the video like the export (fill or fit, zoom, pan) and applies the colour look. */
private fun applyFrame(tv: TextureView, f: Frame) {
    com.reelcut.app.media.Look.viewMatrix(tv.width.toFloat(), tv.height.toFloat(), f.videoW, f.videoH, f.fit, f.zoom, f.panX, f.panY)
        ?.let { tv.setTransform(it) }
    val cm = com.reelcut.app.media.Look.colorMatrix(f.grade)
    if (cm == null) tv.setLayerPaint(null)
    else tv.setLayerPaint(android.graphics.Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(cm) })
}

@Suppress("unused")
private fun Offset.toInt() = IntOffset(x.roundToInt(), y.roundToInt())
