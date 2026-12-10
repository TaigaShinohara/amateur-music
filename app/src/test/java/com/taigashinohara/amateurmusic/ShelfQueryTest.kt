package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.data.SongWithVersions
import com.taigashinohara.amateurmusic.ui.ShelfFilter
import com.taigashinohara.amateurmusic.ui.ShelfQuery
import com.taigashinohara.amateurmusic.ui.ShelfSort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shelf's one visible-list definition (baseline check #19/#20 and
 * §2-B, v0.9.0): filter → search → sort. The play queue is built from
 * this same list, so these rules are the queue's rules too.
 */
class ShelfQueryTest {

    private fun song(
        id: String,
        title: String,
        createdAtMs: Long,
        starred: Boolean = false,
        heard: Boolean = false,
        lyrics: String = "",
        prompt: String = "",
        service: String = "",
        model: String = "",
        durationMs: Long = 60_000,
    ): SongWithVersions {
        val s = Song(
            id, title, title, createdAtMs,
            starred = starred, heard = heard, lyrics = lyrics, prompt = prompt,
            service = service, model = model,
        )
        return SongWithVersions(s, listOf(SongVersion("v-$id", id, "v1", "uri://$id", "$id.mp3", durationMs)))
    }

    private val snap = LibrarySnapshot(
        songs = listOf(
            song("s1", "雨の歌", 3_000, starred = true, heard = true, lyrics = "あめあめ\n傘の下", service = "Suno", model = "v4", durationMs = 30_000),
            song("s2", "駅前", 1_000, heard = false, prompt = "morning station chill lo-fi", service = "Udio", durationMs = 90_000),
            song("s3", "海辺", 2_000, starred = true, heard = false, durationMs = 60_000),
        ),
        pending = emptyList(),
        resume = null,
    )

    private fun ids(list: List<SongWithVersions>) = list.map { it.song.id }

    @Test
    fun chipFiltersApplyWhenNoQuery() {
        assertEquals(
            listOf("s1", "s3", "s2"),
            ids(ShelfQuery.visible(snap, ShelfFilter.RECENT, "", ShelfSort.NEWEST)),
        )
        assertEquals(
            listOf("s1", "s3"),
            ids(ShelfQuery.visible(snap, ShelfFilter.STARRED, "", ShelfSort.NEWEST)),
        )
        assertEquals(
            listOf("s3", "s2"),
            ids(ShelfQuery.visible(snap, ShelfFilter.UNHEARD, "", ShelfSort.NEWEST)),
        )
    }

    @Test
    fun searchAndFilterCombineWithAndLogic() {
        // "駅前" is NOT starred, so STARRED + "駅前" returns empty (AND semantics).
        assertEquals(
            emptyList<String>(),
            ids(ShelfQuery.visible(snap, ShelfFilter.STARRED, "駅前", ShelfSort.NEWEST)),
        )
        // "雨" IS starred, so STARRED + "雨" returns s1.
        assertEquals(
            listOf("s1"),
            ids(ShelfQuery.visible(snap, ShelfFilter.STARRED, "雨", ShelfSort.NEWEST)),
        )
        // UNHEARD + "MORNING" matches s2 (unheard + prompt contains morning).
        assertEquals(
            listOf("s2"),
            ids(ShelfQuery.visible(snap, ShelfFilter.UNHEARD, "MORNING", ShelfSort.NEWEST)),
        )
        // RECENT (all) + lyrics/prompt search works across all songs.
        assertEquals(
            listOf("s1"),
            ids(ShelfQuery.visible(snap, ShelfFilter.RECENT, "あめあめ", ShelfSort.NEWEST)),
        )
        assertEquals(
            listOf("s2"),
            ids(ShelfQuery.visible(snap, ShelfFilter.RECENT, "MORNING", ShelfSort.NEWEST)),
        )
    }

    @Test
    fun matchSnippetReturnsOneLineExcerptForNonTitleMatchesOnly() {
        val s1 = snap.songs[0].song
        val s2 = snap.songs[1].song

        // Blank query or title-only match -> null.
        assertNull(ShelfQuery.matchSnippet(s1, ""))
        assertNull(ShelfQuery.matchSnippet(s1, "   "))
        assertNull(ShelfQuery.matchSnippet(s1, "雨の歌"))
        assertNull(ShelfQuery.matchSnippet(s1, "雪"))

        // Prompt match.
        val promptSnippet = ShelfQuery.matchSnippet(s2, "MORNING")
        assertTrue(promptSnippet != null && promptSnippet.startsWith("プロンプト: ") && promptSnippet.contains("morning"))

        // Lyrics match (newlines collapsed to single line).
        val lyricsSnippet = ShelfQuery.matchSnippet(s1, "傘の下")
        assertTrue(lyricsSnippet != null && lyricsSnippet.startsWith("歌詞: ") && !lyricsSnippet.contains("\n"))

        // Service & model matches.
        assertEquals("サービス: Suno", ShelfQuery.matchSnippet(s1, "suno"))
        assertEquals("モデル: v4", ShelfQuery.matchSnippet(s1, "v4"))
    }

    @Test
    fun sortsOrderTheVisibleList() {
        assertEquals(
            listOf("s2", "s3", "s1"),
            ids(ShelfQuery.visible(snap, ShelfFilter.RECENT, "", ShelfSort.OLDEST)),
        )
        // Title order is the Japanese collator's (kana by reading, kanji in
        // the platform's JIS / CLDR order), not code-point order. The kana
        // rules are pinned in ScanAndQueueConsistencyTest; here the sort
        // must agree with the collator itself.
        val collator = ShelfQuery.titleCollator()
        assertEquals(
            snap.songs.sortedWith { a, b -> collator.compare(a.song.title, b.song.title) }
                .map { it.song.id },
            ids(ShelfQuery.visible(snap, ShelfFilter.RECENT, "", ShelfSort.TITLE)),
        )
        assertEquals(
            listOf("s2", "s3", "s1"), // 90s > 60s > 30s
            ids(ShelfQuery.visible(snap, ShelfFilter.RECENT, "", ShelfSort.DURATION)),
        )
    }

    @Test
    fun matchesIsCaseInsensitiveAndBlankMatchesAll() {
        val s = snap.songs[0].song
        assertTrue(ShelfQuery.matches(s, ""))
        assertTrue(ShelfQuery.matches(s, " 雨 "))
        assertFalse(ShelfQuery.matches(s, "雪"))
    }

    @Test
    fun sortFromNameFallsBackToNewest() {
        assertEquals(ShelfSort.TITLE, ShelfSort.fromName("TITLE"))
        assertEquals(ShelfSort.NEWEST, ShelfSort.fromName(null))
        assertEquals(ShelfSort.NEWEST, ShelfSort.fromName("bogus"))
    }
}
