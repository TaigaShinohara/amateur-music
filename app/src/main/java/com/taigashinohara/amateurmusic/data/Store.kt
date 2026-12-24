package com.taigashinohara.amateurmusic.data

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/*
 * Storage note: the spec names Room for the on-device store. Room 2.6.1's
 * annotation processor cannot read Kotlin 2.4 metadata in this build
 * environment (kotlinx-metadata max 2.0.0), so the same LibraryDao contract
 * is implemented here directly: all data stays on the device, under
 * filesDir. No network, no external storage.
 *
 * Two files, split by how often they change:
 *  - amateur-library.json        songs / versions / pending / ignored list
 *                                (lyrics and prompts make it large; it is
 *                                rewritten only on structural changes)
 *  - amateur-library-state.json  resume point + play history (rewritten
 *                                every few seconds while playing; small)
 * Writes are tmp -> fsync -> rename. The library file keeps a `.bak` of
 * its previous content; an unreadable file is moved aside to
 * `.corrupt-<timestamp>` (never overwritten) and the backup is tried.
 */

data class SongEntity(
    val id: String,
    val title: String,
    val baseKey: String,
    val createdAtMs: Long,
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
    val artist: String = "",
    val starred: Boolean = false,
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
    val artist: String = "",
    val starred: Boolean = false,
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

    /** Play history, newest first. */
    fun history(): List<HistoryEntity>

    /** Prepends one play; consecutive plays of the same song collapse
     *  into the newest entry, and the list is capped at [HISTORY_CAP]. */
    fun addHistory(entry: HistoryEntity)
    fun clearHistoryForSong(songId: String)

    /** URIs the user removed from the app (delete / discard):
     *  the importer must never bring them back. The real files are NOT
     *  deleted — see Library.deleteSong for the reasoning. */
    fun ignoredUris(): Set<String>
    fun addIgnoredUri(uri: String)
    fun clearIgnoredUris(): Int

    /** The song that owns [versionId], without copying the version list
     *  (called from the playback hot path). */
    fun songIdOfVersion(versionId: String): String?

    /** Whole library (including resume and history) as one JSON text:
     *  the format of the in-app 書き出し file. */
    fun exportJson(): String

    /** Replaces the whole library with [json] (an [exportJson] text).
     *  Returns false, changing nothing, when [json] is not a library. */
    fun importJson(json: String): Boolean

    /**
     * Runs [block] as one write batch: a multi-row operation (an import
     * of N files, a delete with its ignore-list entries) persists ONCE at
     * the end instead of rewriting the JSON file per row. The in-memory
     * state is identical either way; only the disk writes coalesce.
     * Default: no batching.
     */
    fun <T> batched(block: () -> T): T = block()

    companion object {
        const val HISTORY_CAP = 50
    }
}

/** How the store came up; exposed so callers and tests can tell. */
enum class LoadOutcome {
    /** No file yet: a fresh install. */
    FRESH,
    LOADED,
    /** The main file was unreadable; the `.bak` copy was restored. */
    RECOVERED_FROM_BACKUP,
    /** Unreadable and no usable backup: started empty, the bad file is
     *  kept as `.corrupt-<timestamp>`. */
    STARTED_EMPTY_AFTER_CORRUPTION,
}

/** Write-through JSON store. [file] == null keeps everything in memory. */
class JsonLibraryDao(private val file: File?) : LibraryDao {

    private val stateFile: File? =
        file?.let { File(it.parentFile, it.nameWithoutExtension + "-state.json") }

    private val songs = mutableListOf<SongEntity>()
    private val versions = mutableListOf<VersionEntity>()
    private val pending = mutableListOf<PendingEntity>()
    private var resume: ResumeEntity? = null
    private val history = mutableListOf<HistoryEntity>()
    private val ignored = mutableSetOf<String>()

    var loadOutcome: LoadOutcome = LoadOutcome.FRESH
        private set

    /** The moved-aside unreadable file, when there was one. */
    var quarantinedFile: File? = null
        private set

    /** Which of the two files still has unsaved changes. A failed write
     *  leaves its flag set, so the next mutation retries it. */
    private var dirtyMain = false
    private var dirtyState = false

    /** While > 0, writes are deferred; the outermost batch exit does the
     *  one write. */
    private var batchDepth = 0

