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
        durationMs: Long = 60_000,
    ): SongWithVersions {
        val s = Song(
            id, title, title, createdAtMs,
            starred = starred, heard = heard, lyrics = lyrics, prompt = prompt,
        )
        return SongWithVersions(s, listOf(SongVersion("v-$id", id, "v1", "uri://$id", "$id.mp3", durationMs)))
    }

    private val snap = LibrarySnapshot(
        songs = listOf(
            song("s1", "雨の歌", 3_000, starred = true, heard = true, lyrics = "あめあめ", durationMs = 30_000),
            song("s2", "駅前", 1_000, heard = false, prompt = "morning station", durationMs = 90_000),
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
    fun searchReplacesTheChipAndLooksAcrossAllSongs() {
        // "駅前" is not starred, yet search finds it while the STARRED
        // chip is selected — search replaces the chip's job.
        assertEquals(
            listOf("s2"),
            ids(ShelfQuery.visible(snap, ShelfFilter.STARRED, "駅前", ShelfSort.NEWEST)),
        )
        // Lyrics and prompt are searchable text too.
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
    fun sortsOrderTheVisibleList() {
        assertEquals(
            listOf("s2", "s3", "s1"),
            ids(ShelfQuery.visible(snap, ShelfFilter.RECENT, "", ShelfSort.OLDEST)),
        )
        assertEquals(
            listOf("s3", "s1", "s2"), // 海(6D77) < 雨(96E8) < 駅(99C5) in code-point order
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
