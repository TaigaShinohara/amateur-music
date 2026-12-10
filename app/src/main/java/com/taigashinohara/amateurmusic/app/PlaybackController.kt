package com.taigashinohara.amateurmusic.app

import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.taigashinohara.amateurmusic.data.EmbeddedArtwork
import com.taigashinohara.amateurmusic.playback.FallbackState
import com.taigashinohara.amateurmusic.playback.HandlerScheduler
import com.taigashinohara.amateurmusic.playback.MediaItems
import com.taigashinohara.amateurmusic.playback.PlaybackGate
import com.taigashinohara.amateurmusic.playback.PlaybackRules
import com.taigashinohara.amateurmusic.playback.PlaybackService
import com.taigashinohara.amateurmusic.playback.SleepTimerController
import com.taigashinohara.amateurmusic.playback.SleepTimerExtras
import com.taigashinohara.amateurmusic.playback.versionToPlay
import com.taigashinohara.amateurmusic.ui.ShelfQuery
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/** What the screen wants to hear from the player. */
interface PlaybackEvents {
    /** The play state flipped. */
    fun onIsPlayingChanged(isPlaying: Boolean)

    /** A different track is now current. */
    fun onTrackChanged()

    /** One poll tick (about every [PlaybackController.POLL_MS]) once a
     *  player exists; [player] is the active one, or null. */
    fun onPollTick(player: Player?)
}

/**
 * Everything between "play this song" and sound: the connection to the
 * playback service (MediaController), the [PlaybackGate] that funnels every
 * play request, the local fallback player when the service cannot be
 * reached, the transport actions, the sleep timer, and the file / start
 * watchdogs.
 */
