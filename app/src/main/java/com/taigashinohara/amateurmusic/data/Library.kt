package com.taigashinohara.amateurmusic.data

import java.util.UUID

data class ImportResult(val addedSongs: Int, val addedVersions: Int, val addedPending: Int)

/**
 * The library state machine: import -> bundle -> shelf / inbox, resolve,
 * star, resume. Pure storage goes through [LibraryDao]; every transition the
 * spec cares about lives here so it can be tested end to end on the JVM.
 */
class Library(private val dao: LibraryDao) {

    fun snapshot(): LibrarySnapshot {
        val versions = dao.versions().map { it.toModel() }.groupBy { it.songId }
        val songs = dao.songs().map { s ->
            SongWithVersions(s.toModel(), (versions[s.id] ?: emptyList()).sortedBy { labelNumber(it.label) })
        }
        val resume = dao.resume()?.let { ResumePoint(it.songId, it.versionId, it.positionMs) }
        val history = dao.history().map { it.toModel() }
            .filter { h -> songs.any { it.song.id == h.songId } }
        return LibrarySnapshot(songs, dao.pending().map { it.toModel() }, resume, history)
    }

    fun isEmpty(): Boolean = dao.songCount() == 0 && dao.pending().isEmpty()

    fun songIdOfVersion(versionId: String): String? = dao.songIdOfVersion(versionId)

    /** URIs the library already knows (versions, inbox, ignore list). */
    fun knownUris(): Set<String> {
        val snap = snapshot()
        return snap.songs.flatMap { it.versions.map { v -> v.uri } }.toSet() +
            snap.pending.map { it.uri }.toSet() + dao.ignoredUris()
    }

    /**
     * Plans (without changing anything) what a finished, successful scan
     * says about files that have disappeared; see [ScanCleanup].
     */
    fun planScanCleanup(scanned: List<ScannedFile>, probe: (String) -> UriState): ScanCleanup.Plan {
        val snap = snapshot()
        return ScanCleanup.plan(
            versions = snap.songs.flatMap { it.versions },
            pending = snap.pending,
            scanned = scanned,
            knownUris = knownUris(),
            probe = probe,
        )
    }

    /**
     * Applies a [ScanCleanup.Plan] as one write. A song left without any
     * version goes too; resume and history entries that pointed at removed
     * rows go with them. The files' URIs are NOT added to the ignore list:
     * a file that comes back should be importable again.
     * Returns the ids of the versions that were removed.
     */
    fun applyScanCleanup(plan: ScanCleanup.Plan): Set<String> {
        if (plan.isEmpty) return emptySet()
        return dao.batched {
            val snap = snapshot()
            for ((versionId, newUri) in plan.relinkVersions) {
                val v = snap.version(versionId) ?: continue
                dao.upsertVersion(v.copy(uri = newUri).toEntity())
            }
            for ((pendingId, newUri) in plan.relinkPending) {
                val p = snap.pending.firstOrNull { it.id == pendingId } ?: continue
                dao.upsertPending(p.copy(uri = newUri).toEntity())
            }
            plan.removePendingIds.forEach { dao.deletePending(it) }
            val removed = mutableSetOf<String>()
            for (versionId in plan.removeVersionIds) {
                if (snap.version(versionId) == null) continue
                dao.deleteVersion(versionId)
                removed += versionId
            }
            for (swv in snap.songs) {
                if (swv.versions.isNotEmpty() && swv.versions.all { it.id in removed }) {
                    dao.deleteSong(swv.song.id)
                    dao.clearHistoryForSong(swv.song.id)
                    if (snap.resume?.songId == swv.song.id) dao.clearResume()
                }
            }
            if (snap.resume != null && snap.resume.versionId in removed) dao.clearResume()
            removed
        }
    }

    /** Whole-library JSON for the 書き出し file. */
    fun exportJson(): String = dao.exportJson()

    /** Replaces the library from an exported file; false = not a library. */
    fun importJson(json: String): Boolean = dao.importJson(json)

    /** Import scanned files: known URIs are skipped, the rest are bundled,
     *  sent to a new song, or parked in 入れる when undecidable.
     *  The whole import is one write batch: N files would otherwise mean
     *  N full JSON rewrites (lyrics and prompts included) on the io
     *  thread the play path also needs. */
    fun importScanned(files: List<ScannedFile>): ImportResult = dao.batched { importScannedNow(files) }

