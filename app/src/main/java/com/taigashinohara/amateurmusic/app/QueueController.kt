package com.taigashinohara.amateurmusic.app

import android.widget.Toast
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.playback.QueueOps
import com.taigashinohara.amateurmusic.playback.QueueState
import com.taigashinohara.amateurmusic.playback.versionToPlay

/**
 * The play queue: the explicit [QueueState] model mirrored to the player
 * with primitive ops (move / remove / insert), kept in step with the
 * player's timeline, persisted while the local fallback plays, and purged
 * of versions that no longer exist.
 */
class QueueController(
    private val env: AppEnv,
    private val playback: PlaybackController,
    private val audition: AuditionController,
) {
    private val activity = env.activity
    private val state = env.state

    /** The playback service persists the real queue for the restart
     *  restore. The activity writes it itself only while the local
     *  fallback player (no service) is the one playing. */
    fun persist() {
        if (!playback.fallbackActive) return
        val index = playback.activePlayer()?.currentMediaItemIndex ?: 0
        env.prefs().edit()
            .putString("queueIds", state.queue.serialize())
            .putInt("queueIndex", index)
            .apply()
    }

    /** Mirrors the player's timeline into the queue model (the timeline
     *  is the truth after transitions and external edits, e.g. lock
     *  screen skips). */
    fun syncFromPlayer() {
        val p = playback.activePlayer() ?: return
        if (p.mediaItemCount == 0) return
        val ids = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId }
        if (ids != state.queue.ids) {
            state.queue.setAll(ids)
        }
        persist()
    }

    /**
     * Removes from the player exactly the queue entries whose version no
     * longer exists. The song that is playing keeps playing unless it is
     * itself gone, in which case the player moves on to the next entry; an
     * emptied queue stops playback.
     */
    fun purgeStaleItems(snap: LibrarySnapshot) {
        val p = playback.activePlayer() ?: return
        val count = p.mediaItemCount
        if (count == 0) return
        val ids = (0 until count).map { p.getMediaItemAt(it).mediaId }
        val stale = QueueOps.staleIndices(ids) { snap.hasVersion(it) }
        if (stale.isEmpty()) return
        for (index in stale) { // highest first: earlier indices stay valid
            state.queue.removeAt(index)
            p.removeMediaItem(index)
        }
        if (p.mediaItemCount == 0) {
            p.stop()
            p.clearMediaItems()
            state.queue.clear()
            state.currentVersionId = null
            state.loadedSongId = null
            state.sheetOpen = false
        } else {
            state.currentVersionId = p.currentMediaItem?.mediaId
            state.currentVersionId?.let { id -> snap.version(id)?.let { state.loadedSongId = it.songId } }
        }
        persist()
    }

    fun move(index: Int, delta: Int) {
        val p = playback.activePlayer() ?: return
        val edit = state.queue.move(index, index + delta)
        if (edit is QueueState.Edit.Move) {
            p.moveMediaItem(edit.from, edit.to)
        }
        persist()
        env.screen.render()
    }

    fun remove(index: Int) {
        val p = playback.activePlayer() ?: return
        val wasCurrent = p.currentMediaItemIndex == index
        state.queue.removeAt(index)
        p.removeMediaItem(index)
        if (p.mediaItemCount == 0) {
            state.currentVersionId = null
            state.loadedSongId = null
            state.sheetOpen = false
        } else if (wasCurrent) {
            state.currentVersionId = p.currentMediaItem?.mediaId
            state.snapshot?.version(state.currentVersionId ?: "")?.let { state.loadedSongId = it.songId }
        }
        persist()
        env.screen.render()
    }

    fun jump(index: Int) {
        audition.stop()
        val p = playback.activePlayer() ?: return
        if (index !in 0 until p.mediaItemCount) return
        p.seekTo(index, 0L)
        p.prepare()
        p.play()
        env.screen.render()
    }

    fun insertIntoQueue(songId: String, next: Boolean) {
        val snap = state.snapshot ?: return
        val version = snap.versionToPlay(songId) ?: return
        val p = playback.activePlayer()
        if (p == null || p.mediaItemCount == 0) {
            // No queue to insert into: "play next" degrades to playing
            // the song (its visible-list queue starts from it).
            playback.requestPlaySong(songId)
            return
        }
        val edit = if (next) {
            state.queue.insertNext(version.id, p.currentMediaItemIndex)
        } else {
            state.queue.appendLater(version.id)
        }
        when (edit) {
            is QueueState.Edit.Insert -> {
                val item = playback.mediaItem(version.id) ?: return
                p.addMediaItem(edit.index, item)
            }
            is QueueState.Edit.Move -> p.moveMediaItem(edit.from, edit.to)
            else -> Unit // None: already queued next / is the current song
        }
        persist()
        Toast.makeText(
            activity,
            if (next) "次に再生します" else "あとで再生に入れました",
            Toast.LENGTH_SHORT,
        ).show()
        env.screen.render()
    }

}
