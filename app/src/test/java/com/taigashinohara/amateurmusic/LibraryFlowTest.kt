package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.data.Bundler
import com.taigashinohara.amateurmusic.data.Library
import com.taigashinohara.amateurmusic.data.LibraryStore
import com.taigashinohara.amateurmusic.data.MediaStoreScanner
import com.taigashinohara.amateurmusic.data.PendingItem
import com.taigashinohara.amateurmusic.data.ScannedFile
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.playback.SleepTimer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Bundler rules (pure classification) — SPEC_v1 束ね判定. */
class BundlerTest {

    @Test
    fun baseKeyStripsExtensionAndVersionTokens() {
        assertEquals("my song", Bundler.baseKey("My Song v2.mp3"))
        assertEquals("my song", Bundler.baseKey("my song (3).wav"))
        assertEquals("my song", Bundler.baseKey("My Song.mp3"))
    }

    @Test
    fun explicitVersionIsReadFromName() {
        assertEquals(2, Bundler.explicitVersion("song v2.mp3"))
        assertEquals(3, Bundler.explicitVersion("song (3).mp3"))
        assertEquals(null, Bundler.explicitVersion("song.mp3"))
    }

    @Test
    fun meaninglessNamesAreUncertain() {
        val d = Bundler.decide(
            ScannedFile("u1", "audio_20251201.mp3", null, 1000, 1000),
            emptyList(),
        )
        assertEquals(Bundler.Decision.Uncertain, d)
    }

    @Test
    fun namedFileBecomesNewSong() {
        val d = Bundler.decide(
            ScannedFile("u1", "Hoshi no Uta.mp3", null, 1000, 1000),
            emptyList(),
        )
        assertTrue(d is Bundler.Decision.NewSong)
        assertEquals("Hoshi no Uta", (d as Bundler.Decision.NewSong).title)
    }

    @Test
    fun autoBundleStripsVersionSuffixFromMediaStoreTitle() {
        // Android MediaStore sets TITLE = filename without extension (e.g. "Midnight_Neon_v1").
        val d1 = Bundler.decide(
            ScannedFile("u1", "Midnight_Neon_v1.mp3", "Midnight_Neon_v1", 60_000, 1000),
            emptyList(),
        )
        assertTrue(d1 is Bundler.Decision.NewSong)
        val newSong = d1 as Bundler.Decision.NewSong
        assertEquals("Midnight_Neon", newSong.title)
        assertEquals("midnight_neon", newSong.baseKey)
        assertEquals("v1", newSong.label)

        assertEquals("Midnight_Neon", Bundler.cleanTitle("Midnight_Neon-v2"))
        assertEquals("Midnight Neon", Bundler.cleanTitle("Midnight Neon (1)"))
        assertEquals("Mr. Brightside", Bundler.cleanTitle("Mr. Brightside v2"))
    }

    @Test
    fun mediaStoreSelectionIncludesDownloadsAndRecordings() {
        val (selQ, argsQ) = MediaStoreScanner.buildSelection(sdkInt = 34)
        assertTrue(selQ.contains("OR"))
        assertTrue(argsQ.any { it.contains("Download") })
        assertTrue(argsQ.any { it.contains("Recordings") })
        assertTrue(argsQ.any { it.contains("SoundRecorder") })
        // Music is matched as a path prefix, not a loose substring (which
        // would also catch Android/media/<app>/Music and the like).
        assertTrue(argsQ.contains("Music/%"))

        val (selLegacy, argsLegacy) = MediaStoreScanner.buildSelection(sdkInt = 28)
        assertTrue(selLegacy.contains("OR"))
        assertTrue(argsLegacy.any { it.contains("/Download/") })
        assertTrue(argsLegacy.any { it.contains("/Recordings/") })
        assertTrue(argsLegacy.contains("%/Music/%"))
    }
}

