package com.taigashinohara.amateurmusic.app

import android.os.Process
import com.taigashinohara.amateurmusic.data.Waveform
import com.taigashinohara.amateurmusic.data.Waveforms
import com.taigashinohara.amateurmusic.ui.WaveSource
import java.util.concurrent.Executors

/**
 * Waveforms for whatever is on screen. A row asks when it is bound; the file
 * is measured on one low-priority thread, and the screen re-renders when the
 * result lands.
 *
 * Newest request first, and only the last [MAX_WAITING] wait: flinging
 * through a long shelf must not leave hundreds of songs being decoded for
 * rows that are long gone (a dropped one is asked for again when its row
 * comes back). Main-thread only, apart from the measuring itself.
 */
class WaveformLoader(private val env: AppEnv) : WaveSource {
    private val loaded = HashMap<String, Waveform>()
    private val waiting = ArrayDeque<String>()
    private var running: String? = null

    /** Could not be read; not tried again until the app is reopened. */
    private val failed = HashSet<String>()

    private val worker = Executors.newSingleThreadExecutor()

    override fun get(uri: String): Waveform? = loaded[uri]

    override fun request(uri: String) {
        if (uri in loaded || uri in failed || uri == running) return
        waiting.remove(uri)
        waiting.addLast(uri)
        while (waiting.size > MAX_WAITING) waiting.removeFirst()
        next()
    }

    fun release() {
        waiting.clear()
        worker.shutdown()
    }

    private fun next() {
        if (running != null || env.destroyed) return
        val uri = waiting.removeLastOrNull() ?: return
        running = uri
        val context = env.activity.applicationContext
        worker.execute {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val wave = Waveforms.load(context, uri)
            env.mainHandler.post {
                running = null
                if (wave != null) loaded[uri] = wave else failed += uri
                if (env.destroyed) return@post
                if (wave != null) env.screen.scheduleRender()
                next()
            }
        }
    }

    private companion object {
        const val MAX_WAITING = 24
    }
}
