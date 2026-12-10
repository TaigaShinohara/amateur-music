package com.taigashinohara.amateurmusic.playback

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.taigashinohara.amateurmusic.PlayerWidgetProvider
import com.taigashinohara.amateurmusic.data.EmbeddedArtwork
import com.taigashinohara.amateurmusic.data.Library
import com.taigashinohara.amateurmusic.data.LibraryStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Background playback through a media session: lock-screen / earphone
 * controls and the media notification all come from this session
 * (SPEC_v1 合格ライン). It is a MediaLibraryService: the same session also
 * serves the browsable tree Android Auto needs (see [LibraryTree]).
 *
 * Everything that must keep working while the activity is gone lives here,
 * because playback outlives the screen:
 *  - the sleep timer (and its end-of-track mode),
 *  - the resume position (saved every few seconds while playing),
 *  - the play history / "heard" flag,
 *  - the persisted queue (and its restore after a process restart),
 *  - the home-screen widget's now-playing state.
 * The activity only mirrors state (sleep timer through session extras) and
 * issues commands.
 */
class PlaybackService : MediaLibraryService() {

    private var player: ExoPlayer? = null
    private var session: MediaLibrarySession? = null

    /** The process-wide store: the same instance the activity uses. */
    private lateinit var library: Library
    private val io: ExecutorService = Executors.newSingleThreadExecutor()
    private val recorder = PlayRecorder()
    private lateinit var sleepTimer: SleepTimerController
    private var artworkRefreshId: String? = null
    private var artworkRefreshUntil = 0L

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

    /** A fresh snapshot per call from the shared store, so the car always
     *  sees the library as the phone last wrote it. */
    private fun freshSnapshot() = library.snapshot()

    private fun mayBrowse(session: MediaSession, controller: MediaSession.ControllerInfo): Boolean =
        ControllerPolicy.mayBrowse(
            ControllerPolicy.Caller(
                packageName = controller.packageName,
                isTrusted = controller.isTrusted,
                isMediaNotificationController = session.isMediaNotificationController(controller),
                isAutomotiveController = session.isAutomotiveController(controller),
                isAutoCompanionController = session.isAutoCompanionController(controller),
            ),
            packageName,
        )