/** Full state transitions: import -> bundle -> resolve -> star -> resume. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryFlowTest {

    private lateinit var library: Library

    @Before
    fun setUp() {
        library = Library(LibraryStore.inMemory())
    }

    @Test
    fun importBundlesVersionsAndParksUncertainFiles() {
        val result = library.importScanned(
            listOf(
                ScannedFile("uri://a1", "Ame no Theme.mp3", null, 60_000, 1_000),
                ScannedFile("uri://a2", "Ame no Theme v2.mp3", null, 62_000, 2_000),
                ScannedFile("uri://b1", "Eki Mae.mp3", "Eki Mae", 50_000, 3_000),
                ScannedFile("uri://x1", "audio_999.mp3", null, 10_000, 4_000),
            )
        )
        assertEquals(2, result.addedSongs)
        assertEquals(1, result.addedVersions)
        assertEquals(1, result.addedPending)

        val snap = library.snapshot()
        assertEquals(2, snap.songs.size)
        val ame = snap.songs.first { it.song.title == "Ame no Theme" }
        assertEquals(listOf("v1", "v2"), ame.versions.map { it.label })
        assertEquals(1, snap.pending.size)
        assertEquals("audio_999.mp3", snap.pending[0].fileName)

        // Re-importing the same files changes nothing (known URIs skipped).
        val again = library.importScanned(
            listOf(ScannedFile("uri://a1", "Ame no Theme.mp3", null, 60_000, 1_000))
        )
        assertEquals(0, again.addedSongs + again.addedVersions + again.addedPending)
    }

    @Test
    fun resolvePendingAsNewSongAndOntoExistingSong() {
        library.importScanned(
            listOf(
                ScannedFile("uri://a1", "Ame no Theme.mp3", null, 60_000, 1_000),
                ScannedFile("uri://x1", "audio_999.mp3", null, 10_000, 4_000),
                ScannedFile("uri://x2", "track01.mp3", null, 10_000, 5_000),
            )
        )
        var snap = library.snapshot()
        assertEquals(2, snap.pending.size)
        val ameId = snap.songs.first().song.id

        // Paste lyrics in 入れる, then bundle onto the existing song.
        val p1 = snap.pending.first { it.fileName == "audio_999.mp3" }
        library.setPendingText(p1.id, "貼った歌詞", "貼ったプロンプト")
        library.resolvePending(p1.id, ameId)
        snap = library.snapshot()
        assertEquals(1, snap.pending.size)
        val ame = snap.song(ameId)!!
        assertEquals(2, ame.versions.size)
        assertEquals("貼った歌詞", ame.song.lyrics)
        assertEquals("貼ったプロンプト", ame.song.prompt)

        // The other one becomes a brand-new song.
        val p2 = snap.pending.first()
        library.resolvePending(p2.id, null, title = "新しい曲")
        snap = library.snapshot()
        assertTrue(snap.pending.isEmpty())
        assertNotNull(snap.songs.firstOrNull { it.song.title == "新しい曲" })
    }

    @Test
    fun unbundleVersionReturnsToInboxAndCanRebundle() {
        library.importScanned(
            listOf(
                ScannedFile("uri://a1", "Ame no Theme.mp3", null, 60_000, 1_000),
                ScannedFile("uri://a2", "Ame no Theme v2.mp3", null, 62_000, 2_000),
            )
        )
        var snap = library.snapshot()
        val ame = snap.songs.first()
        assertEquals(2, ame.versions.size)
        val v2 = ame.versions.first { it.label == "v2" }

        // Mis-bundle fix (R2-01): take v2 off the song; it lands in 入れる.
        assertTrue(library.unbundleVersion(v2.id))
        snap = library.snapshot()
        assertEquals(listOf("v1"), snap.song(ame.song.id)!!.versions.map { it.label })
        assertEquals(1, snap.pending.size)
        assertEquals("uri://a2", snap.pending[0].uri)
        assertEquals("Ame no Theme v2.mp3", snap.pending[0].fileName)

        // And it can be bundled right back from the inbox.
        library.resolvePending(snap.pending[0].id, ame.song.id)
        snap = library.snapshot()
        assertTrue(snap.pending.isEmpty())
        assertEquals(2, snap.song(ame.song.id)!!.versions.size)
    }

    @Test
    fun unbundlingLastVersionRemovesSongAndClearsResume() {
        library.importScanned(
            listOf(ScannedFile("uri://a1", "Ame no Theme.mp3", null, 60_000, 1_000))
        )
        var snap = library.snapshot()
        val song = snap.songs.first()
        val only = song.versions.first()
        library.saveResume(song.song.id, only.id, 9_000)

        assertFalse(library.unbundleVersion("ver-does-not-exist"))
        assertTrue(library.unbundleVersion(only.id))
        snap = library.snapshot()
        assertTrue(snap.songs.isEmpty())
        assertEquals(1, snap.pending.size)
        assertEquals(null, snap.resume)
    }

    @Test
    fun samplesRetireOnceARealSongArrives() {
        // F16 (minimal audit): stand-ins carrying the real sample ids —
        // the retirement contract is keyed on SampleData's id prefixes.
        library.addSongWithVersion(
            Song("song-sample-ame", "サンプル曲", "サンプル曲", 1_000),
            SongVersion("ver-sample-ame-1", "song-sample-ame", "v1", "file:///sample.wav", "sample.wav", 10_000),
        )
        library.addPending(PendingItem("pen-sample-yoru", "file:///night.wav", "night.wav", 10_000, 2_000))
        library.saveResume("song-sample-ame", "ver-sample-ame-1", 5_000)

        // Samples alone: nothing retires (the first run must stay full).
        assertFalse(library.retireSamplesIfRealSongsExist())
        assertEquals(1, library.snapshot().songs.size)
        assertEquals(1, library.snapshot().pending.size)

        // A real song arrives: samples leave the shelf, the inbox and
        // the resume point; the real song is untouched.
        library.importScanned(
            listOf(ScannedFile("uri://real", "Real Song.mp3", null, 60_000, 3_000))
        )
        assertTrue(library.retireSamplesIfRealSongsExist())
        val snap = library.snapshot()
        assertEquals(1, snap.songs.size)
        assertEquals("Real Song", snap.songs.first().song.title)
        assertTrue(snap.pending.isEmpty())
        assertEquals(null, snap.resume)
        // Idempotent: a second pass changes nothing.
        assertFalse(library.retireSamplesIfRealSongsExist())
    }

    @Test
    fun setSongTextOnShelvedSongSticks() {
        // R2-03: a song already on the shelf can gain lyrics/prompt and
        // generation info after the fact.
        library.importScanned(
            listOf(ScannedFile("uri://a1", "Ame no Theme.mp3", null, 60_000, 1_000))
        )
        val id = library.snapshot().songs.first().song.id
        library.setSongText(id, "あと付け歌詞", "あと付けプロンプト", "Suno", "v4")
        val song = library.snapshot().song(id)!!.song
        assertEquals("あと付け歌詞", song.lyrics)
        assertEquals("あと付けプロンプト", song.prompt)
        assertEquals("Suno", song.service)
        assertEquals("v4", song.model)
    }

    @Test
    fun starAndResumeRoundTrip() {
        library.importScanned(
            listOf(ScannedFile("uri://a1", "Ame no Theme.mp3", null, 60_000, 1_000))
        )
        var snap = library.snapshot()
        val song = snap.songs.first()
        assertFalse(song.song.starred)

        library.setStarred(song.song.id, true)
        library.saveResume(song.song.id, song.versions.first().id, 42_000)
        snap = library.snapshot()
        assertTrue(snap.song(song.song.id)!!.song.starred)
        assertNotNull(snap.resume)
        assertEquals(song.song.id, snap.resume!!.songId)
        assertEquals(42_000L, snap.resume!!.positionMs)
    }

    @Test
    fun sleepTimerMath() {
        assertEquals(1_900_000L, SleepTimer.deadlineMs(1_000_000L, 15))
        assertTrue(SleepTimer.isDue(2_000_000L, 1_900_000L))
        assertFalse(SleepTimer.isDue(1_000_000L, 1_900_000L))
        assertEquals(listOf(5, 10, 15, 30, 60), SleepTimer.OPTIONS_MINUTES)
        assertEquals(90_000L, SleepTimer.remainingMs(1_000_000L, 1_090_000L))
        assertEquals(0L, SleepTimer.remainingMs(2_000_000L, 1_090_000L))
        assertEquals("あと1:30で止まる", SleepTimer.activeLabel(1_000_000L, 1_090_000L))
        assertEquals("この曲の終わりで止まる", SleepTimer.activeLabel(1_000_000L, null, endOfTrack = true))
        assertEquals("スリープタイマー", SleepTimer.activeLabel(1_000_000L, null, endOfTrack = false))
    }

    @Test
    fun renameSongChangesTitleButNotBaseKey() {
        // #24 (v0.9.0): the title becomes editable; the bundling key must
        // not move, or future versions would stop matching this song.
        library.importScanned(
            listOf(ScannedFile("uri://a1", "Ame no Theme.mp3", null, 60_000, 1_000))
        )
        val song = library.snapshot().songs.single().song
        library.renameSong(song.id, " 雨のテーマ ")
        val renamed = library.snapshot().songs.single().song
        assertEquals("雨のテーマ", renamed.title)
        assertEquals(song.baseKey, renamed.baseKey)
        // A blank title is refused (the old title stays).
        library.renameSong(song.id, "  ")
        assertEquals("雨のテーマ", library.snapshot().songs.single().song.title)
    }

    @Test
    fun deleteSongRemovesRowsAndBlocksReimport() {
        // #25 (v0.9.0): delete removes the song, its versions, the resume
        // point and its history — and the same URIs never come back,
        // because every version URI joins the ignore list. The real
        // files are not touched (the app holds references only).
        library.importScanned(
            listOf(
                ScannedFile("uri://a1", "Ame no Theme.mp3", null, 60_000, 1_000),
                ScannedFile("uri://a2", "Ame no Theme v2.mp3", null, 62_000, 2_000),
                ScannedFile("uri://b1", "Eki Mae.mp3", "Eki Mae", 50_000, 3_000),
            )
        )
        val ame = library.snapshot().songs.first { it.song.title == "Ame no Theme" }
        val ameVersion = ame.versions.first()
        library.saveResume(ame.song.id, ameVersion.id, 12_000)
        library.recordPlay(ame.song.id, ameVersion.id, 5_000)

        library.deleteSong(ame.song.id)
        val snap = library.snapshot()
        assertEquals(1, snap.songs.size)
        assertEquals("Eki Mae", snap.songs.single().song.title)
        assertEquals(null, snap.resume)
        assertTrue(snap.history.isEmpty())

        // Re-importing the deleted files brings nothing back.
        val again = library.importScanned(
            listOf(
                ScannedFile("uri://a1", "Ame no Theme.mp3", null, 60_000, 1_000),
                ScannedFile("uri://a2", "Ame no Theme v2.mp3", null, 62_000, 2_000),
            )
        )
        assertEquals(0, again.addedSongs + again.addedVersions + again.addedPending)
        assertEquals(1, library.snapshot().songs.size)
    }

    @Test
    fun discardPendingRemovesItemAndBlocksReimport() {
        // #25 (v0.9.0): discarding an inbox item is final for the app —
        // the file is not re-imported on the next scan.
        library.importScanned(
            listOf(ScannedFile("uri://x1", "audio_999.mp3", null, 10_000, 4_000))
        )
        val item = library.snapshot().pending.single()
        library.discardPending(item.id)
        assertTrue(library.snapshot().pending.isEmpty())
        val again = library.importScanned(
            listOf(ScannedFile("uri://x1", "audio_999.mp3", null, 10_000, 4_000))
        )
        assertEquals(0, again.addedPending)
        assertTrue(library.snapshot().pending.isEmpty())
    }

    @Test
    fun recordPlayBuildsNewestFirstHistoryWithCollapseAndCap() {
        // #23 (v0.9.0): history is newest-first; consecutive plays of
        // the same song collapse into one entry; the store caps it.
        library.importScanned(
            listOf(
                ScannedFile("uri://a1", "Ame no Theme.mp3", null, 60_000, 1_000),
                ScannedFile("uri://b1", "Eki Mae.mp3", "Eki Mae", 50_000, 3_000),
            )
        )
        val snap0 = library.snapshot()
        val ame = snap0.songs.first { it.song.title == "Ame no Theme" }
        val eki = snap0.songs.first { it.song.title == "Eki Mae" }
        library.recordPlay(ame.song.id, ame.versions.first().id, 1_000)
        library.recordPlay(ame.song.id, ame.versions.first().id, 2_000) // collapses
        library.recordPlay(eki.song.id, eki.versions.first().id, 3_000)
        val history = library.snapshot().history
        assertEquals(2, history.size)
        assertEquals(eki.song.id, history[0].songId)
        assertEquals(3_000L, history[0].playedAtMs)
        assertEquals(ame.song.id, history[1].songId)
        assertEquals(2_000L, history[1].playedAtMs) // the later play wins

        // Cap: alternating plays never grow past HISTORY_CAP.
        repeat(80) { i ->
            val s = if (i % 2 == 0) ame else eki
            library.recordPlay(s.song.id, s.versions.first().id, 10_000L + i)
        }
        assertEquals(
            com.taigashinohara.amateurmusic.data.LibraryDao.HISTORY_CAP,
            library.snapshot().history.size,
        )
    }

    @Test
    fun sleepTimerLabelCarriesNoOperationHint() {
        // Minimal audit W4/R10: the set-state label is the state alone;
        // the old （タップで変更） re-explanation is gone.
        assertEquals("スリープタイマー", SleepTimer.label(null))
        assertEquals("この曲の終わりで止まる", SleepTimer.label(SleepTimer.END_OF_TRACK))
        assertEquals("あと15分で止まる", SleepTimer.label(15))
        assertEquals("あと60分で止まる", SleepTimer.label(60))
    }

    @Test
    fun clearIgnoredRecoversDeletedAndDiscardedFiles() {
        library.importScanned(
            listOf(
                ScannedFile("uri://a1", "Midnight_Neon_v1.mp3", "Midnight_Neon_v1", 60_000, 1_000),
                ScannedFile("uri://a2", "Midnight_Neon_v2.mp3", "Midnight_Neon_v2", 62_000, 2_000),
                ScannedFile("uri://x1", "audio_999.mp3", null, 10_000, 3_000),
            )
        )
        val snap0 = library.snapshot()
        assertEquals("Midnight_Neon", snap0.songs.single().song.title)
        assertEquals(0, library.ignoredCount())

        library.deleteSong(snap0.songs.single().song.id)
        library.discardPending(snap0.pending.single().id)
        assertEquals(3, library.ignoredCount())

        val cleared = library.clearIgnored()
        assertEquals(3, cleared)
        assertEquals(0, library.ignoredCount())

        val reimported = library.importScanned(
            listOf(
                ScannedFile("uri://a1", "Midnight_Neon_v1.mp3", "Midnight_Neon_v1", 60_000, 1_000),
                ScannedFile("uri://x1", "audio_999.mp3", null, 10_000, 3_000),
            )
        )
        assertEquals(1, reimported.addedSongs)
        assertEquals(1, reimported.addedPending)
    }

    @Test
    fun unbundleVersionPreservesLyricsPromptServiceModelAndTitle() {
        library.importScanned(
            listOf(ScannedFile("uri://a1", "Ame no Theme.mp3", null, 60_000, 1_000))
        )
        val song = library.snapshot().songs.single()
        library.renameSong(song.song.id, "雨の日のテーマ")
        library.setSongText(song.song.id, "傘の下で", "lo-fi rain", "Suno", "v4.5")

        assertTrue(library.unbundleVersion(song.versions.single().id))
        val pending = library.snapshot().pending.single()
        assertEquals("雨の日のテーマ", pending.title)
        assertEquals("傘の下で", pending.lyrics)
        assertEquals("lo-fi rain", pending.prompt)
        assertEquals("Suno", pending.service)
        assertEquals("v4.5", pending.model)

        // Resolving back as a new song restores all carried metadata.
        library.resolvePending(pending.id, null)
        val restored = library.snapshot().songs.single().song
        assertEquals("雨の日のテーマ", restored.title)
        assertEquals("傘の下で", restored.lyrics)
        assertEquals("lo-fi rain", restored.prompt)
        assertEquals("Suno", restored.service)
        assertEquals("v4.5", restored.model)
    }

    @Test
    fun setPendingTextStoresOptionalTitleServiceModel() {
        library.importScanned(
            listOf(ScannedFile("uri://x1", "audio_999.mp3", null, 10_000, 1_000))
        )
        val p = library.snapshot().pending.single()
        library.setPendingText(p.id, "歌詞", "プロンプト", title = "仮タイトル", service = "Udio", model = "v1.5")
        library.resolvePending(p.id, null)
        val song = library.snapshot().songs.single().song
        assertEquals("仮タイトル", song.title)
        assertEquals("歌詞", song.lyrics)
        assertEquals("プロンプト", song.prompt)
        assertEquals("Udio", song.service)
        assertEquals("v1.5", song.model)
    }
}
