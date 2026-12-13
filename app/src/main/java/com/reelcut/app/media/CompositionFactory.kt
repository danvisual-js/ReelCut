package com.reelcut.app.media

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.GainProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import com.reelcut.app.model.Plan
import com.reelcut.app.model.Project
import com.reelcut.app.model.Span
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Builds one Media3 Composition from the project. The preview player and the
 * exporter use the same builder, so what you see is exactly what renders.
 */
@UnstableApi
object CompositionFactory {

    data class Output(val composition: Composition, val width: Int, val height: Int)

    /** Output size for the project's shape with the given short side. */
    fun size(project: Project, shortSide: Int): Pair<Int, Int> {
        val a = project.aspect
        val scale = shortSide.toFloat() / min(a.w, a.h)
        fun even(v: Float) = (v.roundToInt() / 2) * 2
        return even(a.w * scale) to even(a.h * scale)
    }

    fun build(
        project: Project,
        plan: Plan,
        shortSide: Int,
        fps: Int? = null,
        burnCaptions: Boolean = true,
    ): Output {
        require(plan.pieces.isNotEmpty()) { "Add a video first" }
        val (w, h) = size(project, shortSide)
        val crop = Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
        val fitP = Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_SCALE_TO_FIT)
        val voiceGain = project.voiceVolume
        val grade = Look.effects(project.grade)
        val zoomCuts = plan.cuts.filter { it.transition == com.reelcut.app.model.Transition.ZOOM }.associateBy { it.outMs }

        val videoItems = plan.pieces.map { p ->
            val asset = project.asset(p.assetId)!!
            val mediaItem = MediaItem.Builder()
                .setUri(Uri.parse(asset.uri))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(p.srcStartMs)
                        .setEndPositionMs(p.srcEndMs)
                        .build()
                )
                .build()
            val video = ArrayList<Effect>()
            if (fps != null) video += FrameDropEffect.createDefaultFrameDropEffect(fps.toFloat())
            video += grade
            val zoomIn = if (p.clipStart) zoomCuts[p.outStartMs]?.durationMs ?: 0 else 0
            if (p.zoom != 1f || p.panX != 0f || p.panY != 0f || zoomIn > 0) {
                val (hx, hy) = Look.hidden(asset.width, asset.height, w, h, p.fit, p.zoom)
                video += FrameTransform(p.zoom, p.panX, p.panY, hx, hy, zoomIn, p.speed)
            }
            video += if (p.fit) fitP else crop
            val builder = EditedMediaItem.Builder(mediaItem)
                .setEffects(Effects(listOf(gain(voiceGain * p.volume), stereo()), video))
            if (p.speed != 1f) builder.setSpeed(ConstantSpeed(p.speed))
            builder.build()
        }
        val sequences = ArrayList<EditedMediaItemSequence>()
        sequences += EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO))
            .addItems(videoItems)
            .build()

        musicSequence(project, plan)?.let { sequences += it }

        val overlays = ArrayList<TextureOverlay>()
        if (plan.cuts.any { it.transition == com.reelcut.app.model.Transition.DIP || it.transition == com.reelcut.app.model.Transition.FLASH }) {
            overlays += TransitionOverlay(plan.cuts)
        }
        if (project.letterbox) overlays += LetterboxOverlay()
        if (project.titleText.isNotBlank()) overlays += TitleOverlay(project.titleText.trim(), project.titleSeconds)
        if (project.captionsOn && burnCaptions && plan.captions.isNotEmpty()) {
            overlays += CaptionOverlay(plan.captions, project.captionStyle, project.captionY)
        }
        val compositionEffects = if (overlays.isEmpty()) Effects.EMPTY
        else Effects(emptyList(), listOf<Effect>(OverlayEffect(overlays)))

        val composition = Composition.Builder(sequences)
            .setEffects(compositionEffects)
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()
        return Output(composition, w, h)
    }

    /**
     * The song as back-to-back copies covering the video, each with its own gain
     * envelope (volume, fades, and dipping under speech) in output time.
     */
    private fun musicSequence(project: Project, plan: Plan): EditedMediaItemSequence? {
        val music = project.music ?: return null
        if (music.uri.isEmpty() || music.durationMs <= 0 || plan.durationMs <= 0) return null
        val envelope = MusicEnvelope.build(project, plan)
        val items = ArrayList<EditedMediaItem>()
        var out = 0L
        var songStart = project.songStartMs.coerceIn(0, max(0, music.durationMs - 1000))
        while (out < plan.durationMs) {
            val available = music.durationMs - songStart
            val length = min(available, plan.durationMs - out)
            if (length < 200) break
            val item = MediaItem.Builder()
                .setUri(Uri.parse(music.uri))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(songStart)
                        .setEndPositionMs(songStart + length)
                        .build()
                )
                .build()
            items += EditedMediaItem.Builder(item)
                .setRemoveVideo(true)
                .setEffects(Effects(listOf(GainProcessor(envelope.from(out)), stereo()), emptyList()))
                .build()
            out += length
            songStart = 0
        }
        if (items.isEmpty()) return null
        return EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO)).addItems(items).build()
    }

    private fun gain(value: Float): AudioProcessor {
        val v = value.coerceIn(0f, 1f)
        return GainProcessor(object : GainProcessor.GainProvider {
            override fun getGainFactorAtSamplePosition(samplePosition: Long, sampleRate: Int) = v
            override fun isUnityUntil(samplePosition: Long, sampleRate: Int): Long =
                if (v == 1f) C.TIME_END_OF_SOURCE else C.TIME_UNSET
        })
    }

    private fun stereo(): AudioProcessor = ChannelMixingAudioProcessor().apply {
        putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(1, 2))
        putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(2, 2))
        putChannelMixingMatrix(ChannelMixingMatrix.createForConstantPower(6, 2))
    }

    private class ConstantSpeed(private val speed: Float) : SpeedProvider {
        override fun getSpeed(timeUs: Long) = speed
        override fun getNextSpeedChangeTimeUs(timeUs: Long) = C.TIME_UNSET
    }
}