    private fun importScannedNow(files: List<ScannedFile>): ImportResult {
        val snap = snapshot()
        // Ignored URIs (deleted / discarded by the user) count as
        // known: a removal the next scan silently undoes is not a removal.
        val knownUris = snap.songs.flatMap { it.versions.map { v -> v.uri } }.toSet() +
            snap.pending.map { it.uri }.toSet() + dao.ignoredUris()
        var newSongs = 0
        var newVersions = 0
        var newPending = 0
        var library = snap.songs
        for (file in files) {
            if (file.uri in knownUris) continue
            when (val d = Bundler.decide(file, library)) {
                is Bundler.Decision.ToSong -> {
                    val v = SongVersion(
                        id = "ver-" + UUID.randomUUID().toString(),
                        songId = d.songId,
                        label = d.label,
                        uri = file.uri,
                        fileName = file.fileName,
                        durationMs = file.durationMs,
                        format = file.fileName.substringAfterLast('.', ""),
                        artist = file.artist?.trim().orEmpty(),
                    )
                    dao.upsertVersion(v.toEntity())
                    newVersions++
                    library = library.map {
                        if (it.song.id == d.songId) it.copy(versions = it.versions + v) else it
                    }
                }
                is Bundler.Decision.NewSong -> {
                    val song = Song(
                        id = "song-" + UUID.randomUUID().toString(),
                        title = d.title,
                        baseKey = d.baseKey,
                        createdAtMs = file.dateMs,
                    )
                    val v = SongVersion(
                        id = "ver-" + UUID.randomUUID().toString(),
                        songId = song.id,
                        label = d.label,
                        uri = file.uri,
                        fileName = file.fileName,
                        durationMs = file.durationMs,
                        format = file.fileName.substringAfterLast('.', ""),
                        artist = file.artist?.trim().orEmpty(),
                    )
                    dao.upsertSong(song.toEntity())
                    dao.upsertVersion(v.toEntity())
                    newSongs++
                    library = listOf(SongWithVersions(song, listOf(v))) + library
                }
                Bundler.Decision.Uncertain -> {
                    dao.upsertPending(
                        PendingItem(
                            id = "pen-" + UUID.randomUUID().toString(),
                            uri = file.uri,
                            fileName = file.fileName,
                            durationMs = file.durationMs,
                            dateMs = file.dateMs,
                            artist = file.artist?.trim().orEmpty(),
                        ).toEntity()
                    )
                    newPending++
                }
            }
        }
        return ImportResult(newSongs, newVersions, newPending)
    }

    /** Resolve one inbox item: bundle it onto [targetSongId], or create a new
     *  song when [targetSongId] is null. Lyrics/prompt pasted in 入れる are
     *  carried onto the song. */
    fun resolvePending(pendingId: String, targetSongId: String?, title: String? = null) {
        val item = dao.pending().firstOrNull { it.id == pendingId }?.toModel() ?: return
        val snap = snapshot()
        val songId: String
        val label: String
        if (targetSongId != null) {
            val target = snap.song(targetSongId) ?: return
            songId = targetSongId
            label = nextVersionLabel(target.versions)
            if (item.lyrics.isNotEmpty() || item.prompt.isNotEmpty() || item.service.isNotEmpty() || item.model.isNotEmpty()) {
                dao.updateSong(
                    target.song.copy(
                        lyrics = item.lyrics.ifEmpty { target.song.lyrics },
                        prompt = item.prompt.ifEmpty { target.song.prompt },
                        service = item.service.ifEmpty { target.song.service },
                        model = item.model.ifEmpty { target.song.model },
                    ).toEntity()
                )
            }
        } else {
            val resolvedTitle = title?.trim()?.takeIf { it.isNotEmpty() }
                ?: item.title.trim().takeIf { it.isNotEmpty() }
                ?: Bundler.displayTitle(item.fileName)
            val song = Song(
                id = "song-" + UUID.randomUUID().toString(),
                title = resolvedTitle,
                baseKey = Bundler.baseKey(item.fileName),
                createdAtMs = item.dateMs,
                lyrics = item.lyrics,
                prompt = item.prompt,
                service = item.service,
                model = item.model,
            )
            dao.upsertSong(song.toEntity())
            songId = song.id
            label = Bundler.explicitVersion(item.fileName)?.let { "v$it" } ?: "v1"
        }
        dao.upsertVersion(
            SongVersion(
                id = "ver-" + UUID.randomUUID().toString(),
                songId = songId,
                label = label,
                uri = item.uri,
                fileName = item.fileName,
                durationMs = item.durationMs,
                format = item.fileName.substringAfterLast('.', ""),
                artist = item.artist,
                starred = item.starred,
            ).toEntity()
        )
        dao.deletePending(pendingId)
    }

