package com.taigashinohara.amateurmusic.data

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/*
 * Storage note: SPEC_v1 names Room for the on-device store. Room 2.6.1's
 * annotation processor cannot read Kotlin 2.4 metadata in this build
 * environment (kotlinx-metadata max 2.0.0), so the same LibraryDao contract
 * is implemented here directly: all data stays on the device, in one JSON
 * file under filesDir, written through on every mutation. No network, no
 * external storage.
 */

data class SongEntity(
    val id: String,
    val title: String,
    val baseKey: String,
    val createdAtMs: Long,
    val starred: Boolean,
    val heard: Boolean,
    val lyrics: String,
    val prompt: String,
    val service: String,
    val model: String,
)

data class VersionEntity(
    val id: String,
    val songId: String,
    val label: String,
    val uri: String,
    val fileName: String,
    val durationMs: Long,
    val format: String,
)

data class PendingEntity(
    val id: String,
    val uri: String,
    val fileName: String,
    val durationMs: Long,
    val dateMs: Long,
    val suggestedSongId: String?,
    val lyrics: String,
    val prompt: String,
    val title: String = "",
    val service: String = "",
    val model: String = "",
)

data class ResumeEntity(
    val id: Int = 1,
    val songId: String,
    val versionId: String,
    val positionMs: Long,
)

data class HistoryEntity(
    val songId: String,
    val versionId: String,
    val playedAtMs: Long,
)

interface LibraryDao {
    fun songs(): List<SongEntity>
    fun versions(): List<VersionEntity>
    fun pending(): List<PendingEntity>
    fun resume(): ResumeEntity?
    fun upsertSong(song: SongEntity)
    fun upsertVersion(version: VersionEntity)
    fun upsertPending(item: PendingEntity)
    fun upsertResume(resume: ResumeEntity)
    fun updateSong(song: SongEntity)
    fun updatePending(item: PendingEntity)
    fun deletePending(id: String)
    fun deleteVersion(id: String)
    fun deleteSong(id: String)
    fun clearResume()
    fun songCount(): Int

    /** Play history, newest first (baseline check #23). */
    fun history(): List<HistoryEntity>

    /** Prepends one play; consecutive plays of the same song collapse
     *  into the newest entry, and the list is capped at [HISTORY_CAP]. */
    fun addHistory(entry: HistoryEntity)
    fun clearHistoryForSong(songId: String)

    /** URIs the user removed from the app (delete / discard, v0.9.0):
     *  the importer must never bring them back. The real files are NOT
     *  deleted — see Library.deleteSong for the reasoning. */
    fun ignoredUris(): Set<String>
    fun addIgnoredUri(uri: String)
    fun clearIgnoredUris(): Int

    /**
     * Runs [block] as one write batch (OP-10): a multi-row operation
     * (an import of N files, a delete with its ignore-list entries)
     * persists ONCE at the end instead of rewriting the whole JSON
     * file per row. The in-memory state is identical either way; only
     * the disk writes coalesce. Default: no batching.
     */
    fun <T> batched(block: () -> T): T = block()

    companion object {
        const val HISTORY_CAP = 50
    }
}

/** Write-through JSON store. [file] == null keeps everything in memory. */
class JsonLibraryDao(private val file: File?) : LibraryDao {

    private val songs = mutableListOf<SongEntity>()
    private val versions = mutableListOf<VersionEntity>()
    private val pending = mutableListOf<PendingEntity>()
    private var resume: ResumeEntity? = null
    private val history = mutableListOf<HistoryEntity>()
    private val ignored = mutableSetOf<String>()

    /** OP-10: while > 0, persist() is deferred; the outermost batch
     *  exit performs the one write. */
    private var batchDepth = 0

    @Synchronized
    override fun <T> batched(block: () -> T): T {
        batchDepth++
        try {
            return block()
        } finally {
            batchDepth--
            if (batchDepth == 0) persist()
        }
    }

    init {
        if (file != null && file.exists()) {
            try {
                load(JSONObject(file.readText()))
            } catch (_: Exception) {
                // A corrupt store must never crash the app; start clean.
            }
        }
    }

