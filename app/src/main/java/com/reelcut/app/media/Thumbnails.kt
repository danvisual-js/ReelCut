package com.reelcut.app.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Small frames for the timeline filmstrip, cached in memory. */
object Thumbnails {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val lock = Mutex()
    // Opening a large file is the slow part, so keep the last one open.
    private var openUri: String? = null
    private var retriever: MediaMetadataRetriever? = null

    fun cached(uri: String, secondBucket: Long): Bitmap? = cache.get("$uri#$secondBucket")

    /** A frame near [timeMs], snapped to 2-second buckets so scrolling reuses frames. */
    suspend fun frame(context: Context, uri: String, timeMs: Long): Bitmap? {
        val bucket = timeMs / 2000
        val key = "$uri#$bucket"
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            lock.withLock {
                cache.get(key) ?: runCatching {
                    if (openUri != uri) {
                        retriever?.release()
                        retriever = MediaMetadataRetriever().apply { setDataSource(context, Uri.parse(uri)) }
                        openUri = uri
                    }
                    retriever!!.getScaledFrameAtTime(bucket * 2_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 96, 96)
                }.onFailure { retriever?.release(); retriever = null; openUri = null }
                    .getOrNull()?.also { cache.put(key, it) }
            }
        }
    }
}
