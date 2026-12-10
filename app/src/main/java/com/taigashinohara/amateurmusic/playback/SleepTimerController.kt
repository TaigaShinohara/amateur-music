package com.taigashinohara.amateurmusic.playback

/** Delayed-callback seam so the controller runs on a Handler in the app
 *  and on a fake clock in tests. */
interface Scheduler {
    fun postDelayed(r: Runnable, delayMs: Long)
    fun cancel(r: Runnable)
}

/**
 * Runs a [SleepTimerState] against a [Scheduler]. Used by the playback
 * service (the normal owner) and by the activity's local fallback player.
 *
 * [pause] stops playback; [onChanged] is called whenever the mirrored state
 * (deadline / end-of-track / fired) changes, so the owner can publish it.
 */
class SleepTimerController(
    private val scheduler: Scheduler,
    private val now: () -> Long,
    private val pause: () -> Unit,
    private val onChanged: (SleepTimerState, firedAtMs: Long) -> Unit,
) {
    val state = SleepTimerState()
    private var firedAtMs = 0L

    private val tick = object : Runnable {
        override fun run() {
            if (state.onTick(now())) {
                fire()
            } else {
                schedule()
            }
        }
    }

    fun apply(mode: Int) {
        state.apply(mode, now())
        schedule()
        onChanged(state, firedAtMs)
    }

    fun onMediaItemTransition(auto: Boolean) {
        if (state.onTrackTransition(auto)) fire()
    }

    fun onPlaybackEnded() {
        if (state.isActive) {
            state.onPlaybackEnded()
            onChanged(state, firedAtMs)
        }
    }

    fun release() {
        scheduler.cancel(tick)
    }

    private fun fire() {
        scheduler.cancel(tick)
        firedAtMs = now()
        pause()
        onChanged(state, firedAtMs)
    }

    /** One pending callback at most. Re-armed from the wall clock each
     *  time, so a callback that ran early (uptime vs. wall time drift
     *  across device sleep) simply waits the rest. */
    private fun schedule() {
        scheduler.cancel(tick)
        val wait = state.msUntilDue(now()) ?: return
        scheduler.postDelayed(tick, wait.coerceIn(0L, MAX_WAIT_MS))
    }

    private companion object {
        const val MAX_WAIT_MS = 60_000L
    }
}
