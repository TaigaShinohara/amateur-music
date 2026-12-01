package com.taigashinohara.amateurmusic

import android.content.Context
import org.robolectric.RuntimeEnvironment
import com.taigashinohara.amateurmusic.data.Bundler
import com.taigashinohara.amateurmusic.data.Library
import com.taigashinohara.amateurmusic.data.LibraryDb
import com.taigashinohara.amateurmusic.data.ScannedFile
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
}

/** Full state transitions: import -> bundle -> resolve -> star -> resume. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryFlowTest {

    private lateinit var library: Library

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication<Context>()
        library = Library(LibraryDb.inMemory(context).dao())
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
        assertEquals(listOf(15, 30, 60), SleepTimer.OPTIONS_MINUTES)
    }
}
