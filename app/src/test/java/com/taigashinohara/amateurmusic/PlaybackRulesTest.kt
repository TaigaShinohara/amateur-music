package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.playback.PlaybackRules
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Playback position rules (v0.5.0 playback audit PB-04 / PB-07). Pure JVM:
 * no ExoPlayer exists in this environment, so the rules the player code
 * delegates to are verified here instead.
 */
class PlaybackRulesTest {

    @Test
    fun finishedTrackResumesFromZero() {
        // At the end, and within the end margin, the track counts as done.
        assertEquals(0L, PlaybackRules.resumePosition(60_000L, 60_000L))
        assertEquals(0L, PlaybackRules.resumePosition(59_500L, 60_000L))
        assertEquals(0L, PlaybackRules.resumePosition(61_000L, 60_000L))
    }

    @Test
    fun midTrackPositionIsKeptForResume() {
        assertEquals(42_000L, PlaybackRules.resumePosition(42_000L, 60_000L))
        assertEquals(0L, PlaybackRules.resumePosition(0L, 60_000L))
        // Unknown duration (metadata missing): keep the position as-is.
        assertEquals(42_000L, PlaybackRules.resumePosition(42_000L, 0L))
    }

    @Test
    fun switchPositionNeverLandsAtOrPastNewVersionEnd() {
        // Old position beyond the shorter new version: clamp inside it.
        assertEquals(29_000L, PlaybackRules.switchPosition(50_000L, 30_000L))
        // Position inside the new version: unchanged.
        assertEquals(10_000L, PlaybackRules.switchPosition(10_000L, 30_000L))
    }

    @Test
    fun switchPositionWithUnknownDurationKeepsPosition() {
        assertEquals(50_000L, PlaybackRules.switchPosition(50_000L, 0L))
        assertEquals(0L, PlaybackRules.switchPosition(0L, 30_000L))
    }

    @Test
    fun versionSwitchPlanPreservesPositionAndPlayWhenReady() {
        // Paused at 0:18 -> stays paused at 0:18 on a longer or equal version.
        assertEquals(
            PlaybackRules.VersionSwitchPlan(positionMs = 18_000L, playWhenReady = false),
            PlaybackRules.versionSwitchPlan(positionMs = 18_000L, newDurationMs = 60_000L, playWhenReady = false),
        )
        // Playing at 0:50 -> stays playing, clamped to shorter version's safe end.
        assertEquals(
            PlaybackRules.VersionSwitchPlan(positionMs = 29_000L, playWhenReady = true),
            PlaybackRules.versionSwitchPlan(positionMs = 50_000L, newDurationMs = 30_000L, playWhenReady = true),
        )
        // Paused with unknown target duration -> keeps position and stays paused.
        assertEquals(
            PlaybackRules.VersionSwitchPlan(positionMs = 18_000L, playWhenReady = false),
            PlaybackRules.versionSwitchPlan(positionMs = 18_000L, newDurationMs = 0L, playWhenReady = false),
        )
    }

    @Test
    fun seekTargetClampsToTrackBounds() {
        // ±10-second seek (#4, v0.9.0): plain addition mid-track.
        assertEquals(40_000L, PlaybackRules.seekTarget(30_000L, 10_000L, 60_000L))
        assertEquals(20_000L, PlaybackRules.seekTarget(30_000L, -10_000L, 60_000L))
        // Never before 0.
        assertEquals(0L, PlaybackRules.seekTarget(5_000L, -10_000L, 60_000L))
        // Never into the end margin (seeking there ends the track).
        assertEquals(59_000L, PlaybackRules.seekTarget(55_000L, 10_000L, 60_000L))
        // Unknown duration: forward seeks pass through, backward clamps.
        assertEquals(40_000L, PlaybackRules.seekTarget(30_000L, 10_000L, 0L))
        assertEquals(0L, PlaybackRules.seekTarget(5_000L, -10_000L, 0L))
    }

    @Test
    fun startStalledOnlyWhenAskedToPlayButSilent() {
        // play() accepted (playWhenReady) but nothing playing or loading:
        // the silent stall the watchdog reports (v0.6.0).
        assertEquals(true, PlaybackRules.startStalled(isPlaying = false, isBuffering = false, playWhenReady = true))
        // Playing, or on its way: fine.
        assertEquals(false, PlaybackRules.startStalled(isPlaying = true, isBuffering = false, playWhenReady = true))
        assertEquals(false, PlaybackRules.startStalled(isPlaying = false, isBuffering = true, playWhenReady = true))
        // A deliberate pause clears playWhenReady: never a stall.
        assertEquals(false, PlaybackRules.startStalled(isPlaying = false, isBuffering = false, playWhenReady = false))
    }
}
