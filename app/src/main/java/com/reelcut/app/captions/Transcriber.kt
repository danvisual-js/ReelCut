package com.reelcut.app.captions

import android.content.Context
import android.net.Uri
import com.reelcut.app.Caption
import com.reelcut.app.media.AudioDecoder
import com.reelcut.app.media.FloatList
import com.reelcut.app.media.Resampler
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

/**
 * On-device speech-to-text with Whisper. The model (~57 MB) is downloaded once,
 * on first use; after that captions work offline and audio never leaves the phone.
 */
object Transcriber {
    private const val MODEL_NAME = "ggml-base-q5_1.bin"
    private const val MODEL_URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$MODEL_NAME"
    private const val MIN_MODEL_BYTES = 50L * 1024 * 1024
    private const val MAX_SECONDS = 45 * 60

    fun modelFile(context: Context) = File(File(context.filesDir, "models"), MODEL_NAME)

    fun isModelReady(context: Context) = modelFile(context).length() >= MIN_MODEL_BYTES

    /** Downloads the model if needed, reporting progress 0..1. */
    fun ensureModel(context: Context, isCancelled: () -> Boolean, onProgress: (Float) -> Unit) {
        if (isModelReady(context)) return
        val target = modelFile(context)
        target.parentFile?.mkdirs()
        val partial = File(target.path + ".part")
        var url = URL(MODEL_URL)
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
        if (partial.length() < MIN_MODEL_BYTES) {
            partial.delete()
            throw IOException("Caption model download was incomplete")
        }
        partial.renameTo(target)
    }

    /** Decodes the video's audio to 16 kHz mono, the only format Whisper accepts. */
    fun loadAudio(context: Context, uri: Uri, isCancelled: () -> Boolean): FloatArray {
        val out = FloatList(1 shl 20)
        var resampler: Resampler? = null
        AudioDecoder.decode(context, uri, isCancelled) { samples, count, rate ->
            if (out.size >= MAX_SECONDS * 16_000) return@decode
            val r = resampler ?: Resampler(rate, 16_000).also { resampler = it }
            r.process(samples, count, out)
        }
        return out.toArray()
    }

    fun transcribe(context: Context, audio16k: FloatArray, language: String): List<Caption> {
        if (audio16k.size < 16_000) return emptyList()
        val ctx = WhisperNative.initContext(modelFile(context).absolutePath)
        if (ctx == 0L) {
            modelFile(context).delete() // likely corrupt; re-download next time
            throw IOException("Couldn't load the caption model. Try again to re-download it.")
        }
        try {
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            val raw = WhisperNative.transcribe(ctx, audio16k, threads, language, 28)
                ?: throw IOException("Transcription stopped")
            return parse(String(raw, Charsets.UTF_8))
        } finally {
            WhisperNative.freeContext(ctx)
        }
    }

    private val noise = Regex("""^[\[(*♪].*[\])*♪]$""")

    private fun parse(text: String): List<Caption> {
        val list = text.lineSequence().mapNotNull { line ->
            val parts = line.split('\t', limit = 3)
            if (parts.size < 3) return@mapNotNull null
            val words = parts[2].trim()
            if (words.isEmpty() || noise.matches(words)) return@mapNotNull null
            Caption(parts[0].toLong(), parts[1].toLong(), words)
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
