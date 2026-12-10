package com.taigashinohara.amateurmusic.ui

import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongWithVersions
import java.text.Collator
import java.util.Locale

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
        val filtered = when (filter) {
            ShelfFilter.RECENT -> snap.songs
            ShelfFilter.STARRED -> snap.songs.filter { it.song.starred }
            ShelfFilter.UNHEARD -> snap.songs.filter { !it.song.heard }
        }
        val q = query.trim()
        val base = if (q.isNotEmpty()) {
            filtered.filter { matches(it.song, q) }
        } else {
            filtered
        }
        return when (sort) {
            ShelfSort.NEWEST -> base.sortedByDescending { it.song.createdAtMs }
            ShelfSort.OLDEST -> base.sortedBy { it.song.createdAtMs }
            ShelfSort.TITLE -> {
                val order = titleCollator()
                base.sortedWith { a, b -> order.compare(a.song.title, b.song.title) }
            }
            ShelfSort.DURATION -> base.sortedByDescending {
                it.versions.maxOfOrNull { v -> v.durationMs } ?: 0L
            }
        }
    }

    /**
     * Title order for Japanese: plain String ordering sorts by UTF-16 code
     * unit, which puts all katakana after all hiragana, kanji by code
     * point and ASCII before everything. The Japanese collator orders
     * kana by reading (あ=ア) and ignores case/width differences at the
     * primary level, which is what a person scanning a list expects.
     */
    internal fun titleCollator(): Collator =
        Collator.getInstance(Locale.JAPANESE).apply { strength = Collator.TERTIARY }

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

    /**
     * Concise 1-line snippet showing where [query] matched when it hit
     * prompt, lyrics, service, or model. Returns null if [query] is blank
     * or matched only the song's title (or nothing).
     */
    fun matchSnippet(song: Song, query: String): String? {
        val q = query.trim()
        if (q.isEmpty()) return null
        extractExcerpt(song.prompt, q)?.let { return "プロンプト: $it" }
        extractExcerpt(song.lyrics, q)?.let { return "歌詞: $it" }
        if (song.service.contains(q, ignoreCase = true)) {
            return "サービス: ${song.service.trim()}"
        }
        if (song.model.contains(q, ignoreCase = true)) {
            return "モデル: ${song.model.trim()}"
        }
        return null
    }

    private fun extractExcerpt(text: String, query: String): String? {
        if (text.isBlank()) return null
        val normalized = text.replace(Regex("""[\r\n]+"""), " ").trim()
        val idx = normalized.indexOf(query, ignoreCase = true)
        if (idx < 0) return null
        val start = (idx - 14).coerceAtLeast(0)
        val end = (idx + query.length + 24).coerceAtMost(normalized.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < normalized.length) "…" else ""
        return prefix + normalized.substring(start, end).trim() + suffix
    }
}
