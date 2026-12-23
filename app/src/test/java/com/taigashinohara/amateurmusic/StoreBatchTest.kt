package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.data.JsonLibraryDao
import com.taigashinohara.amateurmusic.data.PendingEntity
import com.taigashinohara.amateurmusic.data.SongEntity
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * OP-10 (operability review v1): multi-row operations persist ONCE.
 * Through v0.9.0 every upsert rewrote the entire JSON store (lyrics
 * and prompts included); an import of N files was N full rewrites on
 * the io thread the play path also needed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StoreBatchTest {

    private fun song(id: String) = SongEntity(
        id = id, title = "曲$id", baseKey = "曲$id", createdAtMs = 1_000,
        starred = false, heard = false, lyrics = "歌詞", prompt = "",
        service = "", model = "",
    )

    @Test
    fun batchDefersWritesAndPersistsOnceAtExit() {
        val dir = java.nio.file.Files.createTempDirectory("store-batch").toFile()
        val file = File(dir, "library.json")
        val dao = JsonLibraryDao(file)
        dao.batched {
            dao.upsertSong(song("a"))
            dao.upsertSong(song("b"))
            // Inside the batch nothing has reached the disk yet.
            assertFalse("no write during batch", file.exists())
        }
        assertTrue("written at batch exit", file.exists())
        // And the single write carries BOTH rows.
        val reloaded = JsonLibraryDao(file)
        assertEquals(listOf("a", "b"), reloaded.songs().map { it.id }.sorted())
        dir.deleteRecursively()
    }

    @Test
    fun unbatchedWritesAreImmediate() {
        val dir = java.nio.file.Files.createTempDirectory("store-plain").toFile()
        val file = File(dir, "library.json")
        val dao = JsonLibraryDao(file)
        dao.upsertSong(song("a"))
        assertTrue("single mutation writes through", file.exists())
        assertEquals(1, JsonLibraryDao(file).songCount())
        dir.deleteRecursively()
    }

    @Test
    fun nestedBatchesWriteOnlyAtTheOuterExit() {
        val dir = java.nio.file.Files.createTempDirectory("store-nested").toFile()
        val file = File(dir, "library.json")
        val dao = JsonLibraryDao(file)
        dao.batched {
            dao.upsertSong(song("a"))
            dao.batched {
                dao.upsertSong(song("b"))
            }
            assertFalse("inner exit must not write", file.exists())
        }
        assertTrue("outer exit writes", file.exists())
        assertEquals(2, JsonLibraryDao(file).songCount())
        dir.deleteRecursively()
    }

    @Test
    fun clearIgnoredUrisAndPendingMetadataPersistAcrossReload() {
        val dir = java.nio.file.Files.createTempDirectory("store-recovery").toFile()
        val file = File(dir, "library.json")
        val dao = JsonLibraryDao(file)
        dao.addIgnoredUri("uri://deleted-1")
        dao.addIgnoredUri("uri://deleted-2")
        dao.upsertPending(
            PendingEntity(
                id = "pen-1", uri = "uri://p1", fileName = "take.mp3",
                durationMs = 10_000, dateMs = 1_000, suggestedSongId = null,
                lyrics = "歌詞", prompt = "プロンプト",
                title = "曲名", service = "Suno", model = "v4",
            )
        )
        assertEquals(2, JsonLibraryDao(file).ignoredUris().size)
        val reloadedPending = JsonLibraryDao(file).pending().single()
        assertEquals("曲名", reloadedPending.title)
        assertEquals("Suno", reloadedPending.service)
        assertEquals("v4", reloadedPending.model)

        assertEquals(2, dao.clearIgnoredUris())
        assertTrue(JsonLibraryDao(file).ignoredUris().isEmpty())
        dir.deleteRecursively()
    }
}
