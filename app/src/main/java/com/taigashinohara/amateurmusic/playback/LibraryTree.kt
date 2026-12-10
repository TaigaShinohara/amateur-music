package com.taigashinohara.amateurmusic.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.SongWithVersions

/**
 * The browsable library tree for Android Auto (baseline check #39,
 * v0.9.0), served by PlaybackService as a MediaLibraryService.
 *
 * Tree shape (kept deliberately shallow — Auto's distraction rules and
 * this app's minimal structure agree on "few taps to music"):
 *   root
 *   ├─ すべての曲   (every song, newest first)
 *   ├─ ★の曲        (starred)
 *   └─ 最近作った   (the 20 newest)
 * Leaves are playable items whose mediaId is the song's latest version
 * id — the same id the in-app queue uses, so a queue started from the
 * car and one started on the phone speak the same language.
 *
 * Pure MediaItem construction (no Context, no player), driven entirely
 * from a [LibrarySnapshot], so the tree rules are JVM-testable.
 */
object LibraryTree {

    const val ROOT_ID = "root"
    const val ALL_ID = "cat_all"
    const val STARRED_ID = "cat_starred"
    const val RECENT_ID = "cat_recent"

    private const val RECENT_LIMIT = 20

    fun rootItem(): MediaItem = folder(ROOT_ID, "アマチュアミュージック")

    fun categoryItems(): List<MediaItem> = listOf(
        folder(ALL_ID, "すべての曲"),
        folder(STARRED_ID, "★の曲"),
        folder(RECENT_ID, "最近作った"),
    )

    /** Children of [parentId], or null when the id is not a folder. */
    fun children(parentId: String, snap: LibrarySnapshot): List<MediaItem>? = when (parentId) {
        ROOT_ID -> categoryItems()
        ALL_ID -> snap.songs.mapNotNull { songItem(it) }
        STARRED_ID -> snap.songs.filter { it.song.starred }.mapNotNull { songItem(it) }
        RECENT_ID -> snap.songs
            .sortedByDescending { it.song.createdAtMs }
            .take(RECENT_LIMIT)
            .mapNotNull { songItem(it) }
        else -> null
    }

    /** The playable item for any mediaId in the tree (a version id), or
     *  null when the id is unknown / a folder. */
    fun item(mediaId: String, snap: LibrarySnapshot): MediaItem? {
        if (mediaId == ROOT_ID) return rootItem()
        categoryItems().firstOrNull { it.mediaId == mediaId }?.let { return it }
        val version = snap.version(mediaId) ?: return null
        val swv = snap.song(version.songId) ?: return null
        return songItem(swv, version.uri, version.id)
    }

    /** A song's playable leaf: its latest version, like the in-app
     *  chosen-version rule for a plain play. */
    fun songItem(swv: SongWithVersions): MediaItem? {
        val v = swv.versions.lastOrNull() ?: return null
        return songItem(swv, v.uri, v.id)
    }

    private fun songItem(swv: SongWithVersions, uri: String, versionId: String): MediaItem {
        // Built from the version itself, so a car browsing the tree and
        // the phone's queue describe a song identically. No artwork URI
        // here: the browsing client lives in another process and cannot
        // open this app's private files.
        val version = swv.versions.firstOrNull { it.id == versionId }
            ?: SongVersion(versionId, swv.song.id, "", uri, "", 0L)
        return MediaItems.forVersion(swv.song, version.copy(uri = uri))
    }

    private fun folder(id: String, title: String): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            .build()
        return MediaItem.Builder().setMediaId(id).setMediaMetadata(metadata).build()
    }
}
