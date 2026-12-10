package com.taigashinohara.amateurmusic.data

import android.graphics.Bitmap
import android.util.LruCache

/**
 * In-memory jacket bitmaps, bounded. The activity used to keep every
 * decoded jacket of the session in an unbounded map; with a few hundred
 * songs of 3000px art that is an out-of-memory crash waiting to happen.
 * The budget is a fraction of the app's heap; least-recently-used pictures
 * are dropped (they reload from the disk cache on demand).
 */
class ArtworkCache(maxBytes: Int = defaultBudget()) {

    private val cache = object : LruCache<String, Bitmap>(maxBytes.coerceAtLeast(1)) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun get(versionId: String): Bitmap? = cache.get(versionId)

    fun put(versionId: String, bitmap: Bitmap) {
        cache.put(versionId, bitmap)
    }

    fun evictAll() = cache.evictAll()

    companion object {
        /** An eighth of the heap, never above 48 MB. */
        fun defaultBudget(): Int {
            val eighth = (Runtime.getRuntime().maxMemory() / 8L).coerceAtMost(48L * 1024 * 1024)
            return eighth.toInt()
        }
    }
}
