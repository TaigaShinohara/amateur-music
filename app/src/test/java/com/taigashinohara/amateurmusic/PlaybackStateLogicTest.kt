package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.playback.ControllerPolicy
import com.taigashinohara.amateurmusic.playback.PlayRecorder
import com.taigashinohara.amateurmusic.playback.QueueOps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** History recording, queue purge / shuffle order, and the controller
 *  allow-list: the rules the playback service and sheet rely on. */
class PlaybackStateLogicTest {

    // ---- PlayRecorder: recorded without any UI ----

    @Test
    fun aTrackCountsOnlyOnceItIsActuallyPlaying() {
        val r = PlayRecorder()
        r.onCurrentItem("a", playlistReplaced = true)
        assertEquals("a", r.onPlaying())
        assertNull("pause/resume of the same track is not a new listen", r.onPlaying())
    }

    @Test
    fun aPausedRestoreIsNotAListen() {
        val r = PlayRecorder()
        r.onCurrentItem("a", playlistReplaced = true) // restored paused
        // ... nothing plays ...
        r.onCurrentItem("b", playlistReplaced = false) // user skips to b
        assertEquals("only what actually played counts", "b", r.onPlaying())
    }

    @Test
    fun skippingAcrossTracksRecordsEachOneThatPlays() {
        val r = PlayRecorder()
        r.onCurrentItem("a", true)
        assertEquals("a", r.onPlaying())
        r.onCurrentItem("b", false)
        assertEquals("b", r.onPlaying())
        r.onCurrentItem("a", false)
        assertEquals("a", r.onPlaying())
    }

    @Test
    fun startingANewPlaylistWithTheSameTrackCountsAgain() {
        val r = PlayRecorder()
        r.onCurrentItem("a", true)
        assertEquals("a", r.onPlaying())
        r.onCurrentItem("a", playlistReplaced = true)
        assertEquals("a", r.onPlaying())
    }

    // ---- QueueOps.staleIndices ----

    @Test
    fun onlyEntriesWhoseVersionIsGoneAreStale_highestFirst() {
        val queue = listOf("v1", "v2", "v3", "v4", "v5")
        val alive = setOf("v1", "v4")
        assertEquals(listOf(4, 2, 1), QueueOps.staleIndices(queue) { it in alive })
    }

    @Test
    fun nothingIsStaleWhenEverythingExists() {
        assertEquals(emptyList<Int>(), QueueOps.staleIndices(listOf("a", "b")) { true })
    }

    @Test
    fun removingStaleIndicesInOrderLeavesTheRightEntries() {
        val queue = mutableListOf("a", "b", "c", "d")
        for (i in QueueOps.staleIndices(queue) { it == "b" || it == "d" }) queue.removeAt(i)
        assertEquals(listOf("b", "d"), queue)
    }

    // ---- QueueOps.playOrder (shuffle) ----

    @Test
    fun playOrderFollowsTheShuffleChain() {
        // Shuffle order of 5 windows: 3 -> 0 -> 4 -> 1 -> 2
        val nextOf = mapOf(3 to 0, 0 to 4, 4 to 1, 1 to 2, 2 to -1)
        assertEquals(listOf(3, 0, 4, 1, 2), QueueOps.playOrder(5, first = 3) { nextOf.getValue(it) })
    }

    @Test
    fun playOrderIsCycleSafeAndNeverDropsAnEntry() {
        // A (defensive) cycle 0 -> 1 -> 0 with window 2 unreachable.
        val order = QueueOps.playOrder(3, first = 0) { if (it == 0) 1 else 0 }
        assertEquals(listOf(0, 1, 2), order)
    }

    @Test
    fun playOrderOfEmptyOrUnsetFirstIsSane() {
        assertEquals(emptyList<Int>(), QueueOps.playOrder(0, first = -1) { -1 })
        assertEquals(listOf(0, 1), QueueOps.playOrder(2, first = -1) { -1 })
    }

    // ---- ControllerPolicy ----

    private fun caller(
        pkg: String,
        trusted: Boolean = false,
        notification: Boolean = false,
        automotive: Boolean = false,
        companion: Boolean = false,
    ) = ControllerPolicy.Caller(pkg, trusted, notification, automotive, companion)

    private val own = "com.taigashinohara.amateurmusic"

    @Test
    fun theAppSystemUiAndAutoMayBrowse() {
        assertTrue(ControllerPolicy.mayBrowse(caller(own), own))
        assertTrue(ControllerPolicy.mayBrowse(caller("x.y", notification = true), own))
        assertTrue(ControllerPolicy.mayBrowse(caller("x.y", trusted = true), own))
        assertTrue(ControllerPolicy.mayBrowse(caller("x.y", companion = true), own))
        assertTrue(ControllerPolicy.mayBrowse(caller("x.y", automotive = true), own))
        assertTrue(ControllerPolicy.mayBrowse(caller("com.android.systemui"), own))
        assertTrue(ControllerPolicy.mayBrowse(caller("com.android.bluetooth"), own))
        assertTrue(ControllerPolicy.mayBrowse(caller("com.google.android.projection.gearhead"), own))
    }

    @Test
    fun anUnknownPackageMayNotBrowseTheLibrary() {
        assertFalse(ControllerPolicy.mayBrowse(caller("com.vendor.unknown.bt"), own))
        assertFalse(ControllerPolicy.mayBrowse(caller("com.evil.app"), own))
        // A look-alike package must not pass as the app itself.
        assertFalse(ControllerPolicy.mayBrowse(caller("$own.fake"), own))
    }

    @Test
    fun anUnknownPackageNeverGetsAppCommands() {
        assertFalse(ControllerPolicy.mayUseCustomCommands("com.vendor.unknown.bt", own))
        assertFalse(ControllerPolicy.mayUseCustomCommands("$own.fake", own))
    }

    @Test
    fun onlyTheAppMayChangeTheSleepTimer() {
        assertTrue(ControllerPolicy.mayUseCustomCommands(own, own))
        assertFalse(ControllerPolicy.mayUseCustomCommands("com.android.systemui", own))
    }
}
