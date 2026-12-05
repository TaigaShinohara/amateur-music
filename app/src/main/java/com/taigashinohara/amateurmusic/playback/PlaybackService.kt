package com.taigashinohara.amateurmusic.playback

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.taigashinohara.amateurmusic.data.Library
import com.taigashinohara.amateurmusic.data.LibraryStore

/**
 * Background playback through a media session: lock-screen / earphone
 * controls and the media notification all come from this session
 * (SPEC_v1 合格ライン).
 *
 * Since v0.9.0 (baseline check #39) this is a MediaLibraryService, not
 * just a MediaSessionService: the same session now also serves the
 * browsable tree Android Auto needs (see [LibraryTree]). Ordinary
 * controllers (the app's own mini player / sheet) connect exactly as
 * before — a library session is a session.
 */
class PlaybackService : MediaLibraryService() {

    private var player: ExoPlayer? = null
    private var session: MediaLibrarySession? = null

    // ---- crossfade (#8): a fade-through at track boundaries ----
    // A true overlap crossfade needs two live players; with one playlist
    // player the honest equivalent is: fade the ending track out over
    // its last seconds, fade the next one in. Driven by a light poll on
    // the service's player; the on/off switch lives in the app's prefs
    // (the sheet's 再生の設定), read live so no rebinding is needed.
    private val fadeHandler = Handler(Looper.getMainLooper())
    private var fadeStep: Runnable? = null
    private var fadeOutStartedForIndex = -1

    // OP-12: the poll exists only while it can possibly act — playing
    // with crossfade on. Through v0.9.0 it ran every 200ms for the
    // service's whole life (paused, crossfade off, nothing loaded),
    // waking the main thread to decide "nothing to do" forever.
    private var pollRunning = false

    private val crossfadePoll = object : Runnable {
        override fun run() {
            if (!pollRunning) return
            tickCrossfade()
            if (pollRunning) fadeHandler.postDelayed(this, CROSSFADE_POLL_MS)
        }
    }

    private fun startCrossfadePoll() {
        if (pollRunning) return
        pollRunning = true
        fadeHandler.post(crossfadePoll)
    }

    private fun stopCrossfadePoll() {
        pollRunning = false
        fadeHandler.removeCallbacks(crossfadePoll)
    }

