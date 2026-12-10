package com.taigashinohara.amateurmusic.playback

import android.os.Handler

/** [Scheduler] on an Android [Handler]. */
class HandlerScheduler(private val handler: Handler) : Scheduler {
    override fun postDelayed(r: Runnable, delayMs: Long) {
        handler.postDelayed(r, delayMs)
    }

    override fun cancel(r: Runnable) {
        handler.removeCallbacks(r)
    }
}
