package com.taigashinohara.amateurmusic.playback

/** Fixed-length sleep timer only (CONCEPT_v2: 固定時間のみ). */
object SleepTimer {
    val OPTIONS_MINUTES: List<Int> = listOf(15, 30, 60)

    fun deadlineMs(nowMs: Long, minutes: Int): Long = nowMs + minutes * 60_000L

    fun isDue(nowMs: Long, deadlineMs: Long): Boolean = nowMs >= deadlineMs

    fun label(minutes: Int?): String = when (minutes) {
        null -> "スリープタイマー"
        else -> "あと${minutes}分で止まる（タップで変更）"
    }
}
