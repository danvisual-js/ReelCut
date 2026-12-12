package com.reelcut.app.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.media3.common.OverlaySettings
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.StaticOverlaySettings
import com.reelcut.app.model.CaptionStyle
import com.reelcut.app.model.OutCaption
import kotlin.math.ceil
import kotlin.math.min

/**
 * Overlays drawn over the finished timeline. They are added as composition-wide
 * effects, so timestamps are output time in both the preview and the export.
 */
object TextArt {
    fun render(text: String, style: CaptionStyle, sizePx: Float, maxWidthPx: Int): Bitmap {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, if (style == CaptionStyle.MINIMAL) Typeface.NORMAL else Typeface.BOLD)
            textSize = sizePx
            color = if (style == CaptionStyle.POP) Color.rgb(255, 225, 77) else Color.WHITE
            if (style == CaptionStyle.MINIMAL) setShadowLayer(sizePx * 0.12f, 0f, sizePx * 0.05f, Color.argb(200, 0, 0, 0))
        }
        val shown = if (style == CaptionStyle.POP) text.uppercase() else text
        val layout = StaticLayout.Builder.obtain(shown, 0, shown.length, paint, maxWidthPx)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, 1.05f)
            .build()
        var textWidth = 0f
        for (i in 0 until layout.lineCount) textWidth = maxOf(textWidth, layout.getLineWidth(i))
        val pad = sizePx * 0.42f
        val w = ceil(textWidth + pad * 2).toInt().coerceAtLeast(2)
        val h = ceil(layout.height + pad * 2).toInt().coerceAtLeast(2)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (style == CaptionStyle.BOLD_BOX) {
            val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(190, 0, 0, 0) }
            canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), sizePx * 0.18f, sizePx * 0.18f, box)
        }
        canvas.translate(pad - (maxWidthPx - textWidth) / 2f, pad)
        if (style == CaptionStyle.OUTLINE || style == CaptionStyle.POP) {
            val fill = paint.color
            paint.style = Paint.Style.STROKE
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeWidth = sizePx * 0.14f
            paint.color = Color.BLACK
            layout.draw(canvas)
            paint.style = Paint.Style.FILL
            paint.color = fill
        }
        layout.draw(canvas)
        return bitmap
    }

    val blank: Bitmap by lazy { Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888) }
}

@UnstableApi
class CaptionOverlay(
    private val captions: List<OutCaption>,
    private val style: CaptionStyle,
    /** 0 = top of the frame, 1 = bottom. */
    private val y: Float,
) : BitmapOverlay() {
    private var size = Size(1080, 1920)
    private var lastIndex = -2
    private var lastBitmap = TextArt.blank
    private val settings by lazy {
        StaticOverlaySettings.Builder().setBackgroundFrameAnchor(0f, 1f - 2f * y.coerceIn(0.05f, 0.95f)).build()
    }

    override fun configure(videoSize: Size) {
        if (videoSize != size) { size = videoSize; lastIndex = -2 }
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val index = indexAt(presentationTimeUs / 1000)
        if (index != lastIndex) {
            lastIndex = index
            lastBitmap = if (index < 0) TextArt.blank else {
                val short = min(size.width, size.height).toFloat()
                TextArt.render(captions[index].text, style, short * 0.062f, (size.width * 0.84f).toInt())
            }
        }
        return lastBitmap
    }

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings = settings

    private fun indexAt(ms: Long): Int {
        var lo = 0
        var hi = captions.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = captions[mid]
            when {
                ms < c.startMs -> hi = mid - 1
                ms >= c.endMs -> lo = mid + 1
                else -> return mid
            }
        }
        return -1
    }
}

/** A big title over the opening seconds, fading in and out. */
@UnstableApi
class TitleOverlay(private val text: String, private val seconds: Float) : BitmapOverlay() {
    private var size = Size(1080, 1920)
    private var bitmap: Bitmap? = null
    private val endUs = (seconds * 1_000_000).toLong()

    override fun configure(videoSize: Size) {
        if (videoSize != size || bitmap == null) {
            size = videoSize
            bitmap = TextArt.render(text, CaptionStyle.OUTLINE, min(size.width, size.height) * 0.105f, (size.width * 0.86f).toInt())
        }
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        if (presentationTimeUs >= endUs) return TextArt.blank
        return bitmap ?: TextArt.render(text, CaptionStyle.OUTLINE, min(size.width, size.height) * 0.105f, (size.width * 0.86f).toInt()).also { bitmap = it }
    }

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
        val t = presentationTimeUs / 1_000_000f
        val alpha = min(1f, min(t / 0.3f, (seconds - t) / 0.4f)).coerceIn(0f, 1f)
        return StaticOverlaySettings.Builder().setBackgroundFrameAnchor(0f, 0.2f).setAlphaScale(alpha).build()
    }
}

/** Dips to black around each cut, for the softer templates. */
@UnstableApi
class DipOverlay(private val cutsMs: List<Long>, private val halfMs: Long = 220) : BitmapOverlay() {
    private val black: Bitmap by lazy { Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) } }
    private var size = Size(1080, 1920)

    override fun configure(videoSize: Size) { size = videoSize }

    override fun getBitmap(presentationTimeUs: Long): Bitmap = black

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
        val ms = presentationTimeUs / 1000
        val nearest = cutsMs.minByOrNull { kotlin.math.abs(it - ms) }
        val d = if (nearest == null) Long.MAX_VALUE else kotlin.math.abs(nearest - ms)
        val alpha = if (d >= halfMs) 0f else 1f - d.toFloat() / halfMs
        return StaticOverlaySettings.Builder()
            .setScale(size.width / 16f, size.height / 16f)
            .setAlphaScale(alpha)
            .build()
    }
}

/** Big section numbers (3, 2, 1) for the countdown template. */
@UnstableApi
class CountdownOverlay(private val startsMs: List<Long>) : BitmapOverlay() {
    private var size = Size(1080, 1920)
    private val cache = HashMap<Int, Bitmap>()

    override fun configure(videoSize: Size) { if (videoSize != size) { size = videoSize; cache.clear() } }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val ms = presentationTimeUs / 1000
        val i = startsMs.indexOfLast { it <= ms }
        if (i < 0 || ms - startsMs[i] > 1500) return TextArt.blank
        val n = startsMs.size - i
        return cache.getOrPut(n) {
            TextArt.render("#$n", CaptionStyle.POP, min(size.width, size.height) * 0.2f, size.width)
        }
    }

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings =
        StaticOverlaySettings.Builder().setBackgroundFrameAnchor(0f, 0.45f).build()
}