    @Synchronized
    override fun songs(): List<SongEntity> = songs.sortedByDescending { it.createdAtMs }

    @Synchronized
    override fun versions(): List<VersionEntity> = versions.toList()

    @Synchronized
    override fun pending(): List<PendingEntity> = pending.sortedByDescending { it.dateMs }

    @Synchronized
    override fun resume(): ResumeEntity? = resume

    @Synchronized
    override fun upsertSong(song: SongEntity) {
        songs.removeAll { it.id == song.id }
        songs += song
        persist()
    }

    @Synchronized
    override fun upsertVersion(version: VersionEntity) {
        versions.removeAll { it.id == version.id }
        versions += version
        persist()
    }

    @Synchronized
    override fun upsertPending(item: PendingEntity) {
        pending.removeAll { it.id == item.id }
        pending += item
        persist()
    }

    @Synchronized
    override fun upsertResume(resume: ResumeEntity) {
        this.resume = resume
        persist()
    }

    @Synchronized
    override fun updateSong(song: SongEntity) = upsertSong(song)

    @Synchronized
    override fun updatePending(item: PendingEntity) = upsertPending(item)

    @Synchronized
    override fun deletePending(id: String) {
        pending.removeAll { it.id == id }
        persist()
    }

    @Synchronized
    override fun deleteVersion(id: String) {
        versions.removeAll { it.id == id }
        persist()
    }

    @Synchronized
    override fun deleteSong(id: String) {
        songs.removeAll { it.id == id }
        persist()
    }

    @Synchronized
    override fun clearResume() {
        resume = null
        persist()
    }

    @Synchronized
    override fun songCount(): Int = songs.size

    @Synchronized
    override fun history(): List<HistoryEntity> = history.toList()

    @Synchronized
    override fun addHistory(entry: HistoryEntity) {
        // Consecutive plays of the same song (skipping around inside one
        // listening session) are one history entry, not five.
        if (history.firstOrNull()?.songId == entry.songId) {
            history.removeAt(0)
        }
        history.add(0, entry)
        while (history.size > LibraryDao.HISTORY_CAP) {
            history.removeAt(history.lastIndex)
        }
        persist()
    }

    @Synchronized
    override fun clearHistoryForSong(songId: String) {
        if (history.removeAll { it.songId == songId }) persist()
    }

    @Synchronized
    override fun ignoredUris(): Set<String> = ignored.toSet()

    @Synchronized
    override fun addIgnoredUri(uri: String) {
        if (ignored.add(uri)) persist()
    }

    @Synchronized
    override fun clearIgnoredUris(): Int {
        val count = ignored.size
        if (count > 0) {
            ignored.clear()
            persist()
        }
        return count
    }