class PlaybackController(
    private val env: AppEnv,
    private val audition: AuditionController,
    private val artwork: ArtworkLoader,
    private val events: PlaybackEvents,
) {
    private val activity = env.activity
    private val state = env.state

    /** The queue the transport edits through; set once by the owner (the
     *  two controllers refer to each other). */
    lateinit var queue: QueueController

    /** Play preflight (file-existence check) runs on its own executor,
     *  beside the play request — never in front of it, never queued behind
     *  a Downloads scan on the io executor. */
    private val playIo = Executors.newSingleThreadExecutor()

    private var lastSleepFiredAtMs = -1L
    private var fallbackSleep: SleepTimerController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    // Every play request goes through this gate: it owns the connection
    // state, queues requests while connecting, retries once, and turns a
    // dead connection into an on-screen error (see PlaybackGate).
    private val gate = PlaybackGate()

    // If the session connection fails for good, playback falls back to a
    // local ExoPlayer held here (see FallbackState). One-way switch: while
    // it is active the gate is never consulted again.
    private val fallback = FallbackState()
    private var localPlayer: ExoPlayer? = null

    /** Short human-readable summary of the most recent connection
     *  failure, shown in the error/fallback messages; the full exception
     *  goes to the log (tag AmateurPlayback). */
    private var lastConnectError: String? = null
    private var connectSeq = 0
    private var lastPlayRequestSongId: String? = null
    private var pollingStarted = false

    /** The version the parallel preflight found missing, so the player-error
     *  path does not stack a second toast on the "file not found" one. */
    private var notFoundVersionId: String? = null

    val fallbackActive: Boolean get() = fallback.active

    /** Opens the connection to the playback service. */
    fun start() {
        applyGateActions(gate.ensureConnected())
    }

    /** The activity is closing: the fallback player (owned here) ends with it. */
    fun release() {
        saveFallbackResume()
        fallbackSleep?.release()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        localPlayer?.release()
        localPlayer = null
        playIo.shutdown()
    }

    /**
     * Interprets the gate's decisions. This is the ONLY place connections
     * are started, plays are executed, and connection errors are shown —
     * one path, so a request cannot fall between two half-paths again.
     */
    fun applyGateActions(actions: List<PlaybackGate.Action>) {
        for (action in actions) {
            when (action) {
                PlaybackGate.Action.Connect -> startConnectAttempt()
                is PlaybackGate.Action.Execute -> executePlaySong(action.songId, action.playWhenReady)
                PlaybackGate.Action.ShowConnectError -> onSessionUnavailable()
            }
        }
    }

    /**
     * Fires when a connection attempt produces neither success nor failure
     * within [CONNECT_TIMEOUT_MS]: the stuck future is released (it can
     * never block retries again) and the gate decides — retry, or tell
     * the user.
     */
    private val connectTimeoutRunnable = Runnable {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        lastConnectError = "接続がタイムアウトしました"
        Log.w(TAG, "MediaController connection timed out after ${CONNECT_TIMEOUT_MS}ms")
        if (!env.destroyed) applyGateActions(gate.onConnectTimeout())
    }

    private fun startConnectAttempt() {
        val attempt = ++connectSeq
        try {
            val token = SessionToken(activity, ComponentName(activity, PlaybackService::class.java))
            val future = MediaController.Builder(activity, token)
                .setListener(controllerListener)
                .buildAsync()
            controllerFuture = future
            future.addListener({
                if (attempt != connectSeq || env.destroyed) return@addListener
                env.mainHandler.removeCallbacks(connectTimeoutRunnable)
                controller = try {
                    future.get()
                } catch (e: Exception) {
                    // Never swallow a connection failure silently: the full
                    // exception goes to the log, a short reason is kept for
                    // the on-screen message.
                    val cause = (e as? ExecutionException)?.cause ?: e
                    Log.e(TAG, "MediaController connection failed", cause)
                    lastConnectError = shortConnectReason(cause)
                    null
                }
                val c = controller
                if (c == null) {
                    applyGateActions(gate.onConnectFailed())
                    return@addListener
                }
                if (fallback.onControllerConnected()) {
                    // The fallback player already owns playback: a late
                    // session connection must not take over (no double
                    // playback, no queue theft). Release it and move on.
                    Log.w(TAG, "controller connected while fallback is active; releasing it")
                    controller = null
                    MediaController.releaseFuture(future)
                    return@addListener
                }
                lastConnectError = null
                c.addListener(playerListener)
                startPositionPolling()
                // A play request queued while connecting runs NOW.
                applyGateActions(gate.onConnected())
                // The service restores the saved queue and keeps the sleep
                // timer: pick both up from what the session already holds.
                adoptPlayerState(c)
                readSleepExtras(c.sessionExtras)
                env.screen.render()
            }, MoreExecutors.directExecutor())
            env.mainHandler.postDelayed(connectTimeoutRunnable, CONNECT_TIMEOUT_MS)
        } catch (e: Exception) {
            // Token construction itself can throw (e.g. a manifest without the
            // Media3 service action). Log it and keep the reason — the gate
            // turns it into a retry, then the fallback / visible error.
            Log.e(TAG, "MediaController connection could not start", e)
            lastConnectError = shortConnectReason(e)
            applyGateActions(gate.onConnectFailed())
        }
    }

    /** Session-level updates from the service: the sleep timer's state. */
    private val controllerListener = object : MediaController.Listener {
        override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
            readSleepExtras(extras)
        }
    }

    private fun readSleepExtras(extras: Bundle) {
        val deadline = extras.getLong(SleepTimerExtras.KEY_DEADLINE_MS, -1L)
        state.sleepDeadlineMs = deadline.takeIf { it > System.currentTimeMillis() }
        state.sleepEndOfTrack = extras.getBoolean(SleepTimerExtras.KEY_END_OF_TRACK, false)
        val firedAt = extras.getLong(SleepTimerExtras.KEY_FIRED_AT_MS, 0L)
        if (lastSleepFiredAtMs >= 0L && firedAt > lastSleepFiredAtMs && firedAt > 0L) {
            Toast.makeText(activity, "スリープタイマーで停止しました", Toast.LENGTH_SHORT).show()
        }
        lastSleepFiredAtMs = firedAt
        if (!env.destroyed) env.screen.scheduleRender()
    }

    /** Takes over whatever the session already holds (a queue the service
     *  restored after a restart, or one activity activity did not start). */
    private fun adoptPlayerState(c: Player) {
        if (c.mediaItemCount == 0) return
        val ids = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }
        state.queue.setAll(ids)
        c.currentMediaItem?.mediaId?.let { id ->
            state.currentVersionId = id
            state.snapshot?.version(id)?.let { state.loadedSongId = it.songId }
        }
        c.setPlaybackSpeed(state.playbackSpeed)
    }

    /** One-line reason for the screen; the full exception is in the log. */
    private fun shortConnectReason(e: Throwable): String = when {
        e is IllegalArgumentException &&
            e.message?.contains("Failed to resolve SessionToken") == true ->
            "再生サービスの宣言が見つかりません"
        e is SecurityException -> "再生サービスの権限エラーです"
        else -> e.message?.takeIf { it.isNotBlank() }?.take(48)
            ?: e.javaClass.simpleName
    }

    private fun showConnectErrorToast() {
        val reason = lastConnectError?.let { "（理由：$it）" } ?: ""
        Toast.makeText(
            activity,
            "再生の準備ができませんでした$reason",
            Toast.LENGTH_LONG,
        ).show()
    }

    // ---------- local fallback player ----------

    /** The player every screen reads and controls: the session controller
     *  normally, the local fallback player once it has taken over. Both
     *  are Media3 [Player]s, so all transport code is shared. */
    fun activePlayer(): Player? =
        if (fallback.active) localPlayer else controller

    /**
     * The session connection failed for good. If a song was waiting, it
     * starts on the local fallback player instead of dying with the
     * connection; with nothing waiting, the error is simply shown.
     */
    private fun onSessionUnavailable() {
        val songId = fallback.onSessionUnavailable(lastPlayRequestSongId)
        if (songId == null) {
            showConnectErrorToast()
            return
        }
        startFallbackPlayback(songId, announce = true)
    }

    /**
     * Plays [songId] on the local fallback player. Honest limits, told to
     * the user when the fallback takes over: no media notification / lock
     * screen controls, and playback ends when activity screen is closed,
     * because the activity owns the player.
     */
    private fun startFallbackPlayback(songId: String, announce: Boolean) {
        try {
            ensureLocalPlayer()
        } catch (e: Exception) {
            Log.e(TAG, "local fallback player could not be created", e)
            lastConnectError = shortConnectReason(e)
            showConnectErrorToast()
            return
        }
        if (announce) {
            // The full explanation (with the reason) is shown the first time
            // the fallback takes over; later takeovers use the short form.
            // The limit itself (playback ends when the screen closes) is
            // safety information and stays in both.
            val firstTime = !env.prefs().getBoolean("fallbackAnnounced", false)
            if (firstTime) {
                env.prefs().edit().putBoolean("fallbackAnnounced", true).apply()
                val reason = lastConnectError?.let { "（理由：$it）" } ?: ""
                Toast.makeText(
                    activity,
                    "再生サービスに接続できませんでした$reason。簡易再生します（画面を閉じると再生は止まります）",
                    Toast.LENGTH_LONG,
                ).show()
            } else {
                Toast.makeText(
                    activity,
                    "接続できませんでした。簡易再生中（画面を閉じると止まります）",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
        executePlaySong(songId)
    }

    private fun ensureLocalPlayer(): ExoPlayer {
        localPlayer?.let { return it }
        val p = ExoPlayer.Builder(activity)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        p.addListener(playerListener)
        localPlayer = p
        fallbackSleep = SleepTimerController(
            scheduler = HandlerScheduler(env.mainHandler),
            now = { System.currentTimeMillis() },
            pause = {
                localPlayer?.pause()
                Toast.makeText(activity, "スリープタイマーで停止しました", Toast.LENGTH_SHORT).show()
            },
            onChanged = { timer, _ ->
                state.sleepDeadlineMs = timer.deadlineMs
                state.sleepEndOfTrack = timer.endOfTrack
                env.screen.scheduleRender()
            },
        )
        startPositionPolling()
        return p
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            events.onIsPlayingChanged(isPlaying)
            if (!isPlaying) saveFallbackResume()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (fallback.active) {
                // Only the local fallback player is the activity's own: the
                // session player's sleep timer / history live in the service.
                fallbackSleep?.onMediaItemTransition(
                    auto = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
                )
            }
            mediaItem?.mediaId?.let { mediaId ->
                state.currentVersionId = mediaId
                state.snapshot?.version(mediaId)?.let { version ->
                    state.loadedSongId = version.songId
                    if (fallback.active &&
                        reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
                    ) {
                        env.io.execute {
                            env.library.recordPlay(
                                version.songId, version.id, System.currentTimeMillis(),
                            )
                        }
                    }
                    artwork.ensure(version.id)
                }
            }
            queue.syncFromPlayer()
            events.onTrackChanged()
            env.screen.scheduleRender()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (fallback.active && playbackState == Player.STATE_ENDED) {
                fallbackSleep?.onPlaybackEnded()
            }
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            // Queue edits (ours, or a lock-screen skip changing the
            // timeline) keep the model and the persisted copy in step.
            queue.syncFromPlayer()
        }

        override fun onPlayerError(error: PlaybackException) {
            // A dead file (deleted/moved after import) or an undecodable
            // format must not fail silently: surface it, and move on to the
            // next queued song when there is one. If the parallel preflight
            // already reported activity exact file as missing, its message is the
            // clearer one — do not stack activity one on top.
            val erroredId = activePlayer()?.currentMediaItem?.mediaId
            if (erroredId != null && erroredId == notFoundVersionId) {
                notFoundVersionId = null
            } else {
                Toast.makeText(
                    activity,
                    "このファイルは再生できませんでした",
                    Toast.LENGTH_LONG,
                ).show()
            }
            val c = activePlayer() ?: return
            if (c.hasNextMediaItem()) {
                c.seekToNextMediaItem()
                c.prepare()
                c.play()
            }
        }
    }

    /**
     * The one entry point for "play activity song" (shelf rows, the resume
     * card, the mini player and the Now play button all land here).
     *
     * The choice is reflected on screen immediately (the mini player
     * shows the tapped song even while the connection is still being
     * established), the file's existence is checked before anything is
     * queued, and the gate then guarantees the request either reaches
     * play() or ends in a visible error.
     */
    fun requestPlaySong(songId: String) {
        audition.stop()
        val snap = state.snapshot ?: return
        val version = snap.versionToPlay(songId)
        version?.let { state.currentVersionId = it.id }
        env.screen.render()
        lastPlayRequestSongId = songId
        // The play request goes out NOW, on activity tap; the file-existence
        // check and the jacket extraction run BESIDE it (own executor),
        // never in front of it. Once the fallback owns playback, requests
        // never go back to the session funnel (no retries, no double play).
        if (fallback.routeForPlay() == FallbackState.Route.LOCAL) {
            startFallbackPlayback(songId, announce = false)
        } else {
            applyGateActions(gate.requestPlay(songId))
        }
        if (version != null) {
            // The jacket lands when it lands; the sheet / mini player
            // swap it in on arrival (ensureArtwork re-renders).
            artwork.ensure(version.id)
            // The existence check, in parallel: a file deleted/moved
            // after import must still be reported honestly — but as a
            // follow-up, not a gate. If the player has already taken
            // the song and the file turns out to be gone, stop it and
            // say why; if the player errors first, its own path (with
            // the not-found suppression) covers it.
            playIo.execute {
                if (isUriPlayable(version.uri)) return@execute
                env.mainHandler.post {
                    // A newer tap supersedes activity request.
                    if (env.destroyed || lastPlayRequestSongId != songId) return@post
                    val c = activePlayer() ?: return@post
                    if (c.currentMediaItem?.mediaId != version.id) return@post
                    notFoundVersionId = version.id
                    c.stop()
                    Toast.makeText(
                        activity,
                        "ファイルが見つかりませんでした（削除・移動された可能性があります）",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    /** True when [uriStr] can actually be opened for reading right now. */
    private fun isUriPlayable(uriStr: String): Boolean {
        return try {
            val uri = Uri.parse(uriStr)
            when (uri.scheme) {
                "content" -> activity.contentResolver.openInputStream(uri)?.use { true } ?: false
                "file" -> uri.path?.let { File(it).exists() } ?: false
                else -> true // Unknown scheme: let the player try; its error path reports.
            }
        } catch (_: Exception) {
            false
        }
    }

    /** Executes a play on the active player (session controller, or the
     *  local fallback player once it has taken over). If the session
     *  player was expected but lost anyway, the request re-enters the
     *  funnel instead of being dropped. */
    private fun executePlaySong(songId: String, playWhenReady: Boolean = true) {
        val snap = state.snapshot ?: return
        val c = activePlayer() ?: run {
            applyGateActions(gate.requestPlay(songId, playWhenReady))
            return
        }
        // Playlist = the list the user is looking at: ShelfQuery's visible
        // list (filter, search and sort applied), one chosen version per
        // song, so playing from ★だけ never advances into unstarred songs.
        // Items and the start index are built in a single pass so they can
        // never drift apart.
        val visible = ShelfQuery.visible(snap, state.filter, state.searchQuery, state.sort)
        val items = mutableListOf<MediaItem>()
        var startIndex = -1
        var startPos = 0L
        for (swv in visible) {
            val chosen = snap.versionToPlay(swv.song.id) ?: continue
            val item = mediaItem(chosen.id) ?: continue
            if (swv.song.id == songId) {
                startIndex = items.size
                state.currentVersionId = chosen.id
                if (snap.resume?.songId == songId) startPos = snap.resume.positionMs
            }
            items.add(item)
        }
        if (items.isEmpty() || startIndex < 0) return
        state.loadedSongId = songId
        c.setMediaItems(items, startIndex, startPos)
        c.setPlaybackSpeed(state.playbackSpeed)
        c.prepare()
        c.playWhenReady = playWhenReady
        // The queue model takes the same ids in the same order. Persisting
        // it (restart restore), the history entry and the "heard" flag are
        // the service's job: it sees activity playlist arrive and the first
        // audible play, whether or not activity screen is still around.
        state.queue.setAll(items.map { it.mediaId })
        queue.persist()
        if (fallback.active) {
            val startedVersion = state.currentVersionId
            env.io.execute {
                env.library.setHeard(songId)
                if (startedVersion != null) {
                    env.library.recordPlay(songId, startedVersion, System.currentTimeMillis())
                }
            }
        }
        env.screen.render()
        if (playWhenReady) armStartWatchdog()
    }

    /**
     * After a play is issued, check once that sound is actually on its
     * way. The silent case activity catches: play() is accepted but playback
     * never begins (e.g. audio focus held by another app) — no error is
     * delivered, the position just never moves. A deliberate pause clears
     * playWhenReady, so it never trips activity (PlaybackRules.startStalled).
     */
    fun armStartWatchdog() {
        env.mainHandler.postDelayed(object : Runnable {
            override fun run() {
                if (env.destroyed) return
                val c = activePlayer() ?: return
                if (PlaybackRules.startStalled(
                        isPlaying = c.isPlaying,
                        isBuffering = c.playbackState == Player.STATE_BUFFERING,
                        playWhenReady = c.playWhenReady,
                    )
                ) {
                    Toast.makeText(
                        activity,
                        "再生が始まりませんでした（他のアプリが音声を使用中の可能性があります）",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }, START_WATCHDOG_MS)
    }


    private fun startPositionPolling() {
        if (pollingStarted) return
        pollingStarted = true
        env.mainHandler.post(object : Runnable {
            override fun run() {
                if (env.destroyed) return
                events.onPollTick(activePlayer())
                env.mainHandler.postDelayed(this, POLL_MS)
            }
        })
    }

    /** With the session player the service saves the position. Only the
     *  local fallback player (no service) is saved from here. */
    fun saveFallbackResume() {
        if (!fallback.active) return
        val c = activePlayer() ?: return
        val versionId = c.currentMediaItem?.mediaId ?: return
        val snap = state.snapshot ?: return
        val version = snap.version(versionId) ?: return
        // A track that ran to the end stores 0, not its end, as the resume
        // point (PlaybackRules), so the next play does not finish instantly.
        val dur = c.duration.takeIf { it > 0 } ?: version.durationMs
        val pos = PlaybackRules.resumePosition(c.currentPosition, dur)
        env.io.execute { env.library.saveResume(version.songId, version.id, pos) }
    }

    /** A queue item for [versionId]. The jacket is referenced by URI (no
     *  disk read here, no picture bytes through the session IPC); the
     *  service extracts it ahead of playback. */
    fun mediaItem(versionId: String): MediaItem? {
        val snap = state.snapshot ?: return null
        return MediaItems.build(snap, versionId, EmbeddedArtwork.uri(activity, versionId))
    }

    fun togglePlayPause() {
        audition.stop()
        val c = activePlayer()
        if (c != null && c.mediaItemCount > 0) {
            if (c.isPlaying) {
                c.pause()
            } else {
                // play() alone does not restart a player that ran to the end
                // (STATE_ENDED) or stopped on an error (STATE_IDLE): rewind /
                // re-prepare first, then play.
                when (c.playbackState) {
                    Player.STATE_ENDED -> c.seekToDefaultPosition()
                    Player.STATE_IDLE -> c.prepare()
                }
                c.play()
                armStartWatchdog()
            }
            env.screen.render()
            return
        }
        // Nothing is loaded in the player (or the controller is not up yet):
        // start the song on screen through the funnel — the displayed song
        // first, the resume song second.
        val snap = state.snapshot ?: return
        val songId = state.currentVersionId?.let { snap.version(it)?.songId }
            ?: snap.resume?.songId
            ?: return
        requestPlaySong(songId)
    }

    /** Transport buttons on いま: walk the existing shelf-order playlist —
     *  the same queue the lock-screen next/previous already uses. */
    fun nextTrack() {
        try {
            activePlayer()?.seekToNext()
        } catch (_: Exception) {
            // No live player (e.g. JVM tests): nothing to skip.
        }
    }

    fun previousTrack() {
        try {
            activePlayer()?.seekToPrevious()
        } catch (_: Exception) {
            // No live player (e.g. JVM tests): nothing to skip.
        }
    }

    // --- transport additions ---------------------------------------

    fun toggleShuffle() {
        val p = activePlayer() ?: return
        p.shuffleModeEnabled = !p.shuffleModeEnabled
        env.screen.render()
    }

    fun toggleRepeat() {
        val p = activePlayer() ?: return
        // OFF -> ALL -> ONE -> OFF, the mainstream cycle; the sheet's
        // repeat icon shows the "1" while ONE is active.
        p.repeatMode = when (p.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        env.screen.render()
    }

    fun seekBy(deltaMs: Long) {
        val p = activePlayer() ?: return
        p.seekTo(PlaybackRules.seekTarget(p.currentPosition, deltaMs, p.duration))
        env.screen.render()
    }

    fun cycleSpeed() {
        val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        val next = speeds.firstOrNull { it > state.playbackSpeed + 0.001f } ?: speeds.first()
        state.playbackSpeed = next
        env.prefs().edit().putFloat("speed", next).apply()
        activePlayer()?.setPlaybackSpeed(next)
        env.screen.render()
    }

    fun setVolume(level: Int) {
        activity.getSystemService(android.media.AudioManager::class.java)
            ?.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, level, 0)
    }

    fun selectVersion(versionId: String) {
        val snap = state.snapshot ?: return
        val target = snap.version(versionId) ?: return
        val c = activePlayer()
        val pos = c?.currentPosition
            ?: snap.resume?.takeIf { it.songId == target.songId }?.positionMs
            ?: 0L
        val plan = PlaybackRules.versionSwitchPlan(
            positionMs = pos,
            newDurationMs = target.durationMs,
            playWhenReady = c?.playWhenReady == true,
        )
        state.currentVersionId = versionId
        env.io.execute { env.library.saveResume(target.songId, target.id, plan.positionMs) }
        if (c != null && c.mediaItemCount > 0) {
            val currentIdx = c.currentMediaItemIndex
            val currentSongId = c.currentMediaItem?.mediaId?.let { snap.version(it)?.songId }
            if (currentSongId == target.songId && currentIdx in 0 until c.mediaItemCount) {
                mediaItem(versionId)?.let { replacement ->
                    val updatedItems = (0 until c.mediaItemCount).map { i ->
                        if (i == currentIdx) replacement else c.getMediaItemAt(i)
                    }
                    c.setMediaItems(updatedItems, currentIdx, plan.positionMs)
                    c.playWhenReady = plan.playWhenReady
                    c.prepare()
                    state.queue.setAll(updatedItems.map { it.mediaId })
                    queue.persist()
                }
            }
        }
        env.screen.render()
    }

    fun seekTo(positionMs: Long) {
        activePlayer()?.seekTo(positionMs)
    }

    /** Sets the timer where it runs: in the playback service (so it keeps
     *  working with activity screen gone), or on the local fallback player. */
    fun setSleepTimer(mode: Int) {
        if (fallback.active) {
            fallbackSleep?.apply(mode)
            return
        }
        val c = controller
        if (c == null) {
            Toast.makeText(activity, "再生サービスに接続できていません", Toast.LENGTH_SHORT).show()
            return
        }
        val args = Bundle().apply { putInt(SleepTimerExtras.ARG_MODE, mode) }
        c.sendCustomCommand(SessionCommand(SleepTimerExtras.COMMAND_SET, Bundle.EMPTY), args)
        // The label follows the session extras the service publishes back.
    }


    companion object {
        /** Log tag for connection diagnostics: every connection failure lands
         *  here with its full exception. */
        const val TAG = "AmateurPlayback"

        /** A controller connection that has neither succeeded nor failed
         *  within this window counts as stuck and is retried. */
        const val CONNECT_TIMEOUT_MS = 4_000L

        /** After issuing play, sound must be on its way within this
         *  window or the user is told (PlaybackRules.startStalled). */
        const val START_WATCHDOG_MS = 2_500L

        /** Position polling grain: fine enough that the seek bar flows
         *  instead of stepping. */
        const val POLL_MS = 100L
    }
}
