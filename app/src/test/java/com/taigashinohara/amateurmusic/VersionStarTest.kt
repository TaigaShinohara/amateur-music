package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.data.JsonLibraryDao
import com.taigashinohara.amateurmusic.data.Library
import com.taigashinohara.amateurmusic.data.LibraryStore
import com.taigashinohara.amateurmusic.data.LoadOutcome
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.playback.versionToPlay
import com.taigashinohara.amateurmusic.ui.SheetItem
import com.taigashinohara.amateurmusic.ui.SheetItems
import com.taigashinohara.amateurmusic.ui.SheetState
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Stars belong to versions: what plays, what survives, what old files become. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VersionStarTest {

    private fun Library.addSong(id: String, versions: Int) = apply {
        for (n in 1..versions) {
            addSongWithVersion(
                Song(id, "曲$id", "曲$id", 1_000),
                SongVersion("$id-v$n", id, "v$n", "uri://$id/$n", "$id-$n.mp3", 60_000),
            )
        }
    }

    private fun Library.starred(songId: String) =
        snapshot().song(songId)!!.versions.filter { it.starred }.map { it.label }

    @Test
    fun theStarredVersionPlaysInsteadOfTheNewest() {
        val lib = Library(LibraryStore.inMemory()).addSong("a", 3)
        assertEquals("v3", lib.snapshot().versionToPlay("a")!!.label)
        lib.setStarred("a-v1", true)
        assertEquals("v1", lib.snapshot().versionToPlay("a")!!.label)
        lib.setStarred("a-v2", true)
        assertEquals("the newest of the starred ones", "v2", lib.snapshot().versionToPlay("a")!!.label)
        // Continuing where one left off still wins.
        lib.saveResume("a", "a-v3", 5_000)
        assertEquals("v3", lib.snapshot().versionToPlay("a")!!.label)
    }

    @Test
    fun aSongIsKeptWhileAnyVersionIsStarred() {
        val lib = Library(LibraryStore.inMemory()).addSong("a", 2)
        lib.setStarredVersions("a", setOf("a-v1", "a-v2"))
        lib.setStarred("a-v2", false)
        assertTrue(lib.snapshot().song("a")!!.starred)
        lib.setStarredVersions("a", emptySet())
        assertFalse(lib.snapshot().song("a")!!.starred)
    }

    @Test
    fun theStarSurvivesUnbundlingAndShelvingAgain() {
        val lib = Library(LibraryStore.inMemory()).addSong("a", 2)
        lib.setStarred("a-v1", true)
        lib.unbundleVersion("a-v1")
        assertFalse(lib.snapshot().song("a")!!.starred)
        lib.resolvePending(lib.snapshot().pending.single().id, "a")
        assertEquals(listOf("uri://a/1"), lib.snapshot().song("a")!!.versions.filter { it.starred }.map { it.uri })
    }

    /** What the app wrote before 0.16.0: the star on the song only. */
    private fun asOldFormat(json: String, starredSongs: Set<String>): String {
        val root = JSONObject(json)
        val songs = root.getJSONArray("songs")
        for (i in 0 until songs.length()) {
            songs.getJSONObject(i).let { it.put("starred", it.getString("id") in starredSongs) }
        }
        val versions = root.getJSONArray("versions")
        for (i in 0 until versions.length()) versions.getJSONObject(i).remove("starred")
        return root.toString()
    }

    @Test
    fun anOldFilesSongStarMovesToItsNewestVersionOnce() {
        val dir = java.nio.file.Files.createTempDirectory("version-star").toFile()
        val file = File(dir, "lib.json")
        val old = Library(LibraryStore.inMemory()).addSong("a", 10).addSong("b", 2).exportJson()
        file.writeText(asOldFormat(old, setOf("a")))

        val dao = JsonLibraryDao(file)
        assertEquals(LoadOutcome.LOADED, dao.loadOutcome)
        val lib = Library(dao)
        assertEquals(listOf("v10"), lib.starred("a"))
        assertEquals(emptyList<String>(), lib.starred("b"))

        lib.setStarred("a-v10", false)
        lib.setStarred("a-v2", true)
        assertEquals("not moved again", listOf("v2"), Library(JsonLibraryDao(file)).starred("a"))
        lib.setStarred("a-v2", false)
        assertEquals(emptyList<String>(), Library(JsonLibraryDao(file)).starred("a"))
        dir.deleteRecursively()
    }

    @Test
    fun exportsCarryVersionStars_andOldExportsImport() {
        val lib = Library(LibraryStore.inMemory()).addSong("a", 3)
        lib.setStarred("a-v2", true)
        val json = lib.exportJson()
        val copy = Library(LibraryStore.inMemory())
        assertTrue(copy.importJson(json))
        assertEquals(listOf("v2"), copy.starred("a"))
        // Older versions of the app require the song-level flag.
        assertTrue(JSONObject(json).getJSONArray("songs").getJSONObject(0).getBoolean("starred"))

        assertTrue(copy.importJson(asOldFormat(json, setOf("a"))))
        assertEquals(listOf("v3"), copy.starred("a"))
    }

    @Test
    fun foldedLanesKeepTheSelectedAndTheStarredVersion() {
        val lib = Library(LibraryStore.inMemory()).addSong("a", 8)
        lib.setStarred("a-v2", true)
        val swv = lib.snapshot().song("a")!!
        val top = SheetItems.build(
            SheetState(
                song = swv.song, swv = swv, current = swv.versions[3], isPlaying = false,
                positionMs = 0, sheetTab = 0, sleepLabel = "", queueEntries = emptyList(),
                historyEntries = emptyList(), shuffleOn = false, reorderEnabled = false,
                repeatMode = 0, speed = 1f, artworkBitmap = null, lrcLines = null, lrcIndex = -1,
            ),
            playedExpanded = false,
        ).first() as SheetItem.Top
        assertEquals(listOf("v8", "v4", "v2"), top.data.lanes.map { it.version.label })
        assertEquals(5, top.data.hiddenLanes)
    }
}
