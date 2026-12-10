package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.playback.Scheduler
import com.taigashinohara.amateurmusic.playback.SleepTimer
import com.taigashinohara.amateurmusic.playback.SleepTimerController
import com.taigashinohara.amateurmusic.playback.SleepTimerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sleep timer lives in the playback service now; its rules are a pure
 *  state machine plus a thin scheduler-driven controller. */
class SleepTimerStateTest {

    @Test
    fun minutesModeFiresOnlyOnceTheDeadlinePasses() {
        val t = SleepTimerState()
        t.apply(15, nowMs = 1_000L)
        assertEquals(1_000L + 15 * 60_000L, t.deadlineMs)
        assertFalse(t.endOfTrack)
        assertFalse(t.onTick(1_000L + 14 * 60_000L))
        assertTrue(t.isActive)
        assertTrue(t.onTick(1_000L + 15 * 60_000L))
        assertFalse("fired once, then cleared", t.isActive)
        assertFalse(t.onTick(1_000L + 16 * 60_000L))
    }

    @Test
    fun endOfTrackFiresOnAutomaticRolloverNotOnUserSkips() {
        val t = SleepTimerState()
        t.apply(SleepTimer.END_OF_TRACK, nowMs = 0L)
        assertTrue(t.endOfTrack)
        assertNull(t.deadlineMs)
        assertFalse("a user skip is not the track ending", t.onTrackTransition(auto = false))
        assertTrue(t.isActive)
        assertTrue(t.onTrackTransition(auto = true))
        assertFalse(t.isActive)
    }

    @Test
    fun lastTrackEndingClearsEndOfTrackWithoutFiring() {
        val t = SleepTimerState()
        t.apply(SleepTimer.END_OF_TRACK, 0L)
        t.onPlaybackEnded()
        assertFalse(t.isActive)
    }

    @Test
    fun modesReplaceEachOtherAndZeroTurnsOff() {
        val t = SleepTimerState()
        t.apply(30, 0L)
        t.apply(SleepTimer.END_OF_TRACK, 5L)
        assertNull("end-of-track replaces the deadline", t.deadlineMs)
        t.apply(10, 6L)
        assertFalse("a deadline replaces end-of-track", t.endOfTrack)
        t.apply(SleepTimerState.MODE_OFF, 7L)
        assertFalse(t.isActive)
    }

    @Test
    fun restoreDropsAPassedDeadline() {
        val t = SleepTimerState()
        t.restore(deadlineMs = 500L, endOfTrack = false, nowMs = 1_000L)
        assertFalse(t.isActive)
        t.restore(deadlineMs = 5_000L, endOfTrack = true, nowMs = 1_000L)
        assertEquals(5_000L, t.deadlineMs)
        assertFalse("deadline wins over a stale end-of-track flag", t.endOfTrack)
    }

    // ---- controller on a fake clock ----

    private class FakeClock : Scheduler {
        var now = 0L
        private var pendingAt: Long? = null
        private var pendingRun: Runnable? = null
        override fun postDelayed(r: Runnable, delayMs: Long) {
            pendingAt = now + delayMs
            pendingRun = r
        }

        override fun cancel(r: Runnable) {
            if (pendingRun === r) {
                pendingRun = null
                pendingAt = null
            }
        }

        fun advance(ms: Long) {
            val target = now + ms
            while (true) {
                val at = pendingAt ?: break
                val run = pendingRun ?: break
                if (at > target) break
                now = at
                pendingAt = null
                pendingRun = null
                run.run()
            }
            now = target
        }

        val hasPending: Boolean get() = pendingRun != null
    }

    @Test
    fun controllerPausesAtTheDeadlineAndPublishesEachChange() {
        val clock = FakeClock()
        var pauses = 0
        val published = mutableListOf<Pair<Long?, Boolean>>()
        val c = SleepTimerController(
            scheduler = clock, now = { clock.now }, pause = { pauses++ },
            onChanged = { s, _ -> published += s.deadlineMs to s.endOfTrack },
        )
        c.apply(5)
        assertEquals(1, published.size)
        clock.advance(4 * 60_000L)
        assertEquals(0, pauses)
        clock.advance(61_000L)
        assertEquals("paused once the 5 minutes passed", 1, pauses)
        assertFalse(c.state.isActive)
        assertEquals("fire published the cleared state", null to false, published.last())
        assertFalse("no callback left behind", clock.hasPending)
    }

    @Test
    fun controllerEndOfTrackPausesOnAutoTransitionOnly() {
        val clock = FakeClock()
        var pauses = 0
        val c = SleepTimerController(clock, { clock.now }, { pauses++ }, { _, _ -> })
        c.apply(SleepTimer.END_OF_TRACK)
        c.onMediaItemTransition(auto = false)
        assertEquals(0, pauses)
        c.onMediaItemTransition(auto = true)
        assertEquals(1, pauses)
        c.onMediaItemTransition(auto = true)
        assertEquals("already fired", 1, pauses)
    }

    @Test
    fun cancelRemovesThePendingCallback() {
        val clock = FakeClock()
        var pauses = 0
        val c = SleepTimerController(clock, { clock.now }, { pauses++ }, { _, _ -> })
        c.apply(10)
        c.apply(0)
        clock.advance(20 * 60_000L)
        assertEquals(0, pauses)
    }
}
