package com.taigashinohara.amateurmusic.playback

/**
 * Chooses between the MediaSession path (MediaController → PlaybackService)
 * and the local fallback player (an ExoPlayer held by the activity), and
 * owns the one-way switch between them.
 *
 * Why this exists (v0.7.0): the session connection can fail on a real
 * device for reasons outside the play funnel's control — through v0.6.0
 * it failed deterministically because the manifest declared the wrong
 * service action, so Media3's SessionToken constructor threw before any
 * binding happened. A music player whose only path is the session has a
 * single point of total failure. When the session is unavailable for
 * good, playback falls back to a local player so the song still plays;
 * the honest trade-off is that background playback and lock-screen
 * controls are unavailable while the fallback is active (the activity
 * owns the player, so closing the screen ends playback).
 *
 * The switch is one-way for the life of the activity, which is what makes
 * double playback impossible:
 * - while the fallback is active, play requests never re-enter the
 *   session funnel (no connection retries), and
 * - a controller that finishes connecting late is released by the caller
 *   instead of taking over (see [onControllerConnected]).
 *
 * Pure JVM (no Android types) so the whole machine is unit-testable.
 */
class FallbackState {

    enum class Route { SESSION, LOCAL }

    /** True once the local fallback player has taken over. */
    var active: Boolean = false
        private set

    /** Which engine should serve a play request right now. */
    fun routeForPlay(): Route = if (active) Route.LOCAL else Route.SESSION

    /**
     * The session connection failed for good (the gate emitted
     * ShowConnectError). Activates the fallback and returns the song to
     * start on the local player, or null when nobody was waiting for a
     * song (stay quiet; do not activate speculatively).
     */
    fun onSessionUnavailable(pendingSongId: String?): String? {
        if (pendingSongId == null) return null
        active = true
        return pendingSongId
    }

    /**
     * A controller finished connecting. Returns true when the caller must
     * release it immediately: while the fallback is playing, a late
     * session connection must never take over the queue or the sound.
     */
    fun onControllerConnected(): Boolean = active
}
