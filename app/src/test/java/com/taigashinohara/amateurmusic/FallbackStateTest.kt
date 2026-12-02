package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.playback.FallbackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The local-player fallback (v0.7.0): when the MediaSession connection
 * fails for good, the waiting song must still play — and the two engines
 * must never fight over playback.
 */
class FallbackStateTest {

    @Test
    fun playsGoToTheSessionWhileItIsAvailable() {
        val state = FallbackState()
        assertFalse(state.active)
        assertEquals(FallbackState.Route.SESSION, state.routeForPlay())
    }

    @Test
    fun sessionFailureWithWaitingSongActivatesFallbackAndHandsOverTheSong() {
        val state = FallbackState()
        assertEquals("song-1", state.onSessionUnavailable("song-1"))
        assertTrue(state.active)
        assertEquals(FallbackState.Route.LOCAL, state.routeForPlay())
    }

    @Test
    fun sessionFailureWithoutWaitingSongStaysQuietAndInactive() {
        val state = FallbackState()
        assertNull(state.onSessionUnavailable(null))
        assertFalse(state.active)
        assertEquals(FallbackState.Route.SESSION, state.routeForPlay())
    }

    @Test
    fun playsAfterActivationNeverReenterTheSessionFunnel() {
        val state = FallbackState()
        state.onSessionUnavailable("song-1")
        // Every later tap is served locally: no connection retries while
        // the fallback owns playback.
        assertEquals(FallbackState.Route.LOCAL, state.routeForPlay())
        assertEquals(FallbackState.Route.LOCAL, state.routeForPlay())
    }

    @Test
    fun lateControllerMustBeReleasedWhileFallbackIsActive() {
        val state = FallbackState()
        state.onSessionUnavailable("song-1")
        assertTrue(state.onControllerConnected())
    }

    @Test
    fun controllerIsWelcomeWhileFallbackIsInactive() {
        val state = FallbackState()
        assertFalse(state.onControllerConnected())
    }
}
