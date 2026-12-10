package com.taigashinohara.amateurmusic.playback

/**
 * The single funnel every play request goes through.
 *
 * Why it exists: the MediaController connection can fail to complete, and
 * a request must never be silently dropped because the controller is null
 * (nor blocked forever by a `connecting` flag that only the connection
 * future's listener could reset — a future that never completes would
 * block every retry for the life of the activity). Otherwise the screen
 * keeps showing a song and a stale resume position and looks "loaded but
 * won't play".
 *
 * The gate owns the connection state machine so a play request can never
 * evaporate:
 * - request while ready      -> Execute immediately
 * - request while connecting -> queued; executed by onConnected()
 * - request while idle       -> Connect; executed by onConnected()
 * - connect failure/timeout  -> one retry, then ShowConnectError
 *
 * Pure JVM (no Android types) so the whole machine is unit-testable.
 */
class PlaybackGate {

    sealed interface Action {
        /** Start (or restart) the async controller connection. */
        object Connect : Action

        /** Controller is ready: load/play this song now with [playWhenReady]. */
        data class Execute(
            val songId: String,
            val playWhenReady: Boolean = true,
        ) : Action

        /** The connection could not be established: tell the user. */
        object ShowConnectError : Action
    }

    var controllerReady: Boolean = false
        private set
    var connecting: Boolean = false
        private set

    /** A play request waiting for the controller, if any. */
    var pendingSongId: String? = null
        private set
    private var pendingPlayWhenReady: Boolean = true

    private var attempts: Int = 0

    /** Drive a connection when nothing is playing yet (e.g. onCreate). */
    fun ensureConnected(): List<Action> {
        if (controllerReady || connecting) return emptyList()
        attempts = 1
        connecting = true
        return listOf(Action.Connect)
    }

    fun requestPlay(songId: String, playWhenReady: Boolean = true): List<Action> {
        if (controllerReady) {
            pendingSongId = null
            return listOf(Action.Execute(songId, playWhenReady))
        }
        // A newer tap replaces an older queued request.
        pendingSongId = songId
        pendingPlayWhenReady = playWhenReady
        if (connecting) return emptyList()
        attempts = 1
        connecting = true
        return listOf(Action.Connect)
    }

    fun onConnected(): List<Action> {
        controllerReady = true
        connecting = false
        attempts = 0
        val pending = pendingSongId ?: return emptyList()
        val playNow = pendingPlayWhenReady
        pendingSongId = null
        pendingPlayWhenReady = true
        return listOf(Action.Execute(pending, playNow))
    }

    fun onConnectFailed(): List<Action> = connectionLost()

    /** The connection attempt produced neither success nor failure in
     *  time; the caller releases the stuck future before calling this. */
    fun onConnectTimeout(): List<Action> = connectionLost()

    private fun connectionLost(): List<Action> {
        connecting = false
        controllerReady = false
        val pending = pendingSongId ?: run {
            // Nobody is waiting on this connection: stay quiet and do not
            // spin retries. The next play request drives a fresh attempt.
            attempts = 0
            return emptyList()
        }
        if (attempts < MAX_ATTEMPTS) {
            attempts += 1
            connecting = true
            return listOf(Action.Connect)
        }
        pendingSongId = null
        attempts = 0
        return listOf(Action.ShowConnectError)
    }

    companion object {
        /** Initial attempt + one retry; after that the user is told. */
        const val MAX_ATTEMPTS = 2
    }
}
