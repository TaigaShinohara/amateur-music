package com.taigashinohara.amateurmusic.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion

/**
 * The one place a library version becomes a [MediaItem], for the activity,
 * the service (queue restore, Android Auto) and the browse tree.
 *
 * Metadata goes beyond the title so the notification, lock screen and car
 * display have something to show: artist (the generating service, or the
 * file's own artist tag), album line, duration, and — only when a jacket is
 * already in the disk cache — an artwork URI. The artwork is a `file://`
 * URI on purpose: the media notification / lock-screen bitmaps are loaded
 * inside this app's own service process, which can read it, and a URI
 * (unlike embedded bytes) adds nothing to the IPC payload however long the
 * queue is.
 */
object MediaItems {

    const val EXTRA_SONG_ID = "songId"
    const val EXTRA_CREATED_AT_MS = "createdAtMs"
    const val ALBUM_TITLE = "アマチュアミュージック"

    fun forVersion(song: Song, version: SongVersion, artworkUri: Uri? = null): MediaItem {
        val extras = Bundle().apply {
            putString(EXTRA_SONG_ID, song.id)
            putLong(EXTRA_CREATED_AT_MS, song.createdAtMs)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(artistOf(song, version))
            .setAlbumTitle(ALBUM_TITLE)
            .setSubtitle(version.label.takeIf { it.isNotEmpty() })
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setExtras(extras)
            .apply {
                if (version.durationMs > 0L) setDurationMs(version.durationMs)
                if (artworkUri != null) setArtworkUri(artworkUri)
            }
            .build()
        return MediaItem.Builder()
            .setMediaId(version.id)
            .setUri(version.uri)
            .setMediaMetadata(metadata)
            .build()
    }

    /** Item for [versionId] from [snap], or null when the version is gone. */
    fun build(snap: LibrarySnapshot, versionId: String, artworkUri: Uri? = null): MediaItem? {
        val version = snap.version(versionId) ?: return null
        val song = snap.song(version.songId)?.song ?: return null
        return forVersion(song, version, artworkUri)
    }

    /** What the notification shows as the artist line: the generating
     *  service when known, else the file's artist tag, else nothing. */
    fun artistOf(song: Song, version: SongVersion): String? =
        song.service.trim().takeIf { it.isNotEmpty() }
            ?: version.artist.trim().takeIf { it.isNotEmpty() }
}
