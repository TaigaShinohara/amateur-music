package com.taigashinohara.amateurmusic.app

import android.graphics.Bitmap
import com.taigashinohara.amateurmusic.data.ArtworkCache
import com.taigashinohara.amateurmusic.data.EmbeddedArtwork

/**
 * Embedded jackets: extracted on the io thread (once per version per
 * activity) into a bounded LRU cache; the color tile stays until one lands.
 * When one does, the screen re-renders so the sheet / mini player swap the
 * tile for the real picture.
 */
class ArtworkLoader(private val env: AppEnv) {
    private val bitmaps = ArtworkCache()
    private val attempted = mutableSetOf<String>()

    fun bitmap(versionId: String): Bitmap? = bitmaps.get(versionId)

    fun ensure(versionId: String) {
        if (bitmaps.get(versionId) != null || versionId in attempted) return
        attempted += versionId
        val version = env.state.snapshot?.version(versionId) ?: return
        env.io.execute {
            val bmp = EmbeddedArtwork.bitmap(
                EmbeddedArtwork.extract(env.activity, versionId, version.uri)
            )
            if (bmp != null) {
                env.mainHandler.post {
                    bitmaps.put(versionId, bmp)
                    if (!env.destroyed) env.screen.scheduleRender()
                }
            }
        }
    }
}