    private val crossfadePrefListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != "crossfade") return@OnSharedPreferenceChangeListener
            fadeHandler.post {
                val p = player ?: return@post
                if (crossfadeEnabled()) {
                    if (p.isPlaying) startCrossfadePoll()
                } else {
                    stopCrossfadePoll()
                    cancelFade()
                    p.volume = 1f
                }
            }
        }

    private val fadeListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            fadeOutStartedForIndex = -1
            val p = player ?: return
            if (crossfadeEnabled() && p.mediaItemCount > 0 && p.isPlaying) {
                startFade(0f, 1f, CROSSFADE_MS)
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                if (crossfadeEnabled()) startCrossfadePoll()
            } else {
                // A pause must never leave the volume faded down: the
                // next play would start silent. And a paused player
                // needs no poll (OP-12).
                stopCrossfadePoll()
                cancelFade()
                player?.volume = 1f
            }
        }
    }

    private fun crossfadeEnabled(): Boolean =
        getSharedPreferences("amateur", Context.MODE_PRIVATE)
            .getBoolean("crossfade", false)

    private fun tickCrossfade() {
        val p = player ?: return
        if (!crossfadeEnabled()) {
            // Switched off mid-play: restore full volume and put the
            // poll to sleep — it wakes again on the next play.
            if (fadeStep == null && p.volume != 1f) p.volume = 1f
            stopCrossfadePoll()
            return
        }
        if (!p.isPlaying || !p.hasNextMediaItem() ||
            p.repeatMode == Player.REPEAT_MODE_ONE
        ) {
            return
        }
        val duration = p.duration
        if (duration <= 0) return
        val remaining = duration - p.currentPosition
        if (remaining in 1..CROSSFADE_MS &&
            fadeOutStartedForIndex != p.currentMediaItemIndex
        ) {
            fadeOutStartedForIndex = p.currentMediaItemIndex
            startFade(p.volume, 0f, remaining)
        }
    }

    private fun startFade(from: Float, to: Float, durationMs: Long) {
        cancelFade()
        val p = player ?: return
        p.volume = from
        if (durationMs <= 0) {
            p.volume = to
            return
        }
        val steps = (durationMs / CROSSFADE_STEP_MS).toInt().coerceAtLeast(1)
        var step = 0
        val runnable = object : Runnable {
            override fun run() {
                val pl = player ?: return
                step++
                val t = (step.toFloat() / steps).coerceAtMost(1f)
                // OP-12: smoothstep easing instead of a linear ramp —
                // at 50ms steps the volume curve bends at both ends
                // (slow-fast-slow), so the ear hears a fade, not a
                // staircase of 30 equal notches.
                val eased = t * t * (3f - 2f * t)
                pl.volume = from + (to - from) * eased
                if (step < steps) {
                    fadeHandler.postDelayed(this, CROSSFADE_STEP_MS)
                } else {
                    fadeStep = null
                }
            }
        }
        fadeStep = runnable
        fadeHandler.postDelayed(runnable, CROSSFADE_STEP_MS)
    }

    private fun cancelFade() {
        fadeStep?.let { fadeHandler.removeCallbacks(it) }
        fadeStep = null
    }

    // ---- Android Auto library tree (#39) ----

    /** A fresh snapshot per call: the store is one small JSON file, and
     *  reading it at request time means the car always sees the library
     *  as the phone last wrote it (no stale in-service copy). */
    private fun freshSnapshot() = Library(LibraryStore.create(this)).snapshot()

    private val libraryCallback = object : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            controller: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(LibraryTree.rootItem(), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            controller: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val all = LibraryTree.children(parentId, freshSnapshot())
                ?: return Futures.immediateFuture(
                    LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
                )
            val from = (page * pageSize).coerceIn(0, all.size)
            val to = (from + pageSize).coerceIn(from, all.size)
            return Futures.immediateFuture(
                LibraryResult.ofItemList(ImmutableList.copyOf(all.subList(from, to)), params)
            )
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            controller: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val item = LibraryTree.item(mediaId, freshSnapshot())
                ?: return Futures.immediateFuture(
                    LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
                )
            return Futures.immediateFuture(LibraryResult.ofItem(item, null))
        }

        override fun onSetMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            // Controllers like Auto send ids without URIs; resolve each
            // one against the library so playback can actually start.
            val snap = freshSnapshot()
            val resolved = mediaItems.map { item ->
                if (item.localConfiguration != null) item
                else LibraryTree.item(item.mediaId, snap) ?: item
            }
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(resolved, startIndex, startPositionMs)
            )
        }

        override fun onAddMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> {
            val snap = freshSnapshot()
            val resolved = mediaItems.map { item ->
                if (item.localConfiguration != null) item
                else LibraryTree.item(item.mediaId, snap) ?: item
            }
            return Futures.immediateFuture(resolved)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val p = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            // Playback audit PB-06: local files are decoded on the CPU, so
            // without a wake lock the device can suspend mid-song with the
            // screen off and playback stalls. WAKE_MODE_LOCAL keeps the CPU
            // awake while playing (needs the WAKE_LOCK permission, declared
            // in the manifest).
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player = p
        p.addListener(fadeListener)
        getSharedPreferences("amateur", Context.MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(crossfadePrefListener)
        session = MediaLibrarySession.Builder(this, p, libraryCallback).build()
        // OP-12: no poll at startup — it starts with the first play
        // (and only while crossfade is on); see fadeListener.
    }

    override fun onGetSession(
        controllerInfo: MediaSession.ControllerInfo,
    ): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        getSharedPreferences("amateur", Context.MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(crossfadePrefListener)
        fadeHandler.removeCallbacksAndMessages(null)
        session?.run {
            player.release()
            release()
        }
        session = null
        player = null
        super.onDestroy()
    }

    companion object {
        /** Fade length at track boundaries when crossfade is on. */
        const val CROSSFADE_MS = 3_000L
        /** OP-12: 50ms steps (was 100ms) under a smoothstep curve. */
        private const val CROSSFADE_STEP_MS = 50L
        private const val CROSSFADE_POLL_MS = 200L
    }
}