    @Synchronized
    override fun <T> batched(block: () -> T): T {
        batchDepth++
        try {
            return block()
        } finally {
            batchDepth--
            if (batchDepth == 0) flush()
        }
    }

    init {
        if (file != null) loadFromDisk(file)
    }

    private class Parsed {
        val songs = mutableListOf<SongEntity>()
        val versions = mutableListOf<VersionEntity>()
        val pending = mutableListOf<PendingEntity>()
        var resume: ResumeEntity? = null
        val history = mutableListOf<HistoryEntity>()
        val ignored = mutableSetOf<String>()
        var hasState = false
    }

    private fun adopt(p: Parsed) {
        songs.clear(); songs += p.songs
        versions.clear(); versions += p.versions
        pending.clear(); pending += p.pending
        ignored.clear(); ignored += p.ignored
        resume = p.resume
        history.clear(); history += p.history
    }

    private fun readParsed(f: File): Parsed? = try {
        val text = f.readText()
        if (text.isBlank()) null else parse(JSONObject(text))
    } catch (_: Exception) {
        null
    }

    private fun loadFromDisk(f: File) {
        val bak = AtomicFiles.backupOf(f)
        var main: Parsed? = null
        if (f.exists()) {
            main = readParsed(f)
            if (main != null) {
                loadOutcome = LoadOutcome.LOADED
            } else {
                // Never let a later write replace the unreadable file:
                // move it aside first, then try the last good copy.
                quarantinedFile = AtomicFiles.quarantine(f, System.currentTimeMillis())
                main = bak.takeIf { it.exists() }?.let { readParsed(it) }
                if (main != null) {
                    loadOutcome = LoadOutcome.RECOVERED_FROM_BACKUP
                    dirtyMain = true
                } else {
                    loadOutcome = LoadOutcome.STARTED_EMPTY_AFTER_CORRUPTION
                }
            }
        } else if (bak.exists()) {
            main = readParsed(bak)
            if (main != null) {
                loadOutcome = LoadOutcome.RECOVERED_FROM_BACKUP
                dirtyMain = true
            }
        }
        if (main != null) adopt(main)

        // Resume + history live in their own file. A store written before
        // the split carried them inside the main file: migrate once.
        val sf = stateFile
        if (sf != null && sf.exists()) {
            try {
                val st = parse(JSONObject(sf.readText()))
                resume = st.resume
                history.clear(); history += st.history
            } catch (_: Exception) {
                AtomicFiles.quarantine(sf, System.currentTimeMillis())
                dirtyState = true
            }
        } else if (main != null && (main.resume != null || main.history.isNotEmpty())) {
            dirtyState = true
            dirtyMain = true
        }
        flush()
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
        touchMain()
    }

    @Synchronized
    override fun upsertVersion(version: VersionEntity) {
        versions.removeAll { it.id == version.id }
        versions += version
        touchMain()
    }

    @Synchronized
    override fun upsertPending(item: PendingEntity) {
        pending.removeAll { it.id == item.id }
        pending += item
        touchMain()
    }

    @Synchronized
    override fun upsertResume(resume: ResumeEntity) {
        if (this.resume == resume) return
        this.resume = resume
        touchState()
    }

    @Synchronized
    override fun updateSong(song: SongEntity) = upsertSong(song)

    @Synchronized
    override fun updatePending(item: PendingEntity) = upsertPending(item)

    @Synchronized
    override fun deletePending(id: String) {
        pending.removeAll { it.id == id }
        touchMain()
    }

    @Synchronized
    override fun deleteVersion(id: String) {
        versions.removeAll { it.id == id }
        touchMain()
    }

    @Synchronized
    override fun deleteSong(id: String) {
        songs.removeAll { it.id == id }
        touchMain()
    }

    @Synchronized
    override fun clearResume() {
        if (resume == null) return
        resume = null
        touchState()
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
        touchState()
    }

    @Synchronized
    override fun clearHistoryForSong(songId: String) {
        if (history.removeAll { it.songId == songId }) touchState()
    }

    @Synchronized
    override fun ignoredUris(): Set<String> = ignored.toSet()

    @Synchronized
    override fun addIgnoredUri(uri: String) {
        if (ignored.add(uri)) touchMain()
    }

    @Synchronized
    override fun clearIgnoredUris(): Int {
        val count = ignored.size
        if (count > 0) {
            ignored.clear()
            touchMain()
        }
        return count
    }

