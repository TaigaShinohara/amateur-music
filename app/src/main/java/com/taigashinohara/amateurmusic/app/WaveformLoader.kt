package com.taigashinohara.amateurmusic.app

import android.os.Process
import com.taigashinohara.amateurmusic.data.Waveform
import com.taigashinohara.amateurmusic.data.Waveforms
import com.taigashinohara.amateurmusic.ui.WaveSource
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Waveforms for whatever is on screen. A row asks when it is bound, and the
 * screen re-renders when the result lands.
 *
 * Songs already measured are read from the cache on their own thread, so
 * they never wait behind one being measured. Measuring takes a whole decode:
 * it runs one song at a time at low priority, newest request first, and only
 * the last [MAX_WAITING] wait — flinging through a long shelf must not leave
 * hundreds of songs being decoded for rows that are long gone (a dropped one
 * is asked for again when its row comes back).
 *
 * Main-thread only, apart from the reading and measuring themselves. Both
 * threads outlive the activity: a song half-way through is finished and
 * cached, and a recreated activity does not measure it a second time.
 */
class WaveformLoader(private val env: AppEnv) : WaveSource {
    private val loaded = HashMap<String, Waveform>()

    /** Being looked up in the cache. */
    private val looking = HashSet<String>()

    /** Not in the cache; waiting to be measured. */
    private val waiting = ArrayDeque<String>()
    private var running: String? = null

    /** Could not be read; not tried again until the app is reopened. */
    private val failed = HashSet<String>()

    override fun get(uri: String): Waveform? = loaded[uri]

    override fun request(uri: String) {
        if (uri in loaded || uri in failed || uri in looking || uri == running) return
        if (waiting.remove(uri)) {
            waiting.addLast(uri)
            return
        }
        looking += uri
        val context = env.activity.applicationContext
        reader.execute {
            val wave = Waveforms.cached(context, uri)
            env.mainHandler.post {
                looking -= uri
                if (env.destroyed) return@post
                if (wave != null) {
                    loaded[uri] = wave
                    env.screen.scheduleRender()
                } else {
                    waiting.addLast(uri)
                    while (waiting.size > MAX_WAITING) waiting.removeFirst()
                    next()
                }
            }
        }
    }

    fun release() = waiting.clear()

    private fun next() {
        if (running != null || env.destroyed) return
        val uri = waiting.removeLastOrNull() ?: return
        running = uri
        val context = env.activity.applicationContext
        measurer.execute {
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
        val reader: ExecutorService = Executors.newSingleThreadExecutor()
        val measurer: ExecutorService = Executors.newSingleThreadExecutor()
    }
}
