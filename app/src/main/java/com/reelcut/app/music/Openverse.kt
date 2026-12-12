package com.reelcut.app.music

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.coroutines.cancellation.CancellationException

data class FreeTrack(
    val id: String,
    val title: String,
    val creator: String,
    val license: String,
    val durationMs: Long,
    val url: String,
    val attribution: String,
    val source: String,
)

/**
 * Free music from Openverse: Creative Commons and public-domain audio from
 * Jamendo, Freesound, ccMixter and others, filtered to licenses that allow
 * use in videos you post (commercial use and modification allowed).
 */
object Openverse {
    private const val API = "https://api.openverse.org/v1/audio/"

    suspend fun search(query: String, page: Int = 1): List<FreeTrack> = withContext(Dispatchers.IO) {
        val url = API + "?q=" + URLEncoder.encode(query.ifBlank { "background music" }, "UTF-8") +
            "&license_type=commercial,modification&category=music&page_size=20&page=$page&mature=false"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", "ReelCut/2.0 (Android; personal video editor)")
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        try {
            val code = conn.responseCode
            if (code == 429) throw IOException("The free music library is busy. Try again in a minute.")
            if (code != 200) throw IOException("Couldn't search free music (HTTP $code)")
            val results = JSONObject(conn.inputStream.bufferedReader().readText()).optJSONArray("results")
            (0 until (results?.length() ?: 0)).mapNotNull { i ->
                val r = results!!.getJSONObject(i)
                val file = r.optString("url")
                if (file.isEmpty()) return@mapNotNull null
                val license = r.optString("license").uppercase().let { l ->
                    if (l == "PDM" || l == "CC0") l else "CC ${l} ${r.optString("license_version")}".trim()
                }
                FreeTrack(
                    id = r.optString("id"),
                    title = r.optString("title").ifBlank { "Untitled" },
                    creator = r.optString("creator").ifBlank { "Unknown artist" },
                    license = license,
                    durationMs = r.optLong("duration", 0),
                    url = file,
                    attribution = r.optString("attribution"),
                    source = r.optString("source"),
                )
            }.filter { it.durationMs == 0L || it.durationMs >= 20_000 }
        } finally {
            conn.disconnect()
        }
    }

    suspend fun download(track: FreeTrack, dir: File, isCancelled: () -> Boolean = { false }): File = withContext(Dispatchers.IO) {
        val ext = track.url.substringAfterLast('.', "mp3").take(4).lowercase().let { if (it in setOf("mp3", "ogg", "wav", "m4a", "flac")) it else "mp3" }
        val target = File(dir, "ov_${track.id}.$ext")
        if (target.length() > 10_000) return@withContext target
        var url = URL(track.url)
        var hops = 0
        while (true) {
            val conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "ReelCut/2.0 (Android)")
            val code = conn.responseCode
            if (code in 300..399 && hops++ < 6) { url = URL(url, conn.getHeaderField("Location")); conn.disconnect(); continue }
            if (code != 200) throw IOException("Couldn't download that song (HTTP $code)")
            val tmp = File(target.path + ".part")
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        if (isCancelled()) throw CancellationException()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            conn.disconnect()
            tmp.renameTo(target)
            return@withContext target
        }
        @Suppress("UNREACHABLE_CODE")
        target
    }
}
