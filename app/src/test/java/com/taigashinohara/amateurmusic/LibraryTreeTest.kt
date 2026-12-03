package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.data.SongWithVersions
import com.taigashinohara.amateurmusic.playback.LibraryTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Android Auto browse tree (baseline check #39, v0.9.0): root →
 * three categories → playable leaves whose ids are version ids, the
 * same identity the in-app queue uses.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryTreeTest {

    private fun song(id: String, title: String, createdAtMs: Long, starred: Boolean): SongWithVersions {
        val s = Song(id, title, title, createdAtMs, starred = starred)
        return SongWithVersions(
            s,
            listOf(
                SongVersion("v1-$id", id, "v1", "uri://$id/1", "$id.mp3", 60_000),
                SongVersion("v2-$id", id, "v2", "uri://$id/2", "$id.mp3", 61_000),
            ),
        )
    }

    private val snap = LibrarySnapshot(
        songs = listOf(
            song("s1", "曲いち", 1_000, starred = true),
            song("s2", "曲に", 3_000, starred = false),
            song("s3", "曲さん", 2_000, starred = true),
        ),
        pending = emptyList(),
        resume = null,
    )

    @Test
    fun rootListsTheThreeCategories() {
        val cats = LibraryTree.children(LibraryTree.ROOT_ID, snap)!!
        assertEquals(
            listOf(LibraryTree.ALL_ID, LibraryTree.STARRED_ID, LibraryTree.RECENT_ID),
            cats.map { it.mediaId },
        )
        assertTrue(cats.all { it.mediaMetadata.isBrowsable == true })
    }

    @Test
    fun categoryChildrenArePlayableLeavesWithLatestVersionIds() {
        val all = LibraryTree.children(LibraryTree.ALL_ID, snap)!!
        assertEquals(listOf("v2-s1", "v2-s2", "v2-s3"), all.map { it.mediaId })
        assertTrue(all.all { it.mediaMetadata.isPlayable == true })

        val starred = LibraryTree.children(LibraryTree.STARRED_ID, snap)!!
        assertEquals(listOf("v2-s1", "v2-s3"), starred.map { it.mediaId })

        // Recent: newest first.
        val recent = LibraryTree.children(LibraryTree.RECENT_ID, snap)!!
        assertEquals(listOf("v2-s2", "v2-s3", "v2-s1"), recent.map { it.mediaId })
    }

    @Test
    fun itemResolvesVersionIdsAndRejectsUnknownOnes() {
        val item = LibraryTree.item("v1-s2", snap)!!
        assertEquals("v1-s2", item.mediaId)
        assertEquals("uri://s2/1", item.localConfiguration?.uri.toString())
        assertNull(LibraryTree.item("nope", snap))
        assertNull(LibraryTree.children("nope", snap))
        // Folder ids resolve to the folders themselves.
        assertEquals(
            LibraryTree.ALL_ID,
            LibraryTree.item(LibraryTree.ALL_ID, snap)?.mediaId,
        )
    }
}