/** Music gain over the output timeline, precomputed every 10 ms so lookups are instant. */
@UnstableApi
class MusicEnvelope private constructor(private val gains: FloatArray) {

    /** Gain at an output time, for the live preview. */
    fun gainAt(outMs: Long): Float {
        val i = (outMs / 10).toInt()
        return if (i in gains.indices) gains[i] else 0f
    }

    fun from(outStartMs: Long): GainProcessor.GainProvider = object : GainProcessor.GainProvider {
        override fun getGainFactorAtSamplePosition(samplePosition: Long, sampleRate: Int): Float {
            val ms = outStartMs + samplePosition * 1000 / sampleRate
            val i = (ms / 10).toInt()
            return if (i in gains.indices) gains[i] else 0f
        }

        override fun isUnityUntil(samplePosition: Long, sampleRate: Int): Long = C.TIME_UNSET
    }

    companion object {
        fun build(project: Project, plan: Plan): MusicEnvelope {
            val n = (plan.durationMs / 10 + 2).toInt()
            val base = project.musicVolume.coerceIn(0f, 1f)
            val g = FloatArray(n) { base }
            if (project.duck && plan.speech.isNotEmpty()) {
                val ducked = base * 0.35f
                for (s in plan.speech) ramp(g, s, base, ducked)
            }
            if (project.fadeIn) for (i in 0 until min(n, 150)) g[i] *= i / 150f
            if (project.fadeOut) for (k in 0 until min(n, 250)) g[n - 1 - k] *= k / 250f
            return MusicEnvelope(g)
        }

        /** Lowers the gain inside a speech span with short ramps so it doesn't pump. */
        private fun ramp(g: FloatArray, s: Span, high: Float, low: Float) {
            val rampSteps = 25 // 250 ms
            val a = (s.startMs / 10).toInt()
            val b = (s.endMs / 10).toInt()
            for (i in (a - rampSteps).coerceAtLeast(0) until (b + rampSteps).coerceAtMost(g.size)) {
                val t = when {
                    i < a -> (i - (a - rampSteps)).toFloat() / rampSteps
                    i > b -> 1f - (i - b).toFloat() / rampSteps
                    else -> 1f
                }
                val v = high + (low - high) * t
                if (v < g[i]) g[i] = v
            }
        }
    }
}
