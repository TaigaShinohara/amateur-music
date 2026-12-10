package com.taigashinohara.amateurmusic.playback

/**
 * Pure queue math shared by the UI and the service.
 */
object QueueOps {

    /**
     * Indices of queue entries whose version no longer exists in the
     * library (deleted song, unbundled version, retired sample, vanished
     * file), highest first — so removing them one by one never shifts an
     * index that is still to be removed. Only these entries leave the
     * queue; every other entry — including the one playing — is untouched.
     */
    fun staleIndices(queueIds: List<String>, exists: (String) -> Boolean): List<Int> =
        queueIds.indices.filter { !exists(queueIds[it]) }.sortedDescending()

    /**
     * The order tracks will actually play in, as indices into the queue.
     *
     * With shuffle on, the player's timeline order differs from list
     * order; showing list order made 「つぎ」 lie. [first] is the first
     * window in play order and [next] maps a window to the one after it
     * (-1 = none). Both come from the Timeline (getFirstWindowIndex /
     * getNextWindowIndex with repeat off). The walk is cycle-safe and
     * never drops an index: any window the walk did not reach (a
     * defensive case) is appended in list order.
     */
    fun playOrder(count: Int, first: Int, next: (Int) -> Int): List<Int> {
        if (count <= 0) return emptyList()
        val seen = BooleanArray(count)
        val order = ArrayList<Int>(count)
        var i = first
        while (i in 0 until count && !seen[i]) {
            seen[i] = true
            order += i
            i = next(i)
        }
        for (k in 0 until count) if (!seen[k]) order += k
        return order
    }
}