    @Synchronized
    override fun songIdOfVersion(versionId: String): String? =
        versions.firstOrNull { it.id == versionId }?.songId

    @Synchronized
    override fun exportJson(): String = toJson(includeState = true).toString(2)

    @Synchronized
    override fun importJson(json: String): Boolean {
        val parsed = try {
            val root = JSONObject(json)
            // A library export always carries these two arrays; refusing
            // anything else keeps a wrong file from emptying the shelf.
            if (root.optJSONArray("songs") == null || root.optJSONArray("versions") == null) {
                return false
            }
            parse(root)
        } catch (_: Exception) {
            return false
        }
        // Keep what was there: an import is destructive.
        file?.takeIf { it.exists() }?.let { f ->
            try {
                f.copyTo(File(f.parentFile, f.name + ".pre-import"), overwrite = true)
            } catch (_: Exception) {
            }
        }
        adopt(parsed)
        dirtyMain = true
        dirtyState = true
        flush()
        return true
    }

    private fun touchMain() {
        dirtyMain = true
        flush()
    }

    private fun touchState() {
        dirtyState = true
        flush()
    }

    private fun flush() {
        if (batchDepth > 0) return
        val f = file
        if (f == null) {
            dirtyMain = false
            dirtyState = false
            return
        }
        if (dirtyMain && AtomicFiles.write(f, toJson(includeState = false).toString(), keepBackup = true)) {
            dirtyMain = false
        }
        val sf = stateFile
        if (dirtyState && sf != null &&
            AtomicFiles.write(sf, stateJson().toString(), keepBackup = false)
        ) {
            dirtyState = false
        }
        // A failed write keeps its dirty flag: the in-memory state stays
        // authoritative and the next mutation retries.
    }

    private fun stateJson(): JSONObject {
        val root = JSONObject()
        putState(root)
        return root
    }

    private fun putState(root: JSONObject) {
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
    }

    private fun toJson(includeState: Boolean): JSONObject {
        val root = JSONObject()
        if (includeState) {
            root.put("format", "amateur-library").put("formatVersion", 2)
        }
        // The song-level flag is derived; it is written so that an app from
        // before version stars can still read this file.
        val starredSongs = versions.filter { it.starred }.mapTo(HashSet()) { it.songId }
        root.put("songs", JSONArray().apply {
            songs.forEach {
                put(JSONObject()
                    .put("id", it.id).put("title", it.title).put("baseKey", it.baseKey)
                    .put("createdAtMs", it.createdAtMs).put("starred", it.id in starredSongs)
                    .put("heard", it.heard).put("lyrics", it.lyrics).put("prompt", it.prompt)
                    .put("service", it.service).put("model", it.model))
            }
        })
        root.put("versions", JSONArray().apply {
            versions.forEach {
                put(JSONObject()
                    .put("id", it.id).put("songId", it.songId).put("label", it.label)
                    .put("uri", it.uri).put("fileName", it.fileName)
                    .put("durationMs", it.durationMs).put("format", it.format)
                    .put("artist", it.artist).put("starred", it.starred))
            }
        })
        root.put("pending", JSONArray().apply {
            pending.forEach {
                put(JSONObject()
                    .put("id", it.id).put("uri", it.uri).put("fileName", it.fileName)
                    .put("durationMs", it.durationMs).put("dateMs", it.dateMs)
                    .put("suggestedSongId", it.suggestedSongId ?: JSONObject.NULL)
                    .put("lyrics", it.lyrics).put("prompt", it.prompt)
                    .put("title", it.title).put("service", it.service).put("model", it.model)
                    .put("artist", it.artist).put("starred", it.starred))
            }
        })
        root.put("ignored", JSONArray().apply {
            ignored.forEach { put(it) }
        })
        if (includeState) putState(root)
        return root
    }