    /** Undo a bundle decision: take one version off its song and park
     *  it back in 入れる as a pending item, so the user can re-bundle it onto
     *  another song or make it a new song — the CONCEPT_v2 promise
     *  「誤束ねは『入れる』で外せる」. If it was the song's last version, the
     *  now-empty song is removed too. A resume point aimed at the removed
     *  version (or at a removed song) is cleared. Returns false when the
     *  version does not exist. */
    fun unbundleVersion(versionId: String): Boolean {
        val snap = snapshot()
        val version = snap.version(versionId) ?: return false
        val owner = snap.song(version.songId) ?: return false
        dao.deleteVersion(versionId)
        if (owner.versions.size <= 1) {
            dao.deleteSong(owner.song.id)
        }
        val resume = snap.resume
        if (resume != null && (resume.versionId == versionId || resume.songId == owner.song.id && owner.versions.size <= 1)) {
            dao.clearResume()
        }
        dao.upsertPending(
            PendingItem(
                id = "pen-" + UUID.randomUUID().toString(),
                uri = version.uri,
                fileName = version.fileName,
                durationMs = version.durationMs,
                dateMs = owner.song.createdAtMs,
                lyrics = owner.song.lyrics,
                prompt = owner.song.prompt,
                title = owner.song.title,
                service = owner.song.service,
                model = owner.song.model,
                artist = version.artist,
                starred = version.starred,
            ).toEntity()
        )
        return true
    }

    /**
     * The bundled samples exist so the first run is
     * not empty — once a real (non-sample) song has arrived, they retire
     * from the shelf, the inbox and the resume point instead of sitting
     * among the user's own songs forever and blurring the 見分け the app
     * promises. Only rows carrying the sample id prefixes are touched.
     * Returns true when anything was removed.
     */
    fun retireSamplesIfRealSongsExist(): Boolean = dao.batched { retireSamplesNow() }

    private fun retireSamplesNow(): Boolean {
        if (dao.songs().none { !it.id.startsWith(SampleData.SAMPLE_SONG_PREFIX) }) {
            return false
        }
        var changed = false
        val snap = snapshot()
        for (swv in snap.songs) {
            if (!swv.song.id.startsWith(SampleData.SAMPLE_SONG_PREFIX)) continue
            swv.versions.forEach { dao.deleteVersion(it.id) }
            dao.deleteSong(swv.song.id)
            changed = true
        }
        for (item in dao.pending()) {
            if (item.id.startsWith(SampleData.SAMPLE_PENDING_PREFIX)) {
                dao.deletePending(item.id)
                changed = true
            }
        }
        val resume = snap.resume
        if (resume != null && resume.songId.startsWith(SampleData.SAMPLE_SONG_PREFIX)) {
            dao.clearResume()
            changed = true
        }
        return changed
    }

    fun setPendingText(
        pendingId: String,
        lyrics: String,
        prompt: String,
        title: String? = null,
        service: String? = null,
        model: String? = null,
    ) {
        val item = dao.pending().firstOrNull { it.id == pendingId } ?: return
        dao.updatePending(
            item.copy(
                lyrics = lyrics,
                prompt = prompt,
                title = title ?: item.title,
                service = service ?: item.service,
                model = model ?: item.model,
            )
        )
    }

    fun setStarred(versionId: String, starred: Boolean) {
        val e = dao.versions().firstOrNull { it.id == versionId } ?: return
        if (e.starred != starred) dao.upsertVersion(e.copy(starred = starred))
    }

