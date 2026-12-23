package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.data.HistoryEntity
import com.taigashinohara.amateurmusic.data.JsonLibraryDao
import com.taigashinohara.amateurmusic.data.LoadOutcome
import com.taigashinohara.amateurmusic.data.ResumeEntity
import com.taigashinohara.amateurmusic.data.SongEntity
import com.taigashinohara.amateurmusic.data.VersionEntity
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Library-loss paths: an unreadable store file is quarantined (never
 * overwritten), the last good `.bak` is restored, and the high-frequency
 * resume/history data lives in its own file so a position save does not
 * rewrite the lyrics-heavy library file.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StoreRecoveryTest {

    private fun song(id: String) = SongEntity(
        id = id, title = "曲$id", baseKey = "曲$id", createdAtMs = 1_000,
        starred = true, heard = false, lyrics = "歌詞$id", prompt = "p",
        service = "Suno", model = "v4",
    )

    private fun version(id: String, songId: String) = VersionEntity(
        id = id, songId = songId, label = "v1", uri = "content://x/$id",
        fileName = "$id.mp3", durationMs = 60_000, format = "mp3", artist = "Artist",
    )

    private fun tmpDir(): File = java.nio.file.Files.createTempDirectory("store-recovery").toFile()

    @Test
    fun corruptMainIsQuarantinedAndTheBackupRestored() {
        val dir = tmpDir()
        val file = File(dir, "lib.json")
        val dao = JsonLibraryDao(file)
        dao.upsertSong(song("a"))            // write 1
        dao.upsertSong(song("b"))            // write 2: .bak now holds write 1
        file.writeText("{ this is not json")  // simulate corruption

        val reloaded = JsonLibraryDao(file)
        assertEquals(LoadOutcome.RECOVERED_FROM_BACKUP, reloaded.loadOutcome)
        assertEquals("backup = the previous good write", listOf("a"), reloaded.songs().map { it.id })
        val quarantined = reloaded.quarantinedFile
        assertNotNull(quarantined)
        assertTrue(quarantined!!.name.contains(".corrupt-"))
        assertEquals("{ this is not json", quarantined.readText())
        // And the recovered library is written back as a healthy main file.
        assertEquals(listOf("a"), JsonLibraryDao(file).songs().map { it.id })
        dir.deleteRecursively()
    }

    @Test
    fun corruptMainWithNoBackupStartsEmptyButKeepsTheBadFile() {
        val dir = tmpDir()
        val file = File(dir, "lib.json")
        file.writeText("garbage")
        val dao = JsonLibraryDao(file)
        assertEquals(LoadOutcome.STARTED_EMPTY_AFTER_CORRUPTION, dao.loadOutcome)
        assertEquals(0, dao.songCount())
        // The next mutation must not destroy the evidence.
        dao.upsertSong(song("n"))
        val q = dao.quarantinedFile
        assertNotNull(q)
        assertEquals("garbage", q!!.readText())
        assertEquals(listOf("n"), JsonLibraryDao(file).songs().map { it.id })
        dir.deleteRecursively()
    }

    @Test
    fun emptyOrTruncatedFileCountsAsCorrupt() {
        val dir = tmpDir()
        val file = File(dir, "lib.json")
        file.writeText("")
        assertEquals(LoadOutcome.STARTED_EMPTY_AFTER_CORRUPTION, JsonLibraryDao(file).loadOutcome)
        dir.deleteRecursively()
    }

    @Test
    fun structurallyBrokenJsonIsNotAHalfLoadedLibrary() {
        val dir = tmpDir()
        val file = File(dir, "lib.json")
        val dao = JsonLibraryDao(file)
        dao.upsertSong(song("a"))
        dao.upsertSong(song("b"))
        // Valid JSON, but a song row lacks required fields.
        file.writeText("""{"songs":[{"id":"x"}],"versions":[]}""")
        val reloaded = JsonLibraryDao(file)
        assertEquals(LoadOutcome.RECOVERED_FROM_BACKUP, reloaded.loadOutcome)
        assertEquals(listOf("a"), reloaded.songs().map { it.id })
        dir.deleteRecursively()
    }

    @Test
    fun missingMainWithABackupIsRecovered() {
        val dir = tmpDir()
        val file = File(dir, "lib.json")
        val dao = JsonLibraryDao(file)
        dao.upsertSong(song("a"))
        dao.upsertSong(song("b"))
        assertTrue(file.delete()) // crash between replace steps
        val reloaded = JsonLibraryDao(file)
        assertEquals(LoadOutcome.RECOVERED_FROM_BACKUP, reloaded.loadOutcome)
        assertEquals(listOf("a"), reloaded.songs().map { it.id })
        dir.deleteRecursively()
    }

    @Test
    fun writesLeaveNoTempFilesAndAreReadBackExactly() {
        val dir = tmpDir()
        val file = File(dir, "lib.json")
        val dao = JsonLibraryDao(file)
        dao.upsertSong(song("a"))
        dao.upsertVersion(version("va", "a"))
        assertFalse(File(dir, "lib.json.tmp").exists())
        val reloaded = JsonLibraryDao(file)
        assertEquals(LoadOutcome.LOADED, reloaded.loadOutcome)
        assertEquals("Artist", reloaded.versions().single().artist)
        assertEquals("歌詞a", reloaded.songs().single().lyrics)
        dir.deleteRecursively()
    }

    @Test
    fun positionSavesDoNotRewriteTheLibraryFile() {
        val dir = tmpDir()
        val file = File(dir, "lib.json")
        val dao = JsonLibraryDao(file)
        dao.upsertSong(song("a"))
        val before = file.readText()
        val stamp = file.lastModified()
        dao.upsertResume(ResumeEntity(songId = "a", versionId = "va", positionMs = 12_000))
        dao.addHistory(HistoryEntity("a", "va", 5_000))
        assertEquals("library file untouched by resume/history", before, file.readText())
        assertEquals(stamp, file.lastModified())
        val state = File(dir, "lib-state.json")
        assertTrue(state.exists())
        // ...yet everything comes back after a restart.
        val reloaded = JsonLibraryDao(file)
        assertEquals(12_000L, reloaded.resume()?.positionMs)
        assertEquals(1, reloaded.history().size)
        dir.deleteRecursively()
    }

    @Test
    fun aStoreWrittenBeforeTheSplitMigratesItsResumeAndHistory() {
        val dir = tmpDir()
        val file = File(dir, "lib.json")
        file.writeText(
            """{"songs":[],"versions":[],"pending":[],
               "resume":{"songId":"a","versionId":"va","positionMs":7000},
               "history":[{"songId":"a","versionId":"va","playedAtMs":9}],
               "ignored":[]}""",
        )
        val dao = JsonLibraryDao(file)
        assertEquals(7_000L, dao.resume()?.positionMs)
        assertEquals(1, dao.history().size)
        assertTrue("migrated into the state file", File(dir, "lib-state.json").exists())
        dir.deleteRecursively()
    }

    @Test
    fun exportThenImportRoundTripsEverythingAndKeepsAPreImportCopy() {
        val dir = tmpDir()
        val src = JsonLibraryDao(File(dir, "a.json"))
        src.upsertSong(song("s1"))
        src.upsertVersion(version("v1", "s1"))
        src.upsertResume(ResumeEntity(songId = "s1", versionId = "v1", positionMs = 3_000))
        src.addHistory(HistoryEntity("s1", "v1", 42))
        src.addIgnoredUri("content://ignored")
        val exported = src.exportJson()

        val dstFile = File(dir, "b.json")
        val dst = JsonLibraryDao(dstFile)
        dst.upsertSong(song("old"))
        assertTrue(dst.importJson(exported))
        assertEquals(listOf("s1"), dst.songs().map { it.id })
        assertEquals(3_000L, dst.resume()?.positionMs)
        assertEquals(1, dst.history().size)
        assertEquals(setOf("content://ignored"), dst.ignoredUris())
        assertTrue(File(dir, "b.json.pre-import").exists())
        assertEquals(listOf("s1"), JsonLibraryDao(dstFile).songs().map { it.id })
        dir.deleteRecursively()
    }

    @Test
    fun importRefusesAFileThatIsNotALibraryAndChangesNothing() {
        val dir = tmpDir()
        val dao = JsonLibraryDao(File(dir, "a.json"))
        dao.upsertSong(song("keep"))
        assertFalse(dao.importJson("not json"))
        assertFalse(dao.importJson("""{"hello":"world"}"""))
        assertFalse(dao.importJson("""{"songs":[],"versions":"x"}"""))
        assertEquals(listOf("keep"), dao.songs().map { it.id })
        assertNull(dao.resume())
        dir.deleteRecursively()
    }
}
