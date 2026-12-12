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
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.StaticOverlaySettings
import com.reelcut.app.Caption
import com.reelcut.app.CaptionStyle
import kotlin.math.ceil
import kotlin.math.min

/** Draws text the way captions and titles look on social video. */
private object TextArt {
    fun render(text: String, style: CaptionStyle, textSizePx: Float, maxWidthPx: Int): Bitmap {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = textSizePx
            color = if (style == CaptionStyle.HIGHLIGHT) Color.rgb(255, 225, 77) else Color.WHITE
        }
        val shown = if (style == CaptionStyle.HIGHLIGHT) text.uppercase() else text
        val layout = StaticLayout.Builder.obtain(shown, 0, shown.length, paint, maxWidthPx)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, 1.05f)
            .build()
        var textWidth = 0f
        for (i in 0 until layout.lineCount) textWidth = maxOf(textWidth, layout.getLineWidth(i))

        val pad = textSizePx * 0.45f
        val w = ceil(textWidth + pad * 2).toInt().coerceAtLeast(2)
        val h = ceil(layout.height + pad * 2).toInt().coerceAtLeast(2)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        if (style == CaptionStyle.BOLD_BOX) {
            val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(185, 0, 0, 0) }
            canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), textSizePx * 0.3f, textSizePx * 0.3f, box)
        }
        // The layout is centred within maxWidthPx; shift it so it is centred in our tighter bitmap.
        canvas.translate(pad - (maxWidthPx - textWidth) / 2f, pad)
        if (style != CaptionStyle.BOLD_BOX) {
            val fill = paint.color
            paint.style = Paint.Style.STROKE
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeWidth = textSizePx * 0.14f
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

/** Shows the caption whose time range covers the current frame. */
@UnstableApi
class CaptionOverlay(
    private val captions: List<Caption>,
    private val style: CaptionStyle,
    private val videoWidth: Int,
    private val videoHeight: Int,
) : BitmapOverlay() {
    private var lastIndex = -2
    private var lastBitmap: Bitmap = TextArt.blank
    private val settings = StaticOverlaySettings.Builder()
        // Lower third, but clear of the buttons Reels/TikTok draw at the very bottom.
        .setBackgroundFrameAnchor(0f, if (videoHeight > videoWidth) -0.42f else -0.7f)
        .build()

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val index = indexAt(presentationTimeUs / 1000)
        if (index != lastIndex) {
            lastIndex = index
            lastBitmap = if (index < 0) TextArt.blank else {
                val short = min(videoWidth, videoHeight).toFloat()
                TextArt.render(captions[index].text, style, short * 0.062f, (videoWidth * 0.84f).toInt())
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
class TitleOverlay(
    text: String,
    private val seconds: Float,
    videoWidth: Int,
    videoHeight: Int,
) : BitmapOverlay() {
    private val bitmap = TextArt.render(
        text, CaptionStyle.OUTLINE, min(videoWidth, videoHeight) * 0.11f, (videoWidth * 0.86f).toInt(),
    )
    private val endUs = (seconds * 1_000_000).toLong()

    override fun getBitmap(presentationTimeUs: Long): Bitmap =
        if (presentationTimeUs < endUs) bitmap else TextArt.blank

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
        val t = presentationTimeUs / 1_000_000f
        val alpha = min(1f, min(t / 0.3f, (seconds - t) / 0.4f)).coerceIn(0f, 1f)
        return StaticOverlaySettings.Builder()
            .setBackgroundFrameAnchor(0f, 0.15f)
            .setAlphaScale(alpha)
            .build()
    }
}
