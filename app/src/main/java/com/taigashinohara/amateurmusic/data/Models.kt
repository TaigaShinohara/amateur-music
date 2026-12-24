package com.taigashinohara.amateurmusic.data

/** One song = a bundle of versions (CONCEPT_v2 用語). */
data class Song(
    val id: String,
    val title: String,
    /** Normalized name key used by the bundler; derived from the first file. */
    val baseKey: String,
    val createdAtMs: Long,
    val heard: Boolean = false,
    val lyrics: String = "",
    val prompt: String = "",
    val service: String = "",
    val model: String = "",
)

data class SongVersion(
    val id: String,
    val songId: String,
    val label: String,
    val uri: String,
    val fileName: String,
    val durationMs: Long,
    val format: String = "",
    /** MediaStore ARTIST at import (blank for self-made files). The
     *  bundler refuses to merge files whose artist differs from the
     *  song's existing versions. */
    val artist: String = "",
    /** 残すと決めた印. Several versions of one song may carry it. */
    val starred: Boolean = false,
)

/** A file the importer could not place automatically. Lives in 入れる only. */
data class PendingItem(
    val id: String,
    val uri: String,
    val fileName: String,
    val durationMs: Long,
    val dateMs: Long,
    val suggestedSongId: String? = null,
    val lyrics: String = "",
    val prompt: String = "",
    val title: String = "",
    val service: String = "",
    val model: String = "",
    val artist: String = "",
    /** The star of a version moved back here, kept for when it is shelved again. */
    val starred: Boolean = false,
)

/** Where playback last stopped; the 棚 "続き" card is built from this alone. */
data class ResumePoint(
    val songId: String,
    val versionId: String,
    val positionMs: Long,
)

/** One entry of the play history (newest first in the snapshot,
 *  capped in the store). */
data class PlayHistoryEntry(
    val songId: String,
    val versionId: String,
    val playedAtMs: Long,
)

data class SongWithVersions(val song: Song, val versions: List<SongVersion>) {
    /** 残す曲 = a song with at least one starred version. */
    val starred: Boolean get() = versions.any { it.starred }

    /** The version that stands for the song: the newest starred one, or
     *  the newest when none is starred. */
    val preferred: SongVersion? get() = versions.lastOrNull { it.starred } ?: versions.lastOrNull()
}

data class LibrarySnapshot(
    val songs: List<SongWithVersions>,
    val pending: List<PendingItem>,
    val resume: ResumePoint?,
    val history: List<PlayHistoryEntry> = emptyList(),
) {
    // Id indexes: song()/version() are called per row / per queue item,
    // so a linear scan made list building O(n^2). Built once, lazily.
    private val songIndex: Map<String, SongWithVersions> by lazy {
        songs.associateBy { it.song.id }
    }
    private val versionIndex: Map<String, SongVersion> by lazy {
        HashMap<String, SongVersion>(songs.size * 2).also { m ->
            for (s in songs) for (v in s.versions) m[v.id] = v
        }
    }

    fun song(id: String): SongWithVersions? = songIndex[id]
    fun version(id: String): SongVersion? = versionIndex[id]
    fun hasVersion(id: String): Boolean = versionIndex.containsKey(id)
}

/** A file found by the MediaStore / Downloads scan. */
data class ScannedFile(
    val uri: String,
    val fileName: String,
    val titleMeta: String?,
    val durationMs: Long,
    val dateMs: Long,
    /** MediaStore ARTIST, or null when absent / "<unknown>". */
    val artist: String? = null,
)