    private fun persist() {
        if (batchDepth > 0) return // the batch's exit writes once (OP-10)
        val f = file ?: return
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(toJson().toString())
            tmp.renameTo(f)
        } catch (_: Exception) {
            // Keep the in-memory state; the next mutation retries the write.
        }
    }

    private fun toJson(): JSONObject {
        val root = JSONObject()
        root.put("songs", JSONArray().apply {
            songs.forEach {
                put(JSONObject()
                    .put("id", it.id).put("title", it.title).put("baseKey", it.baseKey)
                    .put("createdAtMs", it.createdAtMs).put("starred", it.starred)
                    .put("heard", it.heard).put("lyrics", it.lyrics).put("prompt", it.prompt)
                    .put("service", it.service).put("model", it.model))
            }
        })
        root.put("versions", JSONArray().apply {
            versions.forEach {
                put(JSONObject()
                    .put("id", it.id).put("songId", it.songId).put("label", it.label)
                    .put("uri", it.uri).put("fileName", it.fileName)
                    .put("durationMs", it.durationMs).put("format", it.format))
            }
        })
        root.put("pending", JSONArray().apply {
            pending.forEach {
                put(JSONObject()
                    .put("id", it.id).put("uri", it.uri).put("fileName", it.fileName)
                    .put("durationMs", it.durationMs).put("dateMs", it.dateMs)
                    .put("suggestedSongId", it.suggestedSongId ?: JSONObject.NULL)
                    .put("lyrics", it.lyrics).put("prompt", it.prompt)
                    .put("title", it.title).put("service", it.service).put("model", it.model))
            }
        })
        resume?.let {
            root.put("resume", JSONObject()
                .put("songId", it.songId).put("versionId", it.versionId)
                .put("positionMs", it.positionMs))
        }
        root.put("history", JSONArray().apply {
            history.forEach {
                put(JSONObject()
                    .put("songId", it.songId).put("versionId", it.versionId)
                    .put("playedAtMs", it.playedAtMs))
            }
        })
        root.put("ignored", JSONArray().apply {
            ignored.forEach { put(it) }
        })
        return root
    }

    private fun load(root: JSONObject) {
        val sa = root.optJSONArray("songs") ?: JSONArray()
        for (i in 0 until sa.length()) {
            val o = sa.getJSONObject(i)
            songs += SongEntity(
                o.getString("id"), o.getString("title"), o.getString("baseKey"),
                o.getLong("createdAtMs"), o.getBoolean("starred"), o.getBoolean("heard"),
                o.optString("lyrics"), o.optString("prompt"),
                o.optString("service"), o.optString("model"),
            )
        }
        val va = root.optJSONArray("versions") ?: JSONArray()
        for (i in 0 until va.length()) {
            val o = va.getJSONObject(i)
            versions += VersionEntity(
                o.getString("id"), o.getString("songId"), o.getString("label"),
                o.getString("uri"), o.getString("fileName"),
                o.getLong("durationMs"), o.optString("format"),
            )
        }
        val pa = root.optJSONArray("pending") ?: JSONArray()
        for (i in 0 until pa.length()) {
            val o = pa.getJSONObject(i)
            pending += PendingEntity(
                o.getString("id"), o.getString("uri"), o.getString("fileName"),
                o.getLong("durationMs"), o.getLong("dateMs"),
                if (o.isNull("suggestedSongId")) null else o.optString("suggestedSongId"),
                o.optString("lyrics"), o.optString("prompt"),
                o.optString("title"), o.optString("service"), o.optString("model"),
            )
        }
        root.optJSONObject("resume")?.let {
            resume = ResumeEntity(
                songId = it.getString("songId"),
                versionId = it.getString("versionId"),
                positionMs = it.getLong("positionMs"),
            )
        }
        val ha = root.optJSONArray("history") ?: JSONArray()
        for (i in 0 until ha.length()) {
            val o = ha.getJSONObject(i)
            history += HistoryEntity(
                o.getString("songId"), o.getString("versionId"), o.getLong("playedAtMs"),
            )
        }
        val ia = root.optJSONArray("ignored") ?: JSONArray()
        for (i in 0 until ia.length()) {
            ignored += ia.getString(i)
        }
    }
}

object LibraryStore {
    fun create(context: Context): LibraryDao =
        JsonLibraryDao(File(context.applicationContext.filesDir, "amateur-library.json"))

    fun inMemory(): LibraryDao = JsonLibraryDao(null)
}

fun SongEntity.toModel() = Song(id, title, baseKey, createdAtMs, starred, heard, lyrics, prompt, service, model)
fun Song.toEntity() = SongEntity(id, title, baseKey, createdAtMs, starred, heard, lyrics, prompt, service, model)
fun VersionEntity.toModel() = SongVersion(id, songId, label, uri, fileName, durationMs, format)
fun SongVersion.toEntity() = VersionEntity(id, songId, label, uri, fileName, durationMs, format)
fun PendingEntity.toModel() = PendingItem(id, uri, fileName, durationMs, dateMs, suggestedSongId, lyrics, prompt, title, service, model)
fun PendingItem.toEntity() = PendingEntity(id, uri, fileName, durationMs, dateMs, suggestedSongId, lyrics, prompt, title, service, model)
fun HistoryEntity.toModel() = PlayHistoryEntry(songId, versionId, playedAtMs)
