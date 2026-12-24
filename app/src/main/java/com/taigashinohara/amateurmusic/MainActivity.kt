package com.taigashinohara.amateurmusic

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.Player
import com.taigashinohara.amateurmusic.app.AppChrome
import com.taigashinohara.amateurmusic.app.AppEnv
import com.taigashinohara.amateurmusic.app.ArtworkLoader
import com.taigashinohara.amateurmusic.app.AuditionController
import com.taigashinohara.amateurmusic.app.ImportController
import com.taigashinohara.amateurmusic.app.PlaybackController
import com.taigashinohara.amateurmusic.app.PlaybackEvents
import com.taigashinohara.amateurmusic.app.QueueController
import com.taigashinohara.amateurmusic.app.ScreenHost
import com.taigashinohara.amateurmusic.app.SheetController
import com.taigashinohara.amateurmusic.app.SongActions
import com.taigashinohara.amateurmusic.app.WaveformLoader
import com.taigashinohara.amateurmusic.data.Library
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.LibraryStore
import com.taigashinohara.amateurmusic.data.PendingItem
import com.taigashinohara.amateurmusic.data.SampleData
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.playback.PlaybackRules
import com.taigashinohara.amateurmusic.ui.InboxList
import com.taigashinohara.amateurmusic.ui.InboxState
import com.taigashinohara.amateurmusic.ui.ScreenCallbacks
import com.taigashinohara.amateurmusic.ui.ShelfActions
import com.taigashinohara.amateurmusic.ui.ShelfFilter
import com.taigashinohara.amateurmusic.ui.ShelfList
import com.taigashinohara.amateurmusic.ui.ShelfSort
import com.taigashinohara.amateurmusic.ui.ShelfState
import com.taigashinohara.amateurmusic.ui.Ui
import java.util.concurrent.Executors

class MainActivity : ComponentActivity(), ScreenCallbacks {

    private val io = Executors.newSingleThreadExecutor()

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var library: Library
    private lateinit var env: AppEnv
    private val state get() = env.state
    private lateinit var playback: PlaybackController
    private lateinit var queueCtl: QueueController
    private lateinit var actions: SongActions
    private lateinit var importer: ImportController
    private lateinit var audition: AuditionController
    private lateinit var artwork: ArtworkLoader
    private lateinit var waves: WaveformLoader
    private lateinit var sheet: SheetController
    private lateinit var chrome: AppChrome

    /** Render coalescing: at most one queued full render per frame, however
     *  many state changes arrive together. */
    private var renderQueued = false

    /** The three lists live as long as the activity: state changes submit a
     *  new item list and DiffUtil updates only the rows that differ, so
     *  scroll positions (per tab and in the sheet), the search field and the
     *  title collapse persist without any save/restore. */
    private lateinit var shelfList: ShelfList
    private lateinit var inboxList: InboxList

    /** Search renders are debounced (first keystroke immediate, bursts
     *  coalesce into one trailing render). */
    private var lastSearchRenderMs = 0L
    private val searchRenderRunnable = Runnable {
        lastSearchRenderMs = android.os.SystemClock.uptimeMillis()
        if (!env.destroyed) render()
    }

    private val screenHost = object : ScreenHost {
        override fun render() = this@MainActivity.render()
        override fun scheduleRender() = this@MainActivity.scheduleRender()
        override fun refresh() = this@MainActivity.refresh()
        override fun adoptSnapshot(snap: LibrarySnapshot) = this@MainActivity.adoptSnapshot(snap)
    }

