package com.reelcut.app.media

import android.graphics.ColorMatrix
import android.graphics.Matrix
import androidx.media3.common.Effect
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter
import com.reelcut.app.model.Grade
import kotlin.math.max
import kotlin.math.min

/**
 * Colour looks and framing, defined once and turned into both the preview's
 * view transforms and the export's GPU effects, so they match.
 */
object Look {
    private data class Params(
        val saturation: Float = 1f, val contrast: Float = 0f, val brightness: Float = 0f,
        val r: Float = 1f, val g: Float = 1f, val b: Float = 1f, val gray: Boolean = false,
    )

    private fun params(grade: Grade) = when (grade) {
        Grade.NONE -> Params()
        Grade.PUNCHY -> Params(saturation = 1.3f, contrast = 0.15f)
        Grade.CINE -> Params(saturation = 0.8f, contrast = 0.1f, r = 1.04f, b = 1.08f)
        Grade.WARM -> Params(saturation = 1.05f, r = 1.08f, g = 1.02f, b = 0.88f)
        Grade.FILM -> Params(saturation = 0.7f, contrast = -0.12f, brightness = 0.04f)
        Grade.BW -> Params(gray = true, contrast = 0.12f)
    }

    /** For the preview: a colour matrix applied to the video view. */
    fun colorMatrix(grade: Grade): ColorMatrix? {
        if (grade == Grade.NONE) return null
        val p = params(grade)
        val m = ColorMatrix()
        m.setSaturation(if (p.gray) 0f else p.saturation)
        m.postConcat(ColorMatrix(floatArrayOf(
            p.r, 0f, 0f, 0f, 0f,
            0f, p.g, 0f, 0f, 0f,
            0f, 0f, p.b, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )))
        val c = 1f + p.contrast
        val offset = 128f * (1f - c) + 255f * p.brightness
        m.postConcat(ColorMatrix(floatArrayOf(
            c, 0f, 0f, 0f, offset,
            0f, c, 0f, 0f, offset,
            0f, 0f, c, 0f, offset,
            0f, 0f, 0f, 1f, 0f,
        )))
        return m
    }

    /** For the export: the same look as Media3 GPU effects. */
    @UnstableApi
    fun effects(grade: Grade): List<Effect> {
        if (grade == Grade.NONE) return emptyList()
        val p = params(grade)
        val out = ArrayList<Effect>()
        if (p.gray) out += RgbFilter.createGrayscaleFilter()
        else if (p.saturation != 1f) out += HslAdjustment.Builder().adjustSaturation(((p.saturation - 1f) * 100f).coerceIn(-100f, 100f)).build()
        if (p.r != 1f || p.g != 1f || p.b != 1f) out += RgbAdjustment.Builder().setRedScale(p.r).setGreenScale(p.g).setBlueScale(p.b).build()
        if (p.contrast != 0f) out += Contrast(p.contrast)
        if (p.brightness != 0f) out += Brightness(p.brightness)
        return out
    }

    /** How much of the source is hidden on each axis once framed (0..1), for panning. */
    fun hidden(inW: Int, inH: Int, outW: Int, outH: Int, fit: Boolean, zoom: Float): Pair<Float, Float> {
        if (inW <= 0 || inH <= 0 || outW <= 0 || outH <= 0) return 0f to 0f
        val ri = inW.toFloat() / inH
        val ro = outW.toFloat() / outH
        var visX = 1f
        var visY = 1f
        if (!fit) { if (ri > ro) visX = ro / ri else visY = ri / ro }
        return max(0f, 1f - visX / zoom) to max(0f, 1f - visY / zoom)
    }

    /** Zoom added at the start of a clip by the "Zoom in" transition: 1.18 easing to 1. */
    fun transitionZoom(msIntoClip: Long, durationMs: Int): Float {
        if (durationMs <= 0 || msIntoClip >= durationMs || msIntoClip < 0) return 1f
        val t = msIntoClip.toFloat() / durationMs
        val ease = 1f - (1f - t) * (1f - t)
        return 1f + 0.18f * (1f - ease)
    }

    /** Preview: the TextureView transform that frames the video like the export. */
    fun viewMatrix(viewW: Float, viewH: Float, videoW: Int, videoH: Int, fit: Boolean, zoom: Float, panX: Float, panY: Float): Matrix? {
        if (viewW <= 0 || viewH <= 0 || videoW <= 0 || videoH <= 0) return null
        val s = if (fit) min(viewW / videoW, viewH / videoH) else max(viewW / videoW, viewH / videoH)
        val dw = videoW * s * zoom
        val dh = videoH * s * zoom
        val tx = -panX * max(0f, dw - viewW) / 2f
        val ty = -panY * max(0f, dh - viewH) / 2f
        return Matrix().apply {
            setScale(dw / viewW, dh / viewH, viewW / 2f, viewH / 2f)
            postTranslate(tx, ty)
        }
    }
}

/**
 * Export: zoom, pan and the zoom-in transition for one piece, applied before the
 * frame is fitted or cropped to the output shape. Times are measured from the
 * piece's first frame.
 */
@UnstableApi
class FrameTransform(
    private val zoom: Float,
    private val panX: Float,
    private val panY: Float,
    private val hiddenX: Float,
    private val hiddenY: Float,
    private val zoomInMs: Int,
    private val speed: Float,
) : MatrixTransformation {
    private var firstUs = Long.MIN_VALUE

    override fun getMatrix(presentationTimeUs: Long): Matrix {
        if (firstUs == Long.MIN_VALUE) firstUs = presentationTimeUs
        val msIn = ((presentationTimeUs - firstUs) / 1000 / speed).toLong()
        val z = zoom * Look.transitionZoom(msIn, zoomInMs)
        // NDC spans 2 units, so moving by the hidden fraction brings one edge into view.
        return Matrix().apply {
            setScale(z, z)
            postTranslate(-panX * hiddenX * zoom, panY * hiddenY * zoom)
        }
    }
}