    /** Stars exactly [versionIds] among the versions of [songId]. */
    fun setStarredVersions(songId: String, versionIds: Set<String>) = dao.batched {
        dao.versions().filter { it.songId == songId }.forEach { setStarred(it.id, it.id in versionIds) }
    }

    fun setHeard(songId: String) {
        val e = dao.songs().firstOrNull { it.id == songId } ?: return
        if (!e.heard) dao.updateSong(e.copy(heard = true))
    }

    fun setSongText(songId: String, lyrics: String, prompt: String, service: String, model: String) {
        val e = dao.songs().firstOrNull { it.id == songId } ?: return
        dao.updateSong(e.copy(lyrics = lyrics, prompt = prompt, service = service, model = model))
    }

    /**
     * Rename a song: the title was derived from the
     * file name at import and could never be fixed in-app, which directly
     * weakened the shelf's 見分け. Only the display title changes —
     * [Song.baseKey] stays as-is, because the bundler matches future
     * versions of this song by that key, not by the title.
     */
    fun renameSong(songId: String, newTitle: String) {
        val title = newTitle.trim()
        if (title.isEmpty()) return
        val e = dao.songs().firstOrNull { it.id == songId } ?: return
        if (e.title != title) dao.updateSong(e.copy(title = title))
    }

    /**
     * The library's exit door: remove a song and all
     * its versions from the app.
     *
     * Decision (safety side, recorded here as the canonical reasoning):
     * the real files are NEVER deleted from the device. A generated song
     * in Downloads may be the user's only copy, and this app holds only
     * MediaStore references to files other apps (the browser, Suno's
     * share sheet) wrote. "Delete" in this app therefore means: the
     * library rows go away, the resume point and history entries for the
     * song go away, and every version URI joins the ignore list so the
     * importer never brings the song back. The confirmation dialog says
     * exactly this before it happens.
     */
    fun deleteSong(songId: String) {
        // One batch: rows + ignore entries + resume/history
        // cleanup land in a single write, not one per version.
        dao.batched {
            val snap = snapshot()
            val target = snap.song(songId) ?: return@batched
            for (v in target.versions) {
                dao.addIgnoredUri(v.uri)
                dao.deleteVersion(v.id)
            }
            dao.deleteSong(songId)
            if (snap.resume?.songId == songId) dao.clearResume()
            dao.clearHistoryForSong(songId)
        }
    }

    /**
     * Discard one inbox item: the file leaves 入れる
     * for good. Same rule as [deleteSong] — the real file stays on the
     * device; its URI is ignored so it is not re-imported.
     */
    fun discardPending(pendingId: String) {
        val item = dao.pending().firstOrNull { it.id == pendingId } ?: return
        dao.addIgnoredUri(item.uri)
        dao.deletePending(pendingId)
    }

    /** Number of URIs currently blocked from re-import (deleted songs & discarded inbox items). */
    fun ignoredCount(): Int = dao.ignoredUris().size

    /** Clears the ignore list so previously deleted/discarded files can be re-imported
     *  on the next scan. Returns the number of cleared URIs. */
    fun clearIgnored(): Int = dao.clearIgnoredUris()

    /** Record one play for the history. */
    fun recordPlay(songId: String, versionId: String, atMs: Long) {
        dao.addHistory(HistoryEntity(songId, versionId, atMs))
    }

    fun saveResume(songId: String, versionId: String, positionMs: Long) {
        dao.upsertResume(ResumeEntity(songId = songId, versionId = versionId, positionMs = positionMs))
    }

    fun addSongWithVersion(song: Song, version: SongVersion) {
        dao.upsertSong(song.toEntity())
        dao.upsertVersion(version.toEntity())
    }

    fun addPending(item: PendingItem) = dao.upsertPending(item.toEntity())

    companion object {
        /** The label the next file joining these versions will get. */
        fun nextVersionLabel(versions: List<SongVersion>): String =
            "v${(versions.mapNotNull { labelNumber(it.label) }.maxOrNull() ?: 0) + 1}"

        fun labelNumber(label: String): Int? = Regex("""\d+""").find(label)?.value?.toIntOrNull()
    }
}