    private fun parse(root: JSONObject): Parsed {
        val out = Parsed()
        val starredSongs = mutableSetOf<String>()
        val sa = root.optJSONArray("songs") ?: JSONArray()
        for (i in 0 until sa.length()) {
            val o = sa.getJSONObject(i)
            if (o.optBoolean("starred")) starredSongs += o.getString("id")
            out.songs += SongEntity(
                o.getString("id"), o.getString("title"), o.getString("baseKey"),
                o.getLong("createdAtMs"), o.getBoolean("heard"),
                o.optString("lyrics"), o.optString("prompt"),
                o.optString("service"), o.optString("model"),
            )
        }
        val va = root.optJSONArray("versions") ?: JSONArray()
        for (i in 0 until va.length()) {
            val o = va.getJSONObject(i)
            if (o.has("starred")) starredSongs -= o.getString("songId")
            out.versions += VersionEntity(
                o.getString("id"), o.getString("songId"), o.getString("label"),
                o.getString("uri"), o.getString("fileName"),
                o.getLong("durationMs"), o.optString("format"), o.optString("artist"),
                o.optBoolean("starred"),
            )
        }
        // What is left was starred before stars belonged to versions: the
        // star goes to the newest version, the one that song used to play.
        for (songId in starredSongs) {
            val newest = out.versions.filter { it.songId == songId }
                .maxByOrNull { Library.labelNumber(it.label) ?: 0 } ?: continue
            out.versions[out.versions.indexOf(newest)] = newest.copy(starred = true)
        }
        val pa = root.optJSONArray("pending") ?: JSONArray()
        for (i in 0 until pa.length()) {
            val o = pa.getJSONObject(i)
            out.pending += PendingEntity(
                o.getString("id"), o.getString("uri"), o.getString("fileName"),
                o.getLong("durationMs"), o.getLong("dateMs"),
                if (o.isNull("suggestedSongId")) null else o.optString("suggestedSongId"),
                o.optString("lyrics"), o.optString("prompt"),
                o.optString("title"), o.optString("service"), o.optString("model"),
                o.optString("artist"), o.optBoolean("starred"),
            )
        }
        root.optJSONObject("resume")?.let {
            out.resume = ResumeEntity(
                songId = it.getString("songId"),
                versionId = it.getString("versionId"),
                positionMs = it.getLong("positionMs"),
            )
        }
        val ha = root.optJSONArray("history") ?: JSONArray()
        for (i in 0 until ha.length()) {
            val o = ha.getJSONObject(i)
            out.history += HistoryEntity(
                o.getString("songId"), o.getString("versionId"), o.getLong("playedAtMs"),
            )
        }
        val ia = root.optJSONArray("ignored") ?: JSONArray()
        for (i in 0 until ia.length()) {
            out.ignored += ia.getString(i)
        }
        return out
    }
}

object LibraryStore {
    private val lock = Any()
    private var shared: JsonLibraryDao? = null
    private var sharedPath: String? = null

    /**
     * The one store instance of this process. The playback service and the
     * activity both run here; two independent instances over the same file
     * would each hold their own in-memory copy and overwrite each other's
     * writes.
     */
    fun shared(context: Context): LibraryDao = synchronized(lock) {
        val file = File(context.applicationContext.filesDir, "amateur-library.json")
        val current = shared
        // Keyed by path (and the directory still existing): in production
        // that is one constant file, so this is a plain singleton; a test
        // harness that swaps the app's data directory gets a fresh store
        // instead of a stale one.
        if (current != null && sharedPath == file.absolutePath && file.parentFile?.exists() == true) {
            return@synchronized current
        }
        JsonLibraryDao(file).also {
            shared = it
            sharedPath = file.absolutePath
        }
    }

    /** Kept for existing callers; same shared instance. */
    fun create(context: Context): LibraryDao = shared(context)

    fun inMemory(): LibraryDao = JsonLibraryDao(null)

    /** Test hook: forget the process-wide instance. */
    internal fun resetSharedForTests() = synchronized(lock) {
        shared = null
        sharedPath = null
    }
}

fun SongEntity.toModel() = Song(id, title, baseKey, createdAtMs, heard, lyrics, prompt, service, model)
fun Song.toEntity() = SongEntity(id, title, baseKey, createdAtMs, heard, lyrics, prompt, service, model)
fun VersionEntity.toModel() = SongVersion(id, songId, label, uri, fileName, durationMs, format, artist, starred)
fun SongVersion.toEntity() = VersionEntity(id, songId, label, uri, fileName, durationMs, format, artist, starred)
fun PendingEntity.toModel() = PendingItem(id, uri, fileName, durationMs, dateMs, suggestedSongId, lyrics, prompt, title, service, model, artist, starred)
fun PendingItem.toEntity() = PendingEntity(id, uri, fileName, durationMs, dateMs, suggestedSongId, lyrics, prompt, title, service, model, artist, starred)
fun HistoryEntity.toModel() = PlayHistoryEntry(songId, versionId, playedAtMs)
