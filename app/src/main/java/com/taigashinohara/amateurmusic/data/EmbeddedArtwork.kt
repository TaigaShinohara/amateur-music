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

    /**
     * `file://` URI of the version's cache file, built WITHOUT touching the
     * disk (a MediaItem list can hold thousands of entries). The file may
     * not exist yet: the loader then simply finds no picture. [cacheBust]
     * adds a query parameter (ignored by the file reader) so a metadata
     * refresh after extraction looks like a different artwork to the
     * notification.
     */
    fun uri(context: Context, versionId: String, cacheBust: Long = 0L): Uri {
        val base = Uri.fromFile(cacheFile(context, versionId))
        return if (cacheBust == 0L) base
        else base.buildUpon().appendQueryParameter("r", cacheBust.toString()).build()
    }

    /** The cached picture file when one was extracted (a stat only — no
     *  read, so it is cheap on any thread). Null for "none / not yet". */
    fun cachedFile(context: Context, versionId: String): File? =
        cacheFile(context, versionId).takeIf { it.exists() && it.length() > 0L }

    /** Extracts (once) and returns the cache file, or null when the file
     *  has no picture. Call on a background thread. */
    fun ensureFile(context: Context, versionId: String, uriString: String): File? {
        extract(context, versionId, uriString)
        return cachedFile(context, versionId)
    }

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
            // tmp + rename: the playback service and the activity may both
            // extract the same jacket; a reader must never see half a file.
            val tmp = File(f.parentFile, f.name + "." + Thread.currentThread().id + ".tmp")
            tmp.writeBytes(bytes ?: ByteArray(0))
            if (!tmp.renameTo(f)) tmp.delete()
        } catch (_: Exception) {
            // Cache write failed; the extracted bytes are still usable.
        }
        return bytes
    }

    /** Largest edge a decoded jacket needs (the sheet shows it at about
     *  240dp). Jackets are often 3000px+ squares: decoding them at full
     *  size costs tens of MB each. */
    const val MAX_EDGE_PX = 720

    /** Decodes [bytes] scaled down so the longer edge is at most
     *  [maxEdgePx] (power-of-two subsampling). */
    fun bitmap(bytes: ByteArray?, maxEdgePx: Int = MAX_EDGE_PX): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = ImageSampling.sampleSizeFor(bounds.outWidth, bounds.outHeight, maxEdgePx)
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Exception) {
            null
        }
    }
}
