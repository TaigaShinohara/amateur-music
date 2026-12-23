package com.taigashinohara.amateurmusic.playback

/** Sleep timer presets and countdown helpers. */
object SleepTimer {
    val OPTIONS_MINUTES: List<Int> = listOf(5, 10, 15, 30, 60)

    /** Sentinel value representing "stop at the end of the current track". */
    const val END_OF_TRACK: Int = -1

    fun deadlineMs(nowMs: Long, minutes: Int): Long = nowMs + minutes * 60_000L

    fun isDue(nowMs: Long, deadlineMs: Long): Boolean = nowMs >= deadlineMs

    /** Remaining milliseconds until [deadlineMs], clamped to >= 0. */
    fun remainingMs(nowMs: Long, deadlineMs: Long): Long = (deadlineMs - nowMs).coerceAtLeast(0L)

    /** What the button says while no timer runs. */
    const val OFF_LABEL = "タイマー"

    /** The timer button: its name while off, what is left while on. The moon
     *  beside it says which timer this is. */
    fun activeLabel(
        nowMs: Long,
        deadlineMs: Long?,
        endOfTrack: Boolean = false,
    ): String {
        if (endOfTrack) return "曲の終わり"
        if (deadlineMs == null) return OFF_LABEL
        val remMs = remainingMs(nowMs, deadlineMs)
        val totalSec = ((remMs + 999L) / 1_000L).coerceAtLeast(0L)
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        return "あと%d:%02d".format(mins, secs)
    }
}
