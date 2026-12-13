package com.reelcut.app.captions

import android.content.Context
import android.net.Uri
import com.reelcut.app.model.Words
import com.reelcut.app.media.AudioDecoder
import com.reelcut.app.media.FloatList
import com.reelcut.app.media.Resampler
import com.reelcut.app.media.LowPass
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** JNI bindings for app/src/main/cpp/whisper_jni.c. */
object WhisperNative {
    init {
        System.loadLibrary("reelcut_whisper")
    }

    @JvmStatic external fun initContext(modelPath: String): Long
    @JvmStatic external fun freeContext(ptr: Long)
    @JvmStatic external fun transcribe(
        ptr: Long, samples: FloatArray, threads: Int, language: String, maxChars: Int,
    ): ByteArray?
    @JvmStatic external fun progress(): Int
    @JvmStatic external fun cancel()
}

/** Speech model choice: speed against accuracy. */
enum class CaptionQuality(val label: String, val file: String, val minBytes: Long, val sizeLabel: String, val secondsPerMinute: Int) {
    FAST("Fast", "ggml-base-q5_1.bin", 50L shl 20, "57 MB", 8),
    ACCURATE("Accurate", "ggml-small-q5_1.bin", 150L shl 20, "190 MB", 25),
}

/**
 * On-device speech-to-text with Whisper. A model is downloaded once, on first
 * use; after that captions work offline and audio never leaves the phone.
 */
object Transcriber {
    private const val BASE_URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"

    fun modelFile(context: Context, q: CaptionQuality) = File(File(context.filesDir, "models"), q.file)

    fun isModelReady(context: Context, q: CaptionQuality) = modelFile(context, q).length() >= q.minBytes

    /** Downloads the model if needed, reporting progress 0..1. */
    fun ensureModel(context: Context, q: CaptionQuality, isCancelled: () -> Boolean, onProgress: (Float) -> Unit) {
        if (isModelReady(context, q)) return
        val target = modelFile(context, q)
        target.parentFile?.mkdirs()
        val partial = File(target.path + ".part")
        var url = URL(BASE_URL + q.file)
        var connection: HttpURLConnection
        var redirects = 0
        // Hugging Face redirects to a CDN; follow it (and any https→https hops) by hand.
        while (true) {
            connection = url.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            val code = connection.responseCode
            if (code in 300..399 && redirects++ < 5) {
                url = URL(url, connection.getHeaderField("Location"))
                connection.disconnect()
                continue
            }
            if (code != 200) throw IOException("Caption model download failed (HTTP $code)")
            break
        }
        val total = connection.contentLengthLong
        connection.inputStream.use { input ->
            partial.outputStream().use { output ->
                val buffer = ByteArray(256 * 1024)
                var done = 0L
                while (true) {
                    if (isCancelled()) throw kotlin.coroutines.cancellation.CancellationException()
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    done += n
                    if (total > 0) onProgress(done.toFloat() / total)
                }
            }
        }
        if (partial.length() < q.minBytes) {
            partial.delete()
            throw IOException("Caption model download was incomplete")
        }
        partial.renameTo(target)
    }

    /** Decodes part of a video's audio to clean 16 kHz mono, the format Whisper expects. */
    fun loadAudio(context: Context, uri: Uri, startMs: Long, endMs: Long, out: FloatList, isCancelled: () -> Boolean) {
        var filter: LowPass? = null
        var resampler: Resampler? = null
        AudioDecoder.decode(context, uri, isCancelled, startMs * 1000, endMs * 1000) { samples, count, rate ->
            val f = filter ?: LowPass(rate).also { filter = it }
            val r = resampler ?: Resampler(rate, 16_000).also { resampler = it }
            r.process(f.process(samples, count), count, out)
        }
    }

    fun transcribe(context: Context, q: CaptionQuality, audio16k: FloatArray, language: String): List<Words> {
        if (audio16k.size < 8_000) return emptyList()
        val ctx = WhisperNative.initContext(modelFile(context, q).absolutePath)
        if (ctx == 0L) {
            modelFile(context, q).delete() // likely corrupt; re-download next time
            throw IOException("Couldn't load the caption model. Try again to re-download it.")
        }
        try {
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            val raw = WhisperNative.transcribe(ctx, audio16k, threads, language, 32)
                ?: throw IOException("Transcription stopped")
            return parse(String(raw, Charsets.UTF_8))
        } finally {
            WhisperNative.freeContext(ctx)
        }
    }

    private val noise = Regex("""^[\[(*♪].*[\])*♪]$""")

    private fun parse(text: String): List<Words> {
        val list = text.lineSequence().mapNotNull { line ->
            val parts = line.split('\t', limit = 3)
            if (parts.size < 3) return@mapNotNull null
            val words = parts[2].trim()
            if (words.isEmpty() || noise.matches(words)) return@mapNotNull null
            Words(parts[0].toLong(), parts[1].toLong(), words)
        }.toMutableList()
        // Make sure captions never overlap and each stays up long enough to read.
        for (i in list.indices) {
            val c = list[i]
            val nextStart = list.getOrNull(i + 1)?.startMs ?: Long.MAX_VALUE
            val end = maxOf(c.endMs, c.startMs + 600).coerceAtMost(nextStart)
            list[i] = c.copy(endMs = end)
        }
        return list.filter { it.endMs > it.startMs }
    }
}
