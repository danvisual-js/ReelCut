package com.reelcut.app.media

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.google.common.collect.ImmutableList
import com.reelcut.app.Caption
import com.reelcut.app.CaptionStyle
import com.reelcut.app.Clip
import com.reelcut.app.OutputFormat
import com.reelcut.app.Range
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Two passes, both on the phone's hardware encoder:
 *  1. cut + merge + reframe every clip into one video;
 *  2. add captions, the title and music on top of that single file.
 * Splitting it this way keeps caption timing exact: in pass 2 the video's
 * clock is simply the final timeline.
 */
@UnstableApi
object Renderer {

    /** Output size for a format; "Original" follows the first clip, capped at 1080p. */
    fun outputSize(format: OutputFormat, first: Clip): Pair<Int, Int> {
        if (format != OutputFormat.ORIGINAL) return format.width to format.height
        val scale = minOf(1f, 1920f / max(first.width, first.height))
        fun even(v: Float) = (v.roundToInt() / 2) * 2
        return even(first.width * scale) to even(first.height * scale)
    }

    suspend fun cutAndMerge(
        context: Context,
        clips: List<Clip>,
        keeps: List<List<Range>>,
        format: OutputFormat,
        out: File,
        onProgress: (Float) -> Unit,
    ) {
        val (w, h) = outputSize(format, clips.first())
        val layout = if (format == OutputFormat.ORIGINAL) Presentation.LAYOUT_SCALE_TO_FIT
        else Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
        val presentation = Presentation.createForWidthAndHeight(w, h, layout)

        val items = ArrayList<EditedMediaItem>()
        clips.forEachIndexed { i, clip ->
            for (range in keeps[i]) {
                val mediaItem = MediaItem.Builder()
                    .setUri(clip.uri)
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(range.startMs)
                            .setEndPositionMs(range.endMs)
                            .build()
                    )
                    .build()
                items += EditedMediaItem.Builder(mediaItem)
                    .setEffects(Effects(listOf(stereo(1f)), listOf(presentation)))
                    .build()
            }
        }
        val composition = Composition.Builder(EditedMediaItemSequence(items))
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .experimentalSetForceAudioTrack(true)
            .build()
        // High bitrate: this is an intermediate file that gets encoded once more.
        export(context, composition, out, bitrateFor(w, h) * 2, onProgress)
    }

    suspend fun finish(
        context: Context,
        input: File,
        width: Int,
        height: Int,
        captions: List<Caption>,
        captionStyle: CaptionStyle,
        title: String,
        titleSeconds: Float,
        music: Uri?,
        musicVolume: Float,
        originalVolume: Float,
        out: File,
        onProgress: (Float) -> Unit,
    ) {
        val overlays = ArrayList<TextureOverlay>()
        if (title.isNotBlank()) overlays += TitleOverlay(title.trim(), titleSeconds, width, height)
        if (captions.isNotEmpty()) overlays += CaptionOverlay(captions, captionStyle, width, height)
        val videoEffects = if (overlays.isEmpty()) emptyList()
        else listOf(OverlayEffect(ImmutableList.copyOf(overlays)))

        val main = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(input)))
            .setEffects(Effects(listOf(stereo(originalVolume)), videoEffects))
            .build()
        val sequences = ArrayList<EditedMediaItemSequence>()
        sequences += EditedMediaItemSequence(listOf(main))
        if (music != null) {
            val track = EditedMediaItem.Builder(MediaItem.fromUri(music))
                .setRemoveVideo(true)
                .setEffects(Effects(listOf(stereo(musicVolume)), emptyList()))
                .build()
            // Looping: short songs repeat until the video ends.
            sequences += EditedMediaItemSequence(listOf(track), /* isLooping= */ true)
        }
        val composition = Composition.Builder(sequences)
            .experimentalSetForceAudioTrack(true)
            .build()
        export(context, composition, out, bitrateFor(width, height), onProgress)
    }

    /** Converts any mono/stereo input to stereo at the given volume, so tracks can be mixed. */
    private fun stereo(volume: Float): AudioProcessor = ChannelMixingAudioProcessor().apply {
        putChannelMixingMatrix(ChannelMixingMatrix.create(1, 2).scaleBy(volume))
        putChannelMixingMatrix(ChannelMixingMatrix.create(2, 2).scaleBy(volume))
    }

    /** About 12 Mbps at 1080×1920, which is what Instagram and TikTok re-encode from comfortably. */
    private fun bitrateFor(w: Int, h: Int): Int = (w.toLong() * h * 6).toInt().coerceIn(4_000_000, 20_000_000)

    private suspend fun export(
        context: Context,
        composition: Composition,
        out: File,
        bitrate: Int,
        onProgress: (Float) -> Unit,
    ): ExportResult = withContext(Dispatchers.Main) {
        out.delete()
        suspendCancellableCoroutine { cont ->
            val handler = Handler(Looper.getMainLooper())
            val holder = ProgressHolder()
            lateinit var poll: Runnable

            val transformer = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(
                    DefaultEncoderFactory.Builder(context)
                        .setRequestedVideoEncoderSettings(
                            VideoEncoderSettings.Builder().setBitrate(bitrate).build()
                        )
                        .setEnableFallback(true)
                        .build()
                )
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        handler.removeCallbacks(poll)
                        if (cont.isActive) cont.resume(exportResult)
                    }

                    override fun onError(
                        composition: Composition, exportResult: ExportResult, exportException: ExportException,
                    ) {
                        handler.removeCallbacks(poll)
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                })
                .build()

            poll = Runnable {
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress(holder.progress / 100f)
                }
                handler.postDelayed(poll, 300)
            }
            transformer.start(composition, out.absolutePath)
            handler.post(poll)
            cont.invokeOnCancellation {
                handler.post {
                    handler.removeCallbacks(poll)
                    transformer.cancel()
                }
            }
        }
    }
}
