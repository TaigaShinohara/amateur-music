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

    /** Live countdown label for an active sleep timer. */
    fun activeLabel(
        nowMs: Long,
        deadlineMs: Long?,
        endOfTrack: Boolean = false,
    ): String {
        if (endOfTrack) return "この曲の終わりで止まる"
        if (deadlineMs == null) return "スリープタイマー"
        val remMs = remainingMs(nowMs, deadlineMs)
        val totalSec = ((remMs + 999L) / 1_000L).coerceAtLeast(0L)
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        return "あと%d:%02dで止まる".format(mins, secs)
    }

    fun label(minutes: Int?): String = when (minutes) {
        null -> "スリープタイマー"
        END_OF_TRACK -> "この曲の終わりで止まる"
        // Minimal audit W4/R10: the old label re-explained the operation
        // （タップで変更） every time it was shown. The tappable look and
        // one cycle through the options teach it; the state alone remains.
        else -> "あと${minutes}分で止まる"
    }
}
