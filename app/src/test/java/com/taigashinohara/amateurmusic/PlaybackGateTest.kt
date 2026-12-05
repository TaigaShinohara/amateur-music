package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.playback.PlaybackGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The playback funnel (v0.6.0). Pure JVM: the gate is the state machine
 * that decides Connect / Execute / ShowConnectError, and these tests pin
 * the guarantee the field failure violated — a play request is never
 * silently dropped.
 */
class PlaybackGateTest {

    @Test
    fun requestWhileReadyExecutesImmediately() {
        val gate = PlaybackGate()
        gate.ensureConnected()
        gate.onConnected()
        assertEquals(
            listOf(PlaybackGate.Action.Execute("song-1")),
            gate.requestPlay("song-1"),
        )
        assertNull(gate.pendingSongId)
    }

    @Test
    fun requestWhileDisconnectedStartsConnectionAndQueues() {
        val gate = PlaybackGate()
        assertEquals(
            listOf(PlaybackGate.Action.Connect),
            gate.requestPlay("song-1"),
        )
        assertTrue(gate.connecting)
        assertEquals("song-1", gate.pendingSongId)
    }

    @Test
    fun queuedRequestExecutesOnConnect() {
        val gate = PlaybackGate()
        gate.ensureConnected() // connection already in flight (e.g. from onCreate)
        // Tapping during the connection queues instead of dropping.
        assertEquals(emptyList<PlaybackGate.Action>(), gate.requestPlay("song-1"))
        assertEquals(
            listOf(PlaybackGate.Action.Execute("song-1")),
            gate.onConnected(),
        )
        assertNull(gate.pendingSongId)
        assertTrue(gate.controllerReady)
    }

    @Test
    fun newerTapReplacesQueuedRequest() {
        val gate = PlaybackGate()
        gate.requestPlay("song-old")
        gate.requestPlay("song-new")
        assertEquals(
            listOf(PlaybackGate.Action.Execute("song-new")),
            gate.onConnected(),
        )
    }

    @Test
    fun firstFailureRetriesSecondFailureShowsError() {
        val gate = PlaybackGate()
        gate.requestPlay("song-1")
        assertEquals(
            listOf(PlaybackGate.Action.Connect),
            gate.onConnectFailed(),
        )
        assertEquals(
            listOf(PlaybackGate.Action.ShowConnectError),
            gate.onConnectFailed(),
        )
        // The request is cleared with the error: no zombie retries later.
        assertNull(gate.pendingSongId)
        assertEquals(emptyList<PlaybackGate.Action>(), gate.onConnected())
    }

    @Test
    fun timeoutRetriesThenShowsError() {
        val gate = PlaybackGate()
        gate.requestPlay("song-1")
        assertEquals(
            listOf(PlaybackGate.Action.Connect),
            gate.onConnectTimeout(),
        )
        assertEquals(
            listOf(PlaybackGate.Action.ShowConnectError),
            gate.onConnectTimeout(),
        )
    }

    @Test
    fun failureWithoutPendingRequestStaysQuiet() {
        val gate = PlaybackGate()
        gate.ensureConnected()
        // A background connection failing must not loop retries or pop an
        // error nobody asked for; the next play request starts fresh.
        assertEquals(emptyList<PlaybackGate.Action>(), gate.onConnectFailed())
        assertEquals(
            listOf(PlaybackGate.Action.Connect),
            gate.requestPlay("song-1"),
        )
    }

    @Test
    fun retrySuccessExecutesQueuedRequest() {
        val gate = PlaybackGate()
        gate.requestPlay("song-1")
        gate.onConnectFailed() // -> retry Connect
        assertEquals(
            listOf(PlaybackGate.Action.Execute("song-1")),
            gate.onConnected(),
        )
    }

    @Test
    fun requestPlayPreservesPlayWhenReadyFlag() {
        val readyGate = PlaybackGate()
        readyGate.ensureConnected()
        readyGate.onConnected()
        assertEquals(
            listOf(PlaybackGate.Action.Execute("song-1", playWhenReady = false)),
            readyGate.requestPlay("song-1", playWhenReady = false),
        )

        val queuedGate = PlaybackGate()
        queuedGate.requestPlay("song-2", playWhenReady = false)
        assertEquals(
            listOf(PlaybackGate.Action.Execute("song-2", playWhenReady = false)),
            queuedGate.onConnected(),
        )
    }
}
