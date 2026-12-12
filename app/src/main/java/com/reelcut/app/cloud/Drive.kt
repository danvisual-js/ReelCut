package com.reelcut.app.cloud

import android.accounts.Account
import android.accounts.AccountManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Thrown when Google needs the person to pick an account or approve access. */
class NeedsConsent(val intent: PendingIntent) : Exception("Google needs your OK")

/**
 * Sign-in for Drive. There is no client id in the app: Google matches the
 * package name and signing key to the OAuth client set up in Google Cloud.
 */
object GoogleAuth {
    private const val SCOPE = "https://www.googleapis.com/auth/drive.readonly"
    private val tokens = HashMap<String, Pair<String, Long>>()

    fun chooseAccountIntent(): Intent =
        AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"), null, null, null, null)

    fun accountFromResult(data: Intent?): String? = data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)

    /** A fresh-enough access token, or [NeedsConsent] if the person must approve first. */
    suspend fun token(context: Context, email: String, forceRefresh: Boolean = false): String {
        if (!forceRefresh) synchronized(tokens) {
            tokens[email]?.let { (t, exp) -> if (System.currentTimeMillis() < exp) return t }
        }
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(SCOPE)))
            .setAccount(Account(email, "com.google"))
            .build()
        val result: AuthorizationResult = suspendCancellableCoroutine { cont ->
            Identity.getAuthorizationClient(context).authorize(request)
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resumeWithException(it) }
        }
        if (result.hasResolution()) throw NeedsConsent(result.pendingIntent!!)
        return remember(email, result)
    }

    /** Finishes a consent screen started from [NeedsConsent]. */
    fun tokenFromConsent(context: Context, email: String, data: Intent?): String {
        val result = Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
        return remember(email, result)
    }

    private fun remember(email: String, result: AuthorizationResult): String {
        val token = result.accessToken ?: throw IOException("Google didn't return access. Check the Google Cloud setup.")
        synchronized(tokens) { tokens[email] = token to System.currentTimeMillis() + 50 * 60_000 }
        return token
    }
}

data class DriveFile(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val modified: Long,
    val durationMs: Long,
    val thumbnail: String?,
    val isFolder: Boolean,
)

data class DriveQuery(
    val text: String = "",
    val days: Int = 0,
    val minBytes: Long = 0,
    val sharedWithMe: Boolean = false,
    val folderId: String? = null,
)

object DriveApi {
    private const val BASE = "https://www.googleapis.com/drive/v3"
    private const val FIELDS = "nextPageToken,files(id,name,size,modifiedTime,mimeType,thumbnailLink,videoMediaMetadata(durationMillis))"
    private val rfc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    private val parseDate = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    suspend fun videos(token: String, q: DriveQuery, pageToken: String? = null): Pair<List<DriveFile>, String?> {
        val parts = mutableListOf("mimeType contains 'video/'", "trashed = false")
        if (q.text.isNotBlank()) parts += "name contains '${esc(q.text.trim())}'"
        if (q.days > 0) parts += "modifiedTime > '${rfc.format(Date(System.currentTimeMillis() - q.days * 86_400_000L))}'"
        if (q.sharedWithMe) parts += "sharedWithMe"
        if (q.folderId != null) parts += "'${esc(q.folderId)}' in parents"
        val (files, next) = list(token, parts.joinToString(" and "), "modifiedTime desc", pageToken)
        return files.filter { it.sizeBytes >= q.minBytes } to next
    }

    suspend fun folders(token: String, text: String = ""): List<DriveFile> {
        val parts = mutableListOf("mimeType = 'application/vnd.google-apps.folder'", "trashed = false")
        if (text.isNotBlank()) parts += "name contains '${esc(text.trim())}'"
        return list(token, parts.joinToString(" and "), "modifiedTime desc", null).first
    }