    private val playbackEvents = object : PlaybackEvents {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) state.playerTouched = true
            // Red follows the sound: the shelf row, the mini player, the sheet.
            scheduleRender()
        }

        override fun onTrackChanged() = sheet.onTrackChanged()

        override fun onPollTick(player: Player?) {
            audition.pendingId?.let { inboxList.syncAudition(it, audition.fraction) }
            if (player == null) return
            val playing = player.isPlaying
            chrome.syncWithPlayer(player, playing)
            sheet.syncWithPlayer(player, playing)
        }
    }

    private val shelfActions = object : ShelfActions {
        override fun onSearchToggle() {
            state.searchOpen = !state.searchOpen
            if (state.searchOpen) {
                state.justOpenedSearch = true
            } else {
                state.searchQuery = ""
            }
            render()
        }

        override fun onSearchQuery(query: String) {
            // The first keystroke renders at once; a burst of typing
            // coalesces into one trailing render, not one per character.
            if (query == state.searchQuery) return
            state.searchQuery = query
            val now = android.os.SystemClock.uptimeMillis()
            mainHandler.removeCallbacks(searchRenderRunnable)
            if (now - lastSearchRenderMs >= SEARCH_DEBOUNCE_MS) {
                lastSearchRenderMs = now
                render()
            } else {
                mainHandler.postDelayed(searchRenderRunnable, SEARCH_DEBOUNCE_MS)
            }
        }

        override fun onSortTap() = actions.showSortDialog()

        override fun onFilter(filter: ShelfFilter) {
            state.filter = filter
            render()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.applyTheme(this)
        // Ensure status bar and nav bar icons match light/dark theme cleanly.
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !Ui.isDark()
            isAppearanceLightNavigationBars = !Ui.isDark()
        }
        // The process-wide store: the playback service writes to the very
        // same instance (resume, history), so there is one in-memory copy.
        library = Library(LibraryStore.shared(this))
        env = AppEnv(this, library, io, mainHandler)
        env.screen = screenHost
        importer = ImportController(env)
        artwork = ArtworkLoader(env)
        waves = WaveformLoader(env)
        audition = AuditionController(env) { playback.activePlayer() }
        playback = PlaybackController(env, audition, artwork, playbackEvents)
        queueCtl = QueueController(env, playback, audition)
        playback.queue = queueCtl
        sheet = SheetController(env, playback, artwork, waves, this)
        chrome = AppChrome(env, playback, artwork, waves) { sheet.open() }
        actions = SongActions(env, playback, queueCtl, audition)
        // Rotation recreates the activity; the selected tab / sheet survive
        // through the saved state. The sleep timer does not need it: it
        // lives in the service and is re-read from the session extras when
        // the controller reconnects.
        if (savedInstanceState != null) {
            state.tab = savedInstanceState.getInt("tab", 0).coerceIn(0, 1)
            state.sheetOpen = savedInstanceState.getBoolean("sheetOpen", false)
            state.sheetTab = savedInstanceState.getInt("sheetTab", 0).coerceIn(0, 2)
        }

        // Persisted view/transport preferences.
        state.sort = ShelfSort.fromName(prefs().getString("shelfSort", null))
        state.playbackSpeed = prefs().getFloat("speed", 1.0f)

        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        root.addView(chrome.contentFrame)
        root.addView(chrome.miniPlayer)
        root.addView(chrome.tabBar)
        // The expanded player sheet is the topmost layer: it covers the
        // tabs and the mini player while open and
        // supports smooth vertical drag-to-dismiss.
        root.addView(sheet.frame)
        shelfList = ShelfList(this, this, shelfActions)
        inboxList = InboxList(this, this)
        setContentView(root)
        // render() replaces the loading state once the first snapshot lands.
        chrome.showLoading()
        // Back closes the sheet before it leaves the app.
        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (state.sheetOpen) {
                        sheet.close()
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            },
        )
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            chrome.applyInsets(bars.top, bars.bottom)
            // The sheet is full-screen: its own content keeps clear of
            // the status bar and the gesture area instead.
            sheet.applyInsets(bars.top, bars.bottom)
            insets
        }

        io.execute {
            SampleData.seedIfEmpty(this, library)
            mainHandler.post { refresh() }
        }
        playback.start()
        importer.start()
    }

    override fun onResume() {
        super.onResume()
        importer.onResume()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", state.tab)
        outState.putBoolean("sheetOpen", state.sheetOpen)
        outState.putInt("sheetTab", state.sheetTab)
    }

    override fun onDestroy() {
        // Stop the position polling loop and any pending sleep-timer callback
        // with this instance: a loop left running would keep polling a
        // detached view hierarchy after every rotation.
        env.destroyed = true
        sheet.cancelAnimation()
        chrome.cancelAnimations()
        mainHandler.removeCallbacksAndMessages(null)
        importer.stop()
        playback.release()
        audition.release()
        waves.release()
        io.shutdown()
        super.onDestroy()
    }

    private fun prefs() = getSharedPreferences("amateur", Context.MODE_PRIVATE)

    fun refresh() {
        io.execute {
            val snap = library.snapshot()
            mainHandler.post { adoptSnapshot(snap) }
        }
    }

    /** Takes a fresh library snapshot as the screen's truth, and brings the
     *  player in line with it: a deleted / unbundled / retired / vanished
     *  version must not stay queued (it would keep playing). */
    private fun adoptSnapshot(snap: LibrarySnapshot) {
        if (env.destroyed) return
        state.snapshot = snap
        queueCtl.purgeStaleItems(snap)
        val current = state.currentVersionId
        if (current == null) {
            state.currentVersionId = snap.resume?.versionId
        } else if (!snap.hasVersion(current)) {
            state.currentVersionId = playback.activePlayer()?.currentMediaItem?.mediaId
                ?.takeIf { snap.hasVersion(it) }
            if (state.currentVersionId == null) {
                state.loadedSongId = null
                state.sheetOpen = false
            }
        }
        scheduleRender()
    }

    /**
     * Coalesced render. Player callbacks and background completions arrive
     * in bursts (a transition fires several listeners at once);
     * scheduleRender() folds a burst into ONE rebuild on the next frame.
     * Direct user actions call render() — their feedback must be immediate.
     */
    private fun scheduleRender() {
        if (env.destroyed || renderQueued) return
        renderQueued = true
        mainHandler.post {
            renderQueued = false
            if (!env.destroyed) render()
        }
    }

    private fun render() {
        val snap = state.snapshot
        if (snap == null) {
            // Still loading: a tapped tab answers at once, its list follows.
            chrome.updateTabs(pendingWaiting = false)
            return
        }
        if (state.tab != 1 && audition.pendingId != null) {
            audition.stop()
        }
        val focusSearchNow = state.justOpenedSearch
        state.justOpenedSearch = false
        val player = playback.activePlayer()
        val playing = player?.isPlaying == true
        if (playing) state.playerTouched = true
        val resume = snap.resume
        state.resumeCardShown = state.tab == 0 && state.searchQuery.isBlank() &&
            !state.playerTouched && resume != null && resume.positionMs > 0L &&
            resume.versionId == state.currentVersionId
        val list = if (state.tab == 0) {
            shelfList.update(
                ShelfState(
                    snap = snap,
                    filter = state.filter,
                    permissionAsked = prefs().getBoolean("permissionAsked", false),
                    hasPermission = importer.hasAudioPermission(),
                    hideResumeCard = !state.resumeCardShown,
                    searchOpen = state.searchOpen,
                    searchQuery = state.searchQuery,
                    sort = state.sort,
                    playingSongId = state.currentVersionId?.takeIf { playing }
                        ?.let { snap.version(it)?.songId },
                    waves = waves,
                ),
                focusSearch = focusSearchNow,
            )
            shelfList.view
        } else {
            inboxList.update(
                InboxState(
                    snap = snap,
                    auditioningPendingId = audition.pendingId,
                    isAuditionPlaying = audition.isPlaying,
                    waves = waves,
                ),
            )
            inboxList.view
        }
        chrome.showContent(list)
        chrome.updateTabs(pendingWaiting = snap.pending.isNotEmpty())
        sheet.update(snap)
        chrome.updateMiniPlayer(snap)
    }

    override fun onPlaySong(songId: String) {
        // Play in place: the tapped song starts where the user is (shelf /
        // inbox) and the mini player appears with it; tapping the mini player
        // opens the player sheet.
        state.playerTouched = true
        playback.requestPlaySong(songId)
    }

    override fun onOpenNow() {
        sheet.open()
    }

    override fun onClosePlayerSheet() {
        sheet.close()
    }

    override fun onTogglePlayPause() = playback.togglePlayPause()

    override fun onNextTrack() = playback.nextTrack()

    override fun onPreviousTrack() = playback.previousTrack()

    override fun onToggleShuffle() = playback.toggleShuffle()

    override fun onToggleRepeat() = playback.toggleRepeat()

    override fun onSeekBy(deltaMs: Long) {
        state.playerTouched = true
        playback.seekBy(deltaMs)
    }

    override fun onSpeedTap() = playback.cycleSpeed()

    override fun onSheetTab(index: Int) = sheet.setTab(index)

    // --- queue editing ---------------------------------------------

    override fun onQueueMove(index: Int, delta: Int) = queueCtl.move(index, delta)

    override fun onQueueRemove(index: Int) = queueCtl.remove(index)

    override fun onQueueJump(index: Int) = queueCtl.jump(index)

    override fun onSongLongPress(songId: String) = actions.showSongMenu(songId)

    override fun onSelectVersion(versionId: String) = playback.selectVersion(versionId)

    override fun onToggleStar(versionId: String) = actions.toggleStar(versionId)

    override fun onSeekTo(positionMs: Long) {
        state.playerTouched = true
        playback.seekTo(positionMs)
    }

    override fun onSleepTimerTap() = actions.showSleepTimerDialog()

    override fun onPermissionAllow() = importer.onPermissionAllow()

    override fun onPermissionLater() = importer.onPermissionLater()

    override fun onPermissionSettings() = importer.onPermissionSettings()

    override fun onSheetMenu(song: Song, version: SongVersion) = actions.showSheetMenu(song, version)

    override fun onPendingMenu(item: PendingItem) = actions.showPendingMenu(item)

    override fun onPickSong(onPicked: (songId: String) -> Unit) = actions.pickSong(onPicked)

    override fun onPastePending(item: PendingItem) = actions.editPendingText(item)

    override fun onResolvePending(item: PendingItem, targetSongId: String?) =
        actions.resolvePending(item, targetSongId)

    override fun onCopyText(label: String, text: String) = actions.copyText(label, text)

    override fun onAuditionPending(item: PendingItem) = audition.toggle(item)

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

        /** Search render debounce: keystrokes inside this window coalesce into
         *  one trailing rebuild. */
        const val SEARCH_DEBOUNCE_MS = 120L

    }
}
