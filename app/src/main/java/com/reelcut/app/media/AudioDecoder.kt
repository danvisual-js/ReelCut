package com.reelcut.app.media

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.coroutines.cancellation.CancellationException

/**
 * Decodes the first audio track of a file to mono floats in [-1, 1], streaming
 * chunks to [onChunk] so even hour-long files never sit in memory at once.
 */
object AudioDecoder {

    /** @return the sample rate, or 0 if the file has no audio track. */
    fun decode(
        context: Context,
        uri: Uri,
        isCancelled: () -> Boolean,
        onChunk: (samples: FloatArray, count: Int, sampleRate: Int) -> Unit,
    ): Int {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)
        try {
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return 0
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()

            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var floatPcm = false
            var mono = FloatArray(8192)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            try {
                while (!outputDone) {
                    if (isCancelled()) throw CancellationException()
                    if (!inputDone) {
                        val inIndex = codec.dequeueInputBuffer(10_000)
                        if (inIndex >= 0) {
                            val buffer = codec.getInputBuffer(inIndex)!!
                            val size = extractor.readSampleData(buffer, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIndex >= 0 -> {
                            if (info.size > 0) {
                                val out = codec.getOutputBuffer(outIndex)!!
                                out.position(info.offset)
                                out.limit(info.offset + info.size)
                                out.order(ByteOrder.nativeOrder())
                                val bytesPerSample = if (floatPcm) 4 else 2
                                val frames = info.size / (bytesPerSample * channels)
                                if (mono.size < frames) mono = FloatArray(frames)
                                if (floatPcm) {
                                    val fb = out.asFloatBuffer()
                                    for (f in 0 until frames) {
                                        var sum = 0f
                                        for (c in 0 until channels) sum += fb.get()
                                        mono[f] = sum / channels
                                    }
                                } else {
                                    val sb = out.asShortBuffer()
                                    for (f in 0 until frames) {
                                        var sum = 0f
                                        for (c in 0 until channels) sum += sb.get()
                                        mono[f] = sum / (channels * 32768f)
                                    }
                                }
                                onChunk(mono, frames, rate)
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = codec.outputFormat
                            channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        }
                    }
                }
            } finally {
                codec.stop()
                codec.release()
            }
            return rate
        } finally {
            extractor.release()
        }
    }
}

/** Streaming linear resampler, used to feed Whisper 16 kHz audio. */
class Resampler(inRate: Int, private val outRate: Int) {
    private val step = inRate.toDouble() / outRate
    private var pos = 0.0
    private var prev = 0f

    fun process(input: FloatArray, count: Int, out: FloatList) {
        if (count == 0) return
        while (pos < count - 1) {
            val i = Math.floor(pos).toInt()
            val frac = (pos - i).toFloat()
            val a = if (i < 0) prev else input[i]
            val b = input[i + 1]
            out.add(a + (b - a) * frac)
            pos += step
        }
        pos -= count
        prev = input[count - 1]
    }
}

/** A growable float array without boxing. */
class FloatList(initial: Int = 1 shl 16) {
    var data = FloatArray(initial)
        private set
    var size = 0
        private set

    fun add(v: Float) {
        if (size == data.size) data = data.copyOf(data.size * 2)
        data[size++] = v
    }

    fun toArray(): FloatArray = data.copyOf(size)
}
