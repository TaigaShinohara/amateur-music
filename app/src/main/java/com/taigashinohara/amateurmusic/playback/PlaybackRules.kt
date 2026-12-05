package com.taigashinohara.amateurmusic.playback

/**
 * Pure position rules for playback, kept separate from the player so they
 * can be unit-tested on the JVM (no real ExoPlayer exists there).
 *
 * Both rules exist because of real failure modes found in the v0.5.0
 * playback audit:
 * - A track that played to the end left its resume point at the very end,
 *   so the next play started at the end and finished instantly.
 * - Switching versions mid-track carried the old position into a shorter
 *   new version; seeking past its end ended playback on the spot.
 */
object PlaybackRules {

    /** Within this distance of the end, a track counts as finished. */
    const val END_MARGIN_MS = 1_000L

    /**
     * Position to store as the resume point. A finished (or past-the-end)
     * track restarts from 0 next time; anything else keeps its position.
     * [durationMs] <= 0 means "unknown" — the position is kept as-is.
     */
    fun resumePosition(positionMs: Long, durationMs: Long): Long {
        if (positionMs <= 0) return 0
        if (durationMs > 0 && positionMs >= durationMs - END_MARGIN_MS) return 0
        return positionMs
    }

    /**
     * A play request counts as stalled when, a few seconds after it was
     * issued, the player is neither playing nor on its way (buffering)
     * even though it was asked to play (playWhenReady). The classic
     * silent case is an audio-focus denial: play() is accepted, nothing
     * ever sounds, and no error is delivered. A deliberate user pause
     * clears playWhenReady, so a pause never trips this.
     */
    fun startStalled(isPlaying: Boolean, isBuffering: Boolean, playWhenReady: Boolean): Boolean =
        !isPlaying && !isBuffering && playWhenReady

    /**
     * Position to carry into another version of the same song: never at or
     * past the new version's end. [newDurationMs] <= 0 means "unknown" —
     * the position is kept as-is.
     */
    fun switchPosition(positionMs: Long, newDurationMs: Long): Long {
        if (positionMs <= 0) return 0
        if (newDurationMs > 0) {
            return positionMs.coerceAtMost((newDurationMs - END_MARGIN_MS).coerceAtLeast(0))
        }
        return positionMs
    }

    /**
     * Plan for switching to another version of the same song.
     * Preserves both the seek position (clamped to the target version's
     * duration when known) and the current play/pause state ([playWhenReady])
     * so switching versions while paused never auto-starts playback.
     */
    data class VersionSwitchPlan(
        val positionMs: Long,
        val playWhenReady: Boolean,
    )

    fun versionSwitchPlan(
        positionMs: Long,
        newDurationMs: Long,
        playWhenReady: Boolean,
    ): VersionSwitchPlan = VersionSwitchPlan(
        positionMs = switchPosition(positionMs, newDurationMs),
        playWhenReady = playWhenReady,
    )

    /**
     * Target of a ±seconds seek (baseline check #4, v0.9.0): the position
     * shifted by [deltaMs], clamped into the track — never before 0 and
     * never at/past the end (seeking onto the very end reads as "the
     * player stopped", the same trap as [switchPosition]).
     * [durationMs] <= 0 means "unknown" — only the lower clamp applies.
     */
    fun seekTarget(positionMs: Long, deltaMs: Long, durationMs: Long): Long {
        val target = positionMs + deltaMs
        if (target <= 0) return 0
        if (durationMs > 0) {
            return target.coerceAtMost((durationMs - END_MARGIN_MS).coerceAtLeast(0))
        }
        return target
    }
}
