package com.taigashinohara.amateurmusic.playback

/**
 * The play queue as a pure model (baseline check #13–#16, v0.9.0).
 *
 * Until v0.8.0 the queue existed only inside the player: it could not be
 * shown, edited, or restored after a restart, and it was always built
 * from the whole shelf even while the shelf was filtered. Now the queue
 * is an explicit list of version ids that the host mirrors to the player
 * with primitive ops (add / move / remove) — this class owns the list
 * math so every edit can be tested on the JVM, and the ops it returns
 * ([Edit]) tell the host exactly which player primitive to apply, so the
 * model and the player can never drift apart.
 *
 * Ids are unique in the queue (one chosen version per song), which is
 * what lets mediaId double as the queue identity everywhere.
 */
class QueueState {

    var ids: List<String> = emptyList()
        private set

    /** What the host must do to the player to mirror one model edit. */
    sealed interface Edit {
        /** Nothing to do (no-op edit). */
        object None : Edit

        /** Insert [id] at [index] (player.addMediaItem). */
        data class Insert(val index: Int, val id: String) : Edit

        /** Move the item at [from] so it lands at [to]
         *  (player.moveMediaItem — same remove-then-insert semantics). */
        data class Move(val from: Int, val to: Int) : Edit

        /** Remove the item at [index] (player.removeMediaItem). */
        data class Remove(val index: Int) : Edit
    }

    fun setAll(newIds: List<String>) {
        ids = newIds.distinct()
    }

    fun clear() {
        ids = emptyList()
    }

    /** Drag-style reorder (sheet ↑/↓ buttons): move [from] to [to]. */
    fun move(from: Int, to: Int): Edit {
        if (from !in ids.indices || to !in ids.indices || from == to) return Edit.None
        val item = ids[from]
        ids = ids.toMutableList().apply {
            removeAt(from)
            add(to, item)
        }
        return Edit.Move(from, to)
    }

    fun removeAt(index: Int): Edit {
        if (index !in ids.indices) return Edit.None
        ids = ids.toMutableList().apply { removeAt(index) }
        return Edit.Remove(index)
    }

    /**
     * 「次に再生」: [id] goes immediately after [currentIndex]. An id
     * already queued is moved, not duplicated (queue ids stay unique);
     * asking for the current item itself is a no-op. On an empty queue
     * there is nothing to be "next" in, so this returns [Edit.None] and
     * the caller falls back to playing the song directly.
     */
    fun insertNext(id: String, currentIndex: Int): Edit {
        if (ids.isEmpty() || currentIndex !in ids.indices) return Edit.None
        val old = ids.indexOf(id)
        if (old == currentIndex) return Edit.None
        if (old < 0) {
            val target = currentIndex + 1
            ids = ids.toMutableList().apply { add(target, id) }
            return Edit.Insert(target, id)
        }
        // Removing an earlier item shifts the current index down by one;
        // removing a later one leaves it. Either way the item must land
        // directly behind the current one.
        val target = if (old < currentIndex) currentIndex else currentIndex + 1
        ids = ids.toMutableList().apply {
            removeAt(old)
            add(target, id)
        }
        return Edit.Move(old, target)
    }

    /**
     * 「あとで再生」: [id] goes to the end of the queue. An id already
     * queued is moved to the end; one already at the end is a no-op.
     * Empty queue → [Edit.None] (caller falls back to direct play).
     */
    fun appendLater(id: String): Edit {
        if (ids.isEmpty()) return Edit.None
        val old = ids.indexOf(id)
        if (old == ids.lastIndex) return Edit.None
        if (old < 0) {
            ids = ids + id
            return Edit.Insert(ids.lastIndex, id)
        }
        val target = ids.lastIndex
        ids = ids.toMutableList().apply {
            removeAt(old)
            add(id)
        }
        return Edit.Move(old, target)
    }

    /** Persistable form for the restart restore (#16). Ids never contain
     *  the separator (they are "ver-<uuid>" / sample ids). */
    fun serialize(): String = ids.joinToString(SEPARATOR)

    companion object {
        private const val SEPARATOR = ","

        fun deserialize(serialized: String?): List<String> =
            serialized?.split(SEPARATOR)?.filter { it.isNotEmpty() } ?: emptyList()
    }
}
