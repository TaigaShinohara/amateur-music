package com.taigashinohara.amateurmusic.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.File

/**
 * Embedded jacket pictures (baseline check #35, v0.9.0).
 *
 * Generated files (Suno downloads etc.) often carry a jacket image in
 * their tags, but through v0.8.0 the app never read it: the in-app tile
 * was a generated color field, and — the actual gap — the media
 * notification and lock screen showed no artwork at all because the
 * MediaItem metadata had no picture.
 *
 * Extraction goes through MediaMetadataRetriever once per version and
 * the bytes are cached under filesDir/artwork/, so the retriever cost is
 * paid a single time. All functions are safe to fail: no picture (or an
 * unreadable file) simply means the color tile stays, exactly as before.
 */
object EmbeddedArtwork {

    private fun cacheFile(context: Context, versionId: String): File =
        File(File(context.applicationContext.filesDir, "artwork"), "$versionId.jpg")

    /** Bytes from the disk cache only (cheap; safe on any thread). */
    fun cachedBytes(context: Context, versionId: String): ByteArray? {
        val f = cacheFile(context, versionId)
        if (!f.exists()) return null
        return try {
            f.readBytes().takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Extract the embedded picture for [uriString], caching the result.
     * Returns the bytes, the cache's bytes when already extracted, or
     * null when the file has no picture. A version known to have no
     * picture gets an empty marker file so the retriever is not run
     * again on every play. Call on a background thread.
     */
    fun extract(context: Context, versionId: String, uriString: String): ByteArray? {
        cachedBytes(context, versionId)?.let { return it }
        val f = cacheFile(context, versionId)
        if (f.exists()) return null // empty marker: known to have none
        val bytes = try {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context.applicationContext, Uri.parse(uriString))
                retriever.embeddedPicture
            } finally {
                retriever.release()
            }
        } catch (_: Exception) {
            null
        }
        try {
            f.parentFile?.mkdirs()
            f.writeBytes(bytes ?: ByteArray(0))
        } catch (_: Exception) {
            // Cache write failed; the extracted bytes are still usable.
        }
        return bytes
    }

    fun bitmap(bytes: ByteArray?): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        }
    }
}
