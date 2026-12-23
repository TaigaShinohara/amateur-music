package com.taigashinohara.amateurmusic.app

import android.widget.Toast
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.taigashinohara.amateurmusic.data.PendingItem

/**
 * Preview player for the 「入れる」 cards: listen to a pending file before
 * deciding where it goes. It never overlaps the main player — starting a
 * preview pauses it, and the main player's own start stops the preview.
 */
class AuditionController(
    private val env: AppEnv,
    /** The main player (session controller or local fallback), if any. */
    private val mainPlayer: () -> Player?,
) {
    private var player: ExoPlayer? = null

    /** The pending file being previewed (playing or paused), if any. */
    var pendingId: String? = null
        private set

    val isPlaying: Boolean get() = player?.isPlaying == true

    /** How far the preview is, 0..1. */
    val fraction: Float
        get() {
            val p = player ?: return 0f
            val total = p.duration
            return if (pendingId != null && total > 0) p.currentPosition.toFloat() / total else 0f
        }

    /** Play / pause the preview of [item]; starting another file's preview
     *  replaces the current one. */
    fun toggle(item: PendingItem) {
        val activity = env.activity
        val existing = player
        if (pendingId == item.id && existing != null) {
            if (existing.isPlaying) {
                existing.pause()
            } else {
                mainPlayer()?.takeIf { it.isPlaying }?.pause()
                if (existing.playbackState == Player.STATE_ENDED) {
                    existing.seekTo(0L)
                }
                existing.play()
            }
            env.screen.render()
            return
        }
        mainPlayer()?.takeIf { it.isPlaying }?.pause()
        try {
            val p = existing ?: ExoPlayer.Builder(activity)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    /* handleAudioFocus = */ true,
                )
                .build().also { created ->
                    created.addListener(object : Player.Listener {
                        override fun onIsPlayingChanged(isPlaying: Boolean) {
                            if (!env.destroyed) env.screen.scheduleRender()
                        }

                        override fun onPlaybackStateChanged(playbackState: Int) {
                            if (playbackState == Player.STATE_ENDED) {
                                pendingId = null
                                if (!env.destroyed) env.screen.scheduleRender()
                            }
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            pendingId = null
                            if (!env.destroyed) {
                                Toast.makeText(
                                    activity,
                                    "このファイルは試聴できませんでした",
                                    Toast.LENGTH_SHORT,
                                ).show()
                                env.screen.scheduleRender()
                            }
                        }
                    })
                    player = created
                }
            pendingId = item.id
            p.setMediaItem(MediaItem.fromUri(item.uri))
            p.prepare()
            p.play()
            env.screen.render()
        } catch (_: Exception) {
            pendingId = null
            Toast.makeText(activity, "試聴を開始できませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    fun stop() {
        pendingId = null
        player?.let {
            it.stop()
            it.clearMediaItems()
        }
    }

    fun release() {
        player?.release()
        player = null
    }
}