    private fun <T> browseDenied(): ListenableFuture<LibraryResult<T>> =
        Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_PERMISSION_DENIED))

    private val libraryCallback = object : MediaLibrarySession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            // Playback control and now-playing metadata are open to every
            // controller (see ControllerPolicy); only library browsing and
            // the app's own commands are narrowed.
            val browse = mayBrowse(session, controller)
            val base = if (browse) {
                MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
            } else {
                MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
            }
            val commands = base
                .buildUpon()
                .apply {
                    if (ControllerPolicy.mayUseCustomCommands(controller.packageName, packageName)) {
                        add(SessionCommand(SleepTimerExtras.COMMAND_SET, Bundle.EMPTY))
                    }
                }
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands)
                .build()
        }

        override fun onPostConnect(session: MediaSession, controller: MediaSession.ControllerInfo) {
            // A controller that connects mid-timer (a rotated activity, a
            // reopened app) learns the timer's state right away.
            session.setSessionExtras(controller, sleepExtras())
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val allowed = customCommand.customAction == SleepTimerExtras.COMMAND_SET &&
                ControllerPolicy.mayUseCustomCommands(controller.packageName, packageName)
            if (!allowed) {
                return Futures.immediateFuture(
                    SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED)
                )
            }
            sleepTimer.apply(args.getInt(SleepTimerExtras.ARG_MODE, SleepTimerState.MODE_OFF))
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            controller: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            if (!mayBrowse(session, controller)) browseDenied()
            else Futures.immediateFuture(LibraryResult.ofItem(LibraryTree.rootItem(), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            controller: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            if (!mayBrowse(session, controller)) return browseDenied()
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
            if (!mayBrowse(session, controller)) return browseDenied()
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
        library = Library(LibraryStore.shared(this))
        sleepTimer = SleepTimerController(
            scheduler = HandlerScheduler(fadeHandler),
            now = { System.currentTimeMillis() },
            pause = { player?.pause() },
            onChanged = { _, firedAtMs ->
                sleepFiredAtMs = firedAtMs
                publishSleepState()
            },
        )
        p.addListener(fadeListener)
        p.addListener(stateListener)
        getSharedPreferences("amateur", Context.MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(crossfadePrefListener)
        session = MediaLibrarySession.Builder(this, p, libraryCallback).build()
        // The crossfade poll starts with the first play (and only while
        // crossfade is on); see fadeListener.
        restoreQueue()
    }

    // ---- state that must survive the activity: see class comment ----

    private fun prefs(): SharedPreferences =
        getSharedPreferences("amateur", Context.MODE_PRIVATE)

    private val stateListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val id = mediaItem?.mediaId
            val refresh = reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                id != null && id == artworkRefreshId &&
                SystemClock.uptimeMillis() < artworkRefreshUntil
            if (refresh) return // our own artwork metadata refresh, not a new track
            recorder.onCurrentItem(
                id, playlistReplaced = reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            )
            sleepTimer.onMediaItemTransition(
                auto = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
            )
            // An automatic roll-over keeps isPlaying true, so no
            // onIsPlayingChanged fires for the new track: record it here.
            if (player?.isPlaying == true) recordListenIfNew()
            persistQueueIndex()
            prepareArtwork(mediaItem)
            publishWidget()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                recordListenIfNew()
                startResumePoll()
            } else {
                stopResumePoll()
                saveResume()
            }
            publishWidget()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                sleepTimer.onPlaybackEnded()
                saveResume()
            }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            // Queue edits (the app's, a lock-screen skip, Auto) keep the
            // persisted copy in step. SOURCE_UPDATE (durations resolving)
            // changes nothing about the list.
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) persistQueue()
        }
    }

    private fun recordListenIfNew() {
        val versionId = recorder.onPlaying() ?: return
        val songId = player?.currentMediaItem
            ?.takeIf { it.mediaId == versionId }
            ?.mediaMetadata?.extras?.getString(MediaItems.EXTRA_SONG_ID)
        io.execute {
            val sid = songId ?: library.songIdOfVersion(versionId) ?: return@execute
            library.setHeard(sid)
            library.recordPlay(sid, versionId, System.currentTimeMillis())
        }
    }

    private val resumePoll = object : Runnable {
        override fun run() {
            saveResume()
            fadeHandler.postDelayed(this, RESUME_SAVE_MS)
        }
    }

    private fun startResumePoll() {
        fadeHandler.removeCallbacks(resumePoll)
        fadeHandler.postDelayed(resumePoll, RESUME_SAVE_MS)
    }

    private fun stopResumePoll() = fadeHandler.removeCallbacks(resumePoll)

    /** Stores where playback stands. A track that ran to its end is stored
     *  as 0 (PlaybackRules.resumePosition), so the next play does not
     *  finish instantly. */
    private fun saveResume() {
        val p = player ?: return
        val item = p.currentMediaItem ?: return
        val versionId = item.mediaId
        val songId = item.mediaMetadata.extras?.getString(MediaItems.EXTRA_SONG_ID)
        val duration = p.duration.takeIf { it > 0 } ?: item.mediaMetadata.durationMs ?: 0L
        val position = PlaybackRules.resumePosition(p.currentPosition, duration)
        io.execute {
            val sid = songId ?: library.songIdOfVersion(versionId) ?: return@execute
            library.saveResume(sid, versionId, position)
        }
    }

    private fun persistQueue() {
        val p = player ?: return
        val ids = (0 until p.mediaItemCount).joinToString(",") { p.getMediaItemAt(it).mediaId }
        prefs().edit()
            .putString("queueIds", ids)
            .putInt("queueIndex", p.currentMediaItemIndex.coerceAtLeast(0))
            .apply()
    }

    private fun persistQueueIndex() {
        val p = player ?: return
        if (p.mediaItemCount == 0) return
        prefs().edit().putInt("queueIndex", p.currentMediaItemIndex.coerceAtLeast(0)).apply()
    }

    /**
     * After a process restart the saved queue comes back paused, at the
     * saved item and (through the resume point) the saved position — here,
     * not in the activity, so a headset / notification play button works
     * without opening the app. A play request that got there first wins.
     */
    private fun restoreQueue() {
        val saved = QueueState.deserialize(prefs().getString("queueIds", null))
        if (saved.isEmpty()) return
        val savedIndex = prefs().getInt("queueIndex", 0)
        val speed = prefs().getFloat("speed", 1.0f)
        io.execute {
            val snap = library.snapshot()
            val ids = saved.filter { snap.hasVersion(it) }
            if (ids.isEmpty()) return@execute
            val startId = saved.getOrNull(savedIndex)?.takeIf { it in ids } ?: ids.first()
            val items = ids.mapNotNull {
                MediaItems.build(snap, it, EmbeddedArtwork.uri(this, it))
            }
            val index = items.indexOfFirst { it.mediaId == startId }.coerceAtLeast(0)
            val startPos = snap.resume?.takeIf { it.versionId == startId }?.positionMs ?: 0L
            fadeHandler.post {
                val p = player ?: return@post
                if (p.mediaItemCount > 0 || items.isEmpty()) return@post
                p.setMediaItems(items, index, startPos)
                p.setPlaybackSpeed(speed)
                p.prepare()
                p.playWhenReady = false
            }
        }
    }

    // ---- artwork: extract ahead, nudge the notification once ----

    /**
     * Extracts the jacket of the current item and the next few, off the
     * main thread, so by the time a track becomes current its picture is
     * already in the disk cache. If the current item's picture only
     * appears after the transition (first-ever play of that file), its
     * metadata is refreshed once so the notification picks it up.
     */
    private fun prepareArtwork(current: MediaItem?) {
        val p = player ?: return
        val start = p.currentMediaItemIndex.coerceAtLeast(0)
        val targets = (start until minOf(p.mediaItemCount, start + ARTWORK_AHEAD)).map {
            val item = p.getMediaItemAt(it)
            item.mediaId to item.localConfiguration?.uri?.toString()
        }
        val currentId = current?.mediaId
        io.execute {
            for ((id, uri) in targets) {
                if (uri == null) continue
                val had = EmbeddedArtwork.cachedFile(this, id) != null
                val file = EmbeddedArtwork.ensureFile(this, id, uri)
                if (file != null && !had && id == currentId) {
                    fadeHandler.post { refreshArtwork(id) }
                }
            }
        }
    }

    private fun refreshArtwork(versionId: String) {
        val p = player ?: return
        for (i in 0 until p.mediaItemCount) {
            val item = p.getMediaItemAt(i)
            if (item.mediaId != versionId) continue
            val bust = System.currentTimeMillis()
            val metadata = item.mediaMetadata.buildUpon()
                .setArtworkUri(EmbeddedArtwork.uri(this, versionId, bust))
                .build()
            artworkRefreshId = versionId
            artworkRefreshUntil = SystemClock.uptimeMillis() + ARTWORK_REFRESH_WINDOW_MS
            try {
                p.replaceMediaItem(i, item.buildUpon().setMediaMetadata(metadata).build())
            } catch (_: Exception) {
                artworkRefreshId = null
            }
            return
        }
    }

    // ---- sleep timer: published to controllers as session extras ----

    private fun sleepExtras(): Bundle {
        val state = sleepTimer.state
        return Bundle().apply {
            putLong(SleepTimerExtras.KEY_DEADLINE_MS, state.deadlineMs ?: -1L)
            putBoolean(SleepTimerExtras.KEY_END_OF_TRACK, state.endOfTrack)
            putLong(SleepTimerExtras.KEY_FIRED_AT_MS, sleepFiredAtMs)
        }
    }

    private var sleepFiredAtMs = 0L

    private fun publishSleepState() {
        session?.setSessionExtras(sleepExtras())
    }

    // ---- widget ----

    private fun publishWidget() {
        val p = player ?: return
        val item = p.currentMediaItem
        val md = item?.mediaMetadata
        val title = md?.title?.toString()
        if (item != null && title != null) {
            val created = md.extras?.getLong(MediaItems.EXTRA_CREATED_AT_MS, 0L) ?: 0L
            val date = if (created > 0L) {
                SimpleDateFormat("yyyy/MM/dd", Locale.JAPAN).format(Date(created))
            } else {
                ""
            }
            val sub = listOf(md.artist?.toString().orEmpty(), date)
                .filter { it.isNotEmpty() }.joinToString(" ・ ")
            PlayerWidgetProvider.saveNowPlaying(
                this, title = title,
                songId = md.extras?.getString(MediaItems.EXTRA_SONG_ID),
                versionId = item.mediaId, sub = sub,
            )
        }
        PlayerWidgetProvider.savePlaying(this, p.isPlaying)
        PlayerWidgetProvider.refreshAll(this)
    }

    override fun onGetSession(
        controllerInfo: MediaSession.ControllerInfo,
    ): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        saveResume()
        val p = player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        saveResume()
        sleepTimer.release()
        getSharedPreferences("amateur", Context.MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(crossfadePrefListener)
        fadeHandler.removeCallbacksAndMessages(null)
        // Lets the resume write queued just above finish, then stops.
        io.shutdown()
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

        /** Resume position is stored this often while playing. */
        private const val RESUME_SAVE_MS = 5_000L

        /** How many upcoming tracks get their jacket extracted ahead. */
        private const val ARTWORK_AHEAD = 3
        private const val ARTWORK_REFRESH_WINDOW_MS = 1_500L
    }
}
