package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.data.Bundler
import com.taigashinohara.amateurmusic.data.Library
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.LibraryStore
import com.taigashinohara.amateurmusic.data.ScanCleanup
import com.taigashinohara.amateurmusic.data.ScannedFile
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.data.SongWithVersions
import com.taigashinohara.amateurmusic.data.UriState
import com.taigashinohara.amateurmusic.playback.QueueOps
import com.taigashinohara.amateurmusic.ui.ShelfFilter
import com.taigashinohara.amateurmusic.ui.ShelfQuery
import com.taigashinohara.amateurmusic.ui.ShelfSort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Import housekeeping (vanished files, new-device relink), the bundler's
 * artist guard, the queue purge that follows a delete / unbundle, the
 * snapshot's id index and Japanese title ordering.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScanAndQueueConsistencyTest {

    private fun file(
        uri: String, name: String, title: String? = null, artist: String? = null,
        durationMs: Long = 60_000, dateMs: Long = 1_000,
    ) = ScannedFile(uri, name, title, durationMs, dateMs, artist)

    private fun newLibrary() = Library(LibraryStore.inMemory())

    // ---------- Bundler: artist guard (Music folder) ----------

    @Test
    fun sameTitleByAnotherArtistGoesToInboxNotIntoTheSong() {
        val lib = newLibrary()
        lib.importScanned(listOf(file("u1", "Home.mp3", "Home", artist = "Artist A")))
        lib.importScanned(listOf(file("u2", "Home.mp3", "Home", artist = "Artist B")))
        val snap = lib.snapshot()
        assertEquals("not bundled", 1, snap.songs.size)
        assertEquals(1, snap.songs.single().versions.size)
        assertEquals("parked in 入れる", listOf("u2"), snap.pending.map { it.uri })
        assertEquals("Artist B", snap.pending.single().artist)
    }

    @Test
    fun sameTitleBySameArtistStillBundlesAsAVersion() {
        val lib = newLibrary()
        lib.importScanned(listOf(file("u1", "Home.mp3", "Home", artist = "Artist A")))
        lib.importScanned(listOf(file("u2", "Home v2.mp3", "Home", artist = "artist a")))
        val snap = lib.snapshot()
        assertEquals(1, snap.songs.size)
        assertEquals(2, snap.songs.single().versions.size)
        assertTrue(snap.pending.isEmpty())
    }

    @Test
    fun filesWithoutArtistKeepTheOldBundlingRules() {
        val lib = newLibrary()
        lib.importScanned(listOf(file("u1", "Midnight_Neon_v1.mp3", "Midnight_Neon_v1")))
        lib.importScanned(listOf(file("u2", "Midnight_Neon_v2.mp3", "Midnight_Neon_v2")))
        assertEquals(2, lib.snapshot().songs.single().versions.size)
        // An artist-tagged file next to artist-less versions has nothing to contradict.
        lib.importScanned(listOf(file("u3", "Midnight_Neon_v3.mp3", "Midnight_Neon_v3", artist = "Someone")))
        assertEquals(3, lib.snapshot().songs.single().versions.size)
        // "<unknown>" and blank mean no artist.
        assertNull(Bundler.normalizeArtist("<unknown>"))
        assertNull(Bundler.normalizeArtist("  "))
    }

    @Test
    fun artistConflictAlsoGuardsTheFileNameMatchPath() {
        val lib = newLibrary()
        lib.importScanned(listOf(file("u1", "Intro.mp3", titleOrNull(), artist = "A")))
        lib.importScanned(listOf(file("u2", "Intro.mp3", titleOrNull(), artist = "B")))
        assertEquals(1, lib.snapshot().pending.size)
    }

    private fun titleOrNull(): String? = null

    // ---------- ScanCleanup ----------

    private fun libraryWith(vararg uris: Pair<String, String>): Library {
        val lib = newLibrary()
        lib.importScanned(uris.map { (u, n) -> file(u, n) })
        return lib
    }

    @Test
    fun onlyPositivelyMissingFilesAbsentFromTheScanAreRemoved() {
        val lib = libraryWith("c://1" to "Alpha.mp3", "c://2" to "Beta.mp3", "c://3" to "Gamma.mp3")
        val state = mapOf("c://1" to UriState.MISSING, "c://2" to UriState.UNKNOWN, "c://3" to UriState.EXISTS)
        val plan = lib.planScanCleanup(emptyList()) { state.getValue(it) }
        val versions = lib.snapshot().songs.flatMap { it.versions }
        val byUri = versions.associateBy { it.uri }
        assertEquals(setOf(byUri.getValue("c://1").id), plan.removeVersionIds)
        assertTrue(plan.relinkVersions.isEmpty())
    }

    @Test
    fun filesPresentInTheScanAreNeverProbedOrRemoved() {
        val lib = libraryWith("c://1" to "Alpha.mp3")
        val plan = lib.planScanCleanup(listOf(file("c://1", "Alpha.mp3"))) { error("must not probe") }
        assertTrue(plan.isEmpty)
    }

    @Test
    fun applyingTheCleanupRemovesTheVersionItsEmptySongAndItsResume() {
        val lib = libraryWith("c://1" to "Alpha.mp3", "c://2" to "Beta.mp3")
        val snap0 = lib.snapshot()
        val alpha = snap0.songs.first { it.versions.single().uri == "c://1" }
        lib.saveResume(alpha.song.id, alpha.versions.single().id, 5_000)
        lib.recordPlay(alpha.song.id, alpha.versions.single().id, 1L)

        val plan = lib.planScanCleanup(emptyList()) { if (it == "c://1") UriState.MISSING else UriState.EXISTS }
        val removed = lib.applyScanCleanup(plan)

        assertEquals(setOf(alpha.versions.single().id), removed)
        val snap = lib.snapshot()
        assertEquals(listOf("c://2"), snap.songs.flatMap { it.versions }.map { it.uri })
        assertNull("resume pointed at the removed song", snap.resume)
        assertTrue(snap.history.isEmpty())
        assertTrue("a vanished file is not blocked from coming back", lib.ignoredCount() == 0)
    }

    @Test
    fun aMissingFileIsRelinkedToTheSameNamedScannedFileKeepingItsSongData() {
        val lib = libraryWith("old://1" to "Alpha.mp3")
        val song = lib.snapshot().songs.single().song
        lib.setStarred(lib.snapshot().songs.single().versions.single().id, true)
        lib.setSongText(song.id, "歌詞", "prompt", "Suno", "v4")

        // New device: same file, new MediaStore id.
        val scanned = listOf(file("new://9", "alpha.MP3", durationMs = 60_500))
        val plan = lib.planScanCleanup(scanned) { if (it == "old://1") UriState.MISSING else UriState.EXISTS }
        assertEquals(1, plan.relinkVersions.size)
        assertTrue(plan.removeVersionIds.isEmpty())
        lib.applyScanCleanup(plan)
        lib.importScanned(scanned) // must not add a duplicate: the URI is known now

        val snap = lib.snapshot()
        assertEquals(1, snap.songs.size)
        assertEquals("new://9", snap.songs.single().versions.single().uri)
        assertTrue(snap.songs.single().starred)
        assertEquals("歌詞", snap.songs.single().song.lyrics)
        assertTrue(snap.pending.isEmpty())
    }

    @Test
    fun vanishedInboxItemsAreDropped_samplesAreNeverTouched() {
        val lib = newLibrary()
        lib.importScanned(listOf(file("p://1", "audio_999.mp3")))
        assertEquals(1, lib.snapshot().pending.size)
        val plan = lib.planScanCleanup(emptyList()) { UriState.MISSING }
        lib.applyScanCleanup(plan)
        assertTrue(lib.snapshot().pending.isEmpty())

        lib.addSongWithVersion(
            Song("song-sample-x", "S", "s", 1L),
            SongVersion("ver-sample-x-1", "song-sample-x", "v1", "file:///gone.wav", "gone.wav", 1_000),
        )
        val plan2 = lib.planScanCleanup(emptyList()) { UriState.MISSING }
        assertTrue("sample rows are exempt", plan2.isEmpty)
    }

    // ---------- queue consistency after delete / unbundle ----------

    @Test
    fun deletingASongPurgesOnlyItsEntriesFromTheQueue() {
        val lib = libraryWith("c://1" to "Alpha.mp3", "c://2" to "Beta.mp3", "c://3" to "Gamma.mp3")
        val order = lib.snapshot().songs.sortedBy { it.versions.single().uri }
        val queue = order.map { it.versions.single().id }
        val victim = order[1]

        lib.deleteSong(victim.song.id)
        val snap = lib.snapshot()
        val stale = QueueOps.staleIndices(queue) { snap.hasVersion(it) }

        assertEquals("only the deleted song's entry", listOf(1), stale)
        val remaining = queue.toMutableList().also { q -> stale.forEach { q.removeAt(it) } }
        assertEquals(listOf(queue[0], queue[2]), remaining)
    }

    @Test
    fun unbundlingAVersionPurgesJustThatVersion() {
        val lib = newLibrary()
        lib.importScanned(
            listOf(file("c://1", "Starlight v1.mp3"), file("c://2", "Starlight v2.mp3")),
        )
        val versions = lib.snapshot().songs.single().versions
        val queue = versions.map { it.id }
        lib.unbundleVersion(versions[0].id)
        val snap = lib.snapshot()
        assertEquals(listOf(0), QueueOps.staleIndices(queue) { snap.hasVersion(it) })
    }

    @Test
    fun deletingEverythingMakesTheWholeQueueStale() {
        val lib = libraryWith("c://1" to "Alpha.mp3", "c://2" to "Beta.mp3")
        val snap0 = lib.snapshot()
        val queue = snap0.songs.map { it.versions.single().id }
        snap0.songs.forEach { lib.deleteSong(it.song.id) }
        val snap = lib.snapshot()
        assertEquals(listOf(1, 0), QueueOps.staleIndices(queue) { snap.hasVersion(it) })
    }

    // ---------- snapshot index ----------

    @Test
    fun snapshotLookupsUseAnIndexAndAgreeWithTheLists() {
        val songs = (0 until 3_000).map { i ->
            SongWithVersions(
                Song("s$i", "t$i", "k$i", i.toLong()),
                listOf(SongVersion("v$i-a", "s$i", "v1", "u$i", "f$i", 1), SongVersion("v$i-b", "s$i", "v2", "u$i", "f$i", 1)),
            )
        }
        val snap = LibrarySnapshot(songs, emptyList(), null)
        val t0 = System.nanoTime()
        var hits = 0
        for (i in 0 until 3_000) {
            if (snap.version("v$i-b")?.songId == "s$i" && snap.song("s$i")?.song?.id == "s$i") hits++
        }
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(3_000, hits)
        assertNull(snap.version("nope"))
        assertTrue(snap.hasVersion("v5-a"))
        // 3000 x O(n) scans over 6000 versions would be ~18M steps per call
        // family; the indexed version finishes far inside this bound.
        assertTrue("lookups took ${ms}ms", ms < 1_000)
    }

    // ---------- Japanese title order ----------

    @Test
    fun titleSortOrdersKanaByReadingNotByCodeUnit() {
        fun swv(id: String, title: String) = SongWithVersions(
            Song(id, title, title, 1L),
            listOf(SongVersion("v$id", id, "v1", "u$id", "$id.mp3", 1)),
        )
        val snap = LibrarySnapshot(
            listOf(swv("1", "うみ"), swv("2", "アメ"), swv("3", "いえ"), swv("4", "あさ"), swv("5", "ウタ")),
            emptyList(), null,
        )
        val sorted = ShelfQuery.visible(snap, ShelfFilter.RECENT, "", ShelfSort.TITLE).map { it.song.title }
        // Code-unit order would be あさ, いえ, うみ, アメ, ウタ (all katakana last).
        assertEquals(listOf("あさ", "アメ", "いえ", "ウタ", "うみ"), sorted)
    }
}
