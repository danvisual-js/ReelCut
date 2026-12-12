package com.reelcut.app.media

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import kotlin.coroutines.cancellation.CancellationException

/**
 * Brings cloud videos onto the phone before editing.
 *
 * Google Drive, Dropbox, OneDrive and other storage apps appear in Android's
 * file picker, but their files stream over the network and seek slowly, which
 * makes cutting a 3 GB video crawl or fail. So anything that isn't already on
 * the phone is copied into the app's storage first, once, with progress.
 */
object Importer {

    private val localAuthorities = setOf(
        "media",
        "com.android.providers.media.documents",
        "com.android.externalstorage.documents",
        "com.android.providers.downloads.documents",
    )

    fun importDir(context: Context) = File(context.filesDir, "imports").apply { mkdirs() }

    fun isLocal(uri: Uri): Boolean =
        uri.scheme == "file" || uri.authority in localAuthorities ||
            uri.authority?.startsWith("com.google.android.providers.media") == true ||
            uri.authority == "com.android.providers.media.photopicker"

    /** Copies a cloud document (Drive, Dropbox…) into app storage. */
    fun copyToPhone(
        context: Context, uri: Uri, isCancelled: () -> Boolean, onProgress: (Float) -> Unit,
    ): File {
        val (name, size) = nameAndSize(context, uri)
        ensureSpace(context, size)
        val target = uniqueFile(context, name)
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Couldn't open \"$name\" from the cloud app")
        copy(input, target, size, isCancelled, onProgress)
        return target
    }

    /**
     * Downloads a video from a web link. Google Drive share links are converted
     * to direct downloads; the file must be shared as "Anyone with the link".
     */
    fun download(
        context: Context, link: String, isCancelled: () -> Boolean, onProgress: (Float) -> Unit,
    ): File {
        var url = URL(directLink(link.trim()))
        var connection: HttpURLConnection
        var hops = 0
        while (true) {
            connection = url.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("User-Agent", "ReelCut/1.0 (Android)")
            val code = connection.responseCode
            if (code in 300..399 && hops++ < 8) {
                url = URL(url, connection.getHeaderField("Location"))
                connection.disconnect()
                continue
            }
            if (code == 401 || code == 403 || code == 404) {
                throw IOException("That link isn't publicly downloadable (HTTP $code). In Google Drive, set sharing to \"Anyone with the link\".")
            }
            if (code != 200) throw IOException("Download failed (HTTP $code)")
            break
        }
        val type = connection.contentType ?: ""
        if (type.startsWith("text/html")) {
            connection.disconnect()
            throw IOException("That link opens a web page, not a video file. For Google Drive, set sharing to \"Anyone with the link\". For other services, use their direct-download link.")
        }
        val size = connection.contentLengthLong
        ensureSpace(context, size)
        val name = fileNameFrom(connection.getHeaderField("Content-Disposition"))
            ?: url.path.substringAfterLast('/').takeIf { it.contains('.') }?.let { URLDecoder.decode(it, "UTF-8") }
            ?: "video_${System.currentTimeMillis()}.mp4"
        val target = uniqueFile(context, name)
        copy(connection.inputStream, target, size, isCancelled, onProgress)
        return target
    }

    fun nameAndSize(context: Context, uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment ?: "video.mp4"
        var size = -1L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) {
                    if (!it.isNull(0)) name = it.getString(0)
                    if (!it.isNull(1)) size = it.getLong(1)
                }
            }
        }
        return name to size
    }

    /** Deletes imported copies that are no longer in the clip list. */
    fun cleanUp(context: Context, keep: Set<String>) {
        importDir(context).listFiles()?.forEach { if (it.absolutePath !in keep) it.delete() }
    }

    private fun directLink(link: String): String {
        val driveId = Regex("""drive\.google\.com/file/d/([\w-]+)""").find(link)?.groupValues?.get(1)
            ?: Regex("""drive\.google\.com/(?:open|uc)\?(?:.*&)?id=([\w-]+)""").find(link)?.groupValues?.get(1)
        // confirm=t skips Drive's "can't scan this large file for viruses" page.
        return if (driveId != null) "https://drive.usercontent.google.com/download?id=$driveId&export=download&confirm=t"
        else link
    }

    private fun fileNameFrom(disposition: String?): String? {
        if (disposition == null) return null
        Regex("""filename\*=UTF-8''([^;]+)""", RegexOption.IGNORE_CASE).find(disposition)?.let {
            return URLDecoder.decode(it.groupValues[1], "UTF-8")
        }
        return Regex("""filename="?([^";]+)"?""", RegexOption.IGNORE_CASE).find(disposition)?.groupValues?.get(1)
    }

    private fun ensureSpace(context: Context, size: Long) {
        if (size <= 0) return
        val free = StatFs(context.filesDir.path).availableBytes
        // Room for the copy plus the rendered output.
        if (free < size * 2) {
            val gb = { b: Long -> "%.1f GB".format(b / 1e9) }
            throw IOException("Not enough free storage: this video needs about ${gb(size * 2)} and your phone has ${gb(free)} free.")
        }
    }

    private fun uniqueFile(context: Context, name: String): File {
        val safe = name.replace(Regex("""[^\w.\- ]"""), "_").ifBlank { "video.mp4" }
        var f = File(importDir(context), safe)
        var n = 1
        while (f.exists()) f = File(importDir(context), "${n++}_$safe")
        return f
    }

    private fun copy(input: InputStream, target: File, size: Long, isCancelled: () -> Boolean, onProgress: (Float) -> Unit) {
        try {
            input.use { inp ->
                target.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 20)
                    var done = 0L
                    while (true) {
                        if (isCancelled()) throw CancellationException()
                        val n = inp.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        if (size > 0) onProgress(done.toFloat() / size)
                    }
                }
            }
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }
}