    private suspend fun list(token: String, query: String, order: String, pageToken: String?): Pair<List<DriveFile>, String?> =
        withContext(Dispatchers.IO) {
            val url = buildString {
                append("$BASE/files?pageSize=60&supportsAllDrives=true&includeItemsFromAllDrives=true&corpora=allDrives")
                append("&q=").append(enc(query))
                append("&orderBy=").append(enc(order))
                append("&fields=").append(enc(FIELDS))
                if (pageToken != null) append("&pageToken=").append(enc(pageToken))
            }
            val body = get(url, token)
            val json = JSONObject(body)
            val arr = json.optJSONArray("files")
            val files = (0 until (arr?.length() ?: 0)).map { i ->
                val f = arr!!.getJSONObject(i)
                DriveFile(
                    id = f.getString("id"),
                    name = f.optString("name"),
                    sizeBytes = f.optString("size", "0").toLongOrNull() ?: 0,
                    modified = runCatching { parseDate.parse(f.optString("modifiedTime").take(19))!!.time }.getOrDefault(0),
                    durationMs = f.optJSONObject("videoMediaMetadata")?.optString("durationMillis")?.toLongOrNull() ?: 0,
                    thumbnail = f.optString("thumbnailLink").takeIf { it.isNotEmpty() },
                    isFolder = f.optString("mimeType") == "application/vnd.google-apps.folder",
                )
            }
            files to json.optString("nextPageToken").takeIf { it.isNotEmpty() }
        }

    /**
     * Downloads a file, resuming from where a previous attempt stopped. Calls
     * [freshToken] when the token expires part-way through a long download.
     */
    suspend fun download(
        fileId: String, target: File, totalBytes: Long, freshToken: suspend (Boolean) -> String,
        isCancelled: () -> Boolean, onProgress: (Float) -> Unit,
    ) = withContext(Dispatchers.IO) {
        var token = freshToken(false)
        var attempts = 0
        while (true) {
            val have = if (target.exists()) target.length() else 0L
            if (totalBytes > 0 && have >= totalBytes) return@withContext
            val conn = URL("$BASE/files/${enc(fileId)}?alt=media&supportsAllDrives=true").openConnection() as HttpURLConnection
            conn.setRequestProperty("Authorization", "Bearer $token")
            if (have > 0) conn.setRequestProperty("Range", "bytes=$have-")
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            try {
                val code = conn.responseCode
                if (code == 401 && attempts++ < 3) { token = freshToken(true); continue }
                if (code == 416) return@withContext
                if (code !in 200..299) throw IOException("Drive download failed (HTTP $code)")
                val append = code == 206
                RandomAccessFile(target, "rw").use { raf ->
                    if (append) raf.seek(have) else raf.setLength(0)
                    var done = if (append) have else 0L
                    val buf = ByteArray(1 shl 20)
                    conn.inputStream.use { input ->
                        while (true) {
                            if (isCancelled()) throw CancellationException()
                            val n = input.read(buf)
                            if (n < 0) break
                            raf.write(buf, 0, n)
                            done += n
                            if (totalBytes > 0) onProgress(done.toFloat() / totalBytes)
                        }
                    }
                }
                return@withContext
            } catch (e: IOException) {
                // Network blips are common on 3 GB downloads: retry a few times from where we are.
                if (attempts++ >= 6) throw e
                Thread.sleep(2000L * attempts)
            } finally {
                conn.disconnect()
            }
        }
    }

    private val thumbs = LruCache<String, Bitmap>(80)

    suspend fun thumbnail(url: String, token: String): Bitmap? {
        thumbs.get(url)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.inputStream.use { BitmapFactory.decodeStream(it) }
            }.getOrNull()?.also { thumbs.put(url, it) }
        }
    }

    private fun get(url: String, token: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.connectTimeout = 20_000
        conn.readTimeout = 30_000
        try {
            val code = conn.responseCode
            if (code == 403) {
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                if (err.contains("accessNotConfigured") || err.contains("has not been used"))
                    throw IOException("The Google Drive API isn't enabled in your Google Cloud project yet.")
                throw IOException("Google Drive refused access (HTTP 403).")
            }
            if (code == 401) throw IOException("Your Google sign-in expired. Pull down to refresh.")
            if (code != 200) throw IOException("Google Drive error (HTTP $code)")
            return conn.inputStream.bufferedReader().readText()
        } finally {
            conn.disconnect()
        }
    }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("'", "\\'")
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
