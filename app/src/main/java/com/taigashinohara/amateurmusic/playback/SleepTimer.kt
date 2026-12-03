package com.taigashinohara.amateurmusic.playback

/** Fixed-length sleep timer only (CONCEPT_v2: 固定時間のみ). */
object SleepTimer {
    val OPTIONS_MINUTES: List<Int> = listOf(15, 30, 60)

    fun deadlineMs(nowMs: Long, minutes: Int): Long = nowMs + minutes * 60_000L

    fun isDue(nowMs: Long, deadlineMs: Long): Boolean = nowMs >= deadlineMs

    fun label(minutes: Int?): String = when (minutes) {
        null -> "スリープタイマー"
        // Minimal audit W4/R10: the old label re-explained the operation
        // （タップで変更） every time it was shown. The tappable look and
        // one cycle through the options teach it; the state alone remains.
        else -> "あと${minutes}分で止まる"
    }
}
