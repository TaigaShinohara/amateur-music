package com.taigashinohara.amateurmusic.playback

/**
 * The sleep timer as a pure state machine (no handler, no player), so its
 * rules are JVM-testable. The playback service owns one instance — the
 * timer must outlive the activity, because the service keeps playing after
 * the screen is swiped away — and mirrors it to the UI through session
 * extras ([SleepTimerExtras]).
 *
 * Two mutually exclusive modes:
 *  - a wall-clock deadline ("あとN分で止まる"), and
 *  - end of the current track ("この曲の終わりで止まる"): fires when playback
 *    rolls over from the track that was playing when it was set.
 */
class SleepTimerState {

    /** Epoch ms at which playback must stop, or null. */
    var deadlineMs: Long? = null
        private set

    var endOfTrack: Boolean = false
        private set

    val isActive: Boolean
        get() = deadlineMs != null || endOfTrack

    /** Applies a UI choice: minutes > 0, [SleepTimer.END_OF_TRACK], or
     *  [MODE_OFF]. Any choice replaces the previous mode. */
    fun apply(mode: Int, nowMs: Long) {
        when {
            mode > 0 -> {
                deadlineMs = SleepTimer.deadlineMs(nowMs, mode)
                endOfTrack = false
            }
            mode == SleepTimer.END_OF_TRACK -> {
                deadlineMs = null
                endOfTrack = true
            }
            else -> cancel()
        }
    }

    fun cancel() {
        deadlineMs = null
        endOfTrack = false
    }

    /** Restores a mirrored state (activity side, rotation, service start).
     *  An already-passed deadline is dropped. */
    fun restore(deadlineMs: Long?, endOfTrack: Boolean, nowMs: Long) {
        this.deadlineMs = deadlineMs?.takeIf { it > nowMs }
        this.endOfTrack = endOfTrack && this.deadlineMs == null
    }

    /** Milliseconds until the deadline fires (>= 0), or null when there is
     *  no deadline pending. */
    fun msUntilDue(nowMs: Long): Long? =
        deadlineMs?.let { SleepTimer.remainingMs(nowMs, it) }

    /** Timer tick. True = the deadline has passed: stop playback now (the
     *  timer is cleared). */
    fun onTick(nowMs: Long): Boolean {
        val d = deadlineMs ?: return false
        if (!SleepTimer.isDue(nowMs, d)) return false
        cancel()
        return true
    }

    /**
     * The player rolled over to another track by itself ([auto] = the
     * previous one ended / repeated; a user skip is not a track ending).
     * True = the end-of-track timer fires: pause now.
     */
    fun onTrackTransition(auto: Boolean): Boolean {
        if (!endOfTrack || !auto) return false
        cancel()
        return true
    }

    /** The queue ran out. Nothing is left to stop; the timer is done. */
    fun onPlaybackEnded() {
        if (endOfTrack) cancel()
    }

    companion object {
        const val MODE_OFF = 0
    }
}

/** How the timer state travels to controllers (session extras) and how a
 *  controller sets it (custom command). */
object SleepTimerExtras {
    const val COMMAND_SET = "com.taigashinohara.amateurmusic.SLEEP_SET"

    /** Command argument: minutes, [SleepTimer.END_OF_TRACK] or 0 (off). */
    const val ARG_MODE = "mode"

    const val KEY_DEADLINE_MS = "sleepDeadlineMs"
    const val KEY_END_OF_TRACK = "sleepEndOfTrack"

    /** Epoch ms of the last time the timer actually stopped playback. */
    const val KEY_FIRED_AT_MS = "sleepFiredAtMs"
}
