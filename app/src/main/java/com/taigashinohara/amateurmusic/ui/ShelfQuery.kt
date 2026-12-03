package com.taigashinohara.amateurmusic.ui

import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongWithVersions

/** Shelf ordering (baseline check #20, v0.9.0). Until v0.8.0 the shelf
 *  was fixed to newest-first; the date axis stays the default because
 *  the shelf's 見分け is built on it (CONCEPT_v2), the rest are options. */
enum class ShelfSort(val label: String) {
    NEWEST("新しい順"),
    OLDEST("古い順"),
    TITLE("曲名順"),
    DURATION("長い順"),
    ;

    companion object {
        fun fromName(name: String?): ShelfSort =
            entries.firstOrNull { it.name == name } ?: NEWEST
    }
}

/**
 * The one definition of "the songs the shelf is showing right now":
 * filter chip → search query → sort. Both the shelf screen AND the
 * playback queue are built from this list (baseline check §2-B: through
 * v0.8.0 the queue always walked the whole shelf even while the shelf
 * was filtered — the list you see is the list that plays).
 *
 * Pure (no Android types) so the combination rules are unit-testable.
 */
object ShelfQuery {

    fun visible(
        snap: LibrarySnapshot,
        filter: ShelfFilter,
        query: String,
        sort: ShelfSort,
    ): List<SongWithVersions> {
        val q = query.trim()
        val base = if (q.isNotEmpty()) {
            // Search looks across every song (it replaces the chip's job
            // while it is active — a search that silently stayed inside
            // ★だけ would read as "not found" for most songs).
            snap.songs.filter { matches(it.song, q) }
        } else {
            when (filter) {
                ShelfFilter.RECENT -> snap.songs
                ShelfFilter.STARRED -> snap.songs.filter { it.song.starred }
                ShelfFilter.UNHEARD -> snap.songs.filter { !it.song.heard }
            }
        }
        return when (sort) {
            ShelfSort.NEWEST -> base.sortedByDescending { it.song.createdAtMs }
            ShelfSort.OLDEST -> base.sortedBy { it.song.createdAtMs }
            ShelfSort.TITLE -> base.sortedBy { it.song.title }
            ShelfSort.DURATION -> base.sortedByDescending {
                it.versions.maxOfOrNull { v -> v.durationMs } ?: 0L
            }
        }
    }

    /** Search hits: title, lyrics, prompt, service or model contains the
     *  query (case-insensitive). Lyrics/prompt are searched too — the
     *  user looking for "that song about rain" remembers words, not the
     *  file-derived title. */
    fun matches(song: Song, query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        return listOf(song.title, song.lyrics, song.prompt, song.service, song.model)
            .any { it.contains(q, ignoreCase = true) }
    }
}
