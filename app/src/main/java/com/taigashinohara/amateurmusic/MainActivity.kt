package com.taigashinohara.amateurmusic

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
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
import com.taigashinohara.amateurmusic.data.ArtworkCache
import com.taigashinohara.amateurmusic.data.EmbeddedArtwork
import com.taigashinohara.amateurmusic.data.Library
import com.taigashinohara.amateurmusic.data.LibraryStore
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.MediaStoreScanner
import com.taigashinohara.amateurmusic.data.PendingItem
import com.taigashinohara.amateurmusic.data.SampleData
import com.taigashinohara.amateurmusic.data.ScannedFile
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.playback.FallbackState
import com.taigashinohara.amateurmusic.playback.HandlerScheduler
import com.taigashinohara.amateurmusic.playback.Lrc
import com.taigashinohara.amateurmusic.playback.LrcLine
import com.taigashinohara.amateurmusic.playback.MediaItems
import com.taigashinohara.amateurmusic.playback.PlaybackGate
import com.taigashinohara.amateurmusic.playback.PlaybackRules
import com.taigashinohara.amateurmusic.playback.PlaybackService
import com.taigashinohara.amateurmusic.playback.QueueOps
import com.taigashinohara.amateurmusic.playback.QueueState
import com.taigashinohara.amateurmusic.playback.SleepTimer
import com.taigashinohara.amateurmusic.playback.SleepTimerController
import com.taigashinohara.amateurmusic.playback.SleepTimerExtras
import com.taigashinohara.amateurmusic.ui.HistoryEntryView
import com.taigashinohara.amateurmusic.ui.Motion
import com.taigashinohara.amateurmusic.ui.PlayPauseDrawable
import com.taigashinohara.amateurmusic.ui.QueueEntryView
import com.taigashinohara.amateurmusic.ui.ScreenCallbacks
import com.taigashinohara.amateurmusic.ui.Screens
import com.taigashinohara.amateurmusic.ui.SpringDriver
import com.taigashinohara.amateurmusic.ui.SpringValue
import com.taigashinohara.amateurmusic.ui.ShelfFilter
import com.taigashinohara.amateurmusic.ui.ShelfQuery
import com.taigashinohara.amateurmusic.ui.ShelfSort
import com.taigashinohara.amateurmusic.ui.Ui
import java.io.File
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : ComponentActivity(), ScreenCallbacks {

    private val io = Executors.newSingleThreadExecutor()

    /** OP-03: play preflight (file-existence check) runs on its OWN
     *  executor, beside the play request — never in front of it, and
     *  never queued behind a Downloads scan on [io]. */
    private val playIo = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var library: Library
    private var snapshot: LibrarySnapshot? = null

    private var tab = 0 // 0 棚 / 1 入れる (v0.8.0: the 「いま」 tab is
    // abolished — the player lives in the mini player's expanded sheet)
    private var sheetOpen = false
    private var filter = ShelfFilter.RECENT
    /** Player sheet segment: 0 歌詞 / 1 つぎ / 2 生成情報 (v0.9.0). */
    private var sheetTab = 0
    private var currentVersionId: String? = null

    /** Mirror of the sleep timer. The timer itself runs in the playback
     *  service (it must outlive this activity); these follow the session
     *  extras. In local-fallback mode [fallbackSleep] owns it instead. */
    private var sleepDeadlineMs: Long? = null
    private var sleepEndOfTrack = false
    private var lastSleepFiredAtMs = -1L
    private var fallbackSleep: SleepTimerController? = null

    // v0.9.0 (baseline check): search / sort / queue / transport state.
    private var searchOpen = false
    private var searchQuery = ""
    private var justOpenedSearch = false
    private var sort = ShelfSort.NEWEST
    private var playbackSpeed = 1.0f
    private var lastHasAudioPermission = false
    /** Lightweight preview player for 「入れる」 cards (never overlaps main player). */
    private var auditionPlayer: ExoPlayer? = null
    private var auditioningPendingId: String? = null
    /** The play queue as an explicit model (QueueState), mirrored to the
     *  player with primitive ops and persisted for restart restore. */
    private val queue = QueueState()
    /** Embedded jacket bitmaps by version id (#35), extracted on the io
     *  thread; the color tile stays until one lands. Bounded (LRU) and
     *  decoded at display size. */
    private val artworkBitmaps = ArtworkCache()
    private val artworkAttempted = mutableSetOf<String>()
    /** Last highlighted LRC line, so the polling loop updates highlight
     *  and scrolls only when the sung line actually changes (#36). */
    private var lastLrcIndex = -2
    private var cachedLrcKey: String? = null
    private var cachedLrcLines: List<LrcLine>? = null

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    // v0.6.0: every play request goes through this gate — it owns the
    // connection state, queues requests while connecting, retries once,
    // and turns a dead connection into an on-screen error instead of the
    // silent no-op that shipped in v0.5.0 (see PlaybackGate).
    private val gate = PlaybackGate()
    // v0.7.0: if the session connection fails for good, playback falls
    // back to a local ExoPlayer held here (see FallbackState). One-way
    // switch: while it is active the gate is never consulted again.
    private val fallback = FallbackState()
    private var localPlayer: ExoPlayer? = null
    /** Short human-readable summary of the most recent connection
     *  failure, shown in the error/fallback messages; the full exception
     *  goes to the log (tag AmateurPlayback). */
    private var lastConnectError: String? = null
    private var connectSeq = 0
    private var lastPlayRequestSongId: String? = null
    /** The song the player actually holds (set when a play executes and
     *  on every media-item transition). Drives the R1 rule: while the
     *  resume song is the loaded one, the shelf's resume card hides —
     *  the mini player is already showing that song on the same screen. */
    private var loadedSongId: String? = null
    private var pollingStarted = false
    private var destroyed = false

    // System-bar insets, captured by the window-insets listener and used
    // to keep every bar (tab bar / mini player / content) clear of the
    // status bar and the gesture area.
    private var topInset = 0
    private var bottomInset = 0

    private lateinit var contentFrame: FrameLayout
    private lateinit var tabBar: FrameLayout
    private lateinit var miniPlayer: LinearLayout
    /** Full-screen overlay holding the expanded player sheet. */
    private lateinit var sheetFrame: FrameLayout
    private var miniPlayView: ImageView? = null
    private var miniPlayShowingPlaying: Boolean? = null
    private var sheetPlayShowingPlaying: Boolean? = null
    private var miniVisible = false

    // --- operability v1 (v0.10.0) state --------------------------------
    /** OP-01: the sheet's slide spring (one driver for the sheet's whole
     *  life, so an interrupted close re-opens from its current position
     *  and velocity). [sheetClosing] is true while a close animation is
     *  in flight; the logical [sheetOpen] flips only when it lands. */
    private var sheetDriver: SpringDriver? = null
    private var sheetClosing = false

    /** OP-16: render coalescing — at most one queued full render per
     *  frame, however many state changes arrive together. */
    private var renderQueued = false

    /** OP-02: scroll positions survive rebuilds. [renderedTab] is the
     *  tab the current content view belongs to (the click handler has
     *  already switched [tab] when render() runs). */
    private var renderedTab = 0
    private val contentScrollY = mutableMapOf<Int, Int>()
    private var sheetScrollY = 0

    /** OP-07: the search field's cursor, captured before a rebuild so
     *  the replacement field restores it instead of forcing the end. */
    private var searchSelStart = -1

    /** OP-07: search renders are debounced (first keystroke immediate,
     *  bursts coalesce into one trailing render). */
    private var lastSearchRenderMs = 0L
    private val searchRenderRunnable = Runnable {
        lastSearchRenderMs = android.os.SystemClock.uptimeMillis()
        if (!destroyed) render()
    }

    /** OP-06: the artwork scale the sheet's artwork should animate
     *  FROM on the next sheet render (the previous resting scale), set
     *  by the play-state listener; consumed by renderSheet(). */
    private var artScaleFrom: Float? = null

    /** OP-08: the mini player's content-padding animator, so a flip
     *  mid-animation restarts from the current padding, not a jump. */
    private var contentPadAnimator: android.animation.ValueAnimator? = null
    private var contentPadBottom = -1

    /** OP-03: the version the parallel preflight found missing, so the
     *  player-error path does not stack a second toast on top of the
     *  "file not found" one. */
    private var notFoundVersionId: String? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        prefs().edit()
            .putBoolean("permissionAsked", true)
            .putBoolean("permissionSystemRequested", true)
            .apply()
        lastHasAudioPermission = granted
        if (granted) scanAndRefresh()
        refresh()
    }

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) importPickedAudioUri(uri)
    }

    /** A download or a media-scanner pass fires onChange many times in a
     *  row; each used to start a full scan. Bursts collapse into one scan
     *  that runs once the changes have settled. */
    private val scanDebounced = Runnable { if (!destroyed) scanAndRefresh() }

    private val mediaObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            mainHandler.removeCallbacks(scanDebounced)
            mainHandler.postDelayed(scanDebounced, SCAN_DEBOUNCE_MS)
        }
    }

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) exportLibraryTo(uri) }

    private val importLibraryLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) confirmImportLibrary(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.applyTheme(this)
        // Ensure status bar and nav bar icons match light/dark theme cleanly.
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !Ui.isDark()
            isAppearanceLightNavigationBars = !Ui.isDark()
        }
        lastHasAudioPermission = hasAudioPermission()
        // The process-wide store: the playback service writes to the very
        // same instance (resume, history), so there is one in-memory copy.
        library = Library(LibraryStore.shared(this))
        // Rotation recreates the activity; the selected tab / sheet survive
        // through the saved state. The sleep timer does not need it: it
        // lives in the service and is re-read from the session extras when
        // the controller reconnects.
        if (savedInstanceState != null) {
            tab = savedInstanceState.getInt("tab", 0).coerceIn(0, 1)
            sheetOpen = savedInstanceState.getBoolean("sheetOpen", false)
            sheetTab = savedInstanceState.getInt("sheetTab", 0).coerceIn(0, 2)
        }

        // Persisted view/transport preferences (v0.9.0).
        sort = ShelfSort.fromName(prefs().getString("shelfSort", null))
        playbackSpeed = prefs().getFloat("speed", 1.0f)

        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        contentFrame = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        root.addView(contentFrame)
        miniPlayer = buildMiniPlayer()
        root.addView(miniPlayer)
        tabBar = buildTabBar()
        root.addView(tabBar)
        // The expanded player sheet is the topmost layer: it covers the
        // tabs and the mini player while open (Apple Music style) and
        // supports smooth vertical drag-to-dismiss.
        sheetFrame = SheetFrameLayout(this).apply {
            setBackgroundColor(Ui.BG)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
            tag = "sheetframe"
            visibility = View.GONE
        }
        root.addView(sheetFrame)
        setContentView(root)
        // OP-15: until the first snapshot lands, the content area shows
        // a quiet loading state instead of a blank background — the
        // first impression must not read as "frozen". render() replaces
        // it the moment data arrives (it clears the frame first).
        val loading = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        loading.addView(android.widget.ProgressBar(this).apply {
            isIndeterminate = true
        })
        loading.addView(Ui.text(this, "読み込み中", Ui.TYPE_CAPTION, Ui.MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(this@MainActivity, 10), 0, 0)
        })
        contentFrame.addView(loading)
        // Back closes the sheet before it leaves the app.
        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (sheetOpen) {
                        closeSheet()
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            },
        )
        // Edge-to-edge: keep content clear of the status bar, and the bars
        // clear of the gesture area. In the v0.5.0 field screenshot the tab
        // labels sat inside the gesture inset and were clipped by the home
        // indicator — the tab bar now grows by the bottom inset and lifts
        // its labels, the mini player floats above that, and the content
        // area ends above both (see applyContentPadding).
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            topInset = bars.top
            bottomInset = bars.bottom
            tabBar.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, TAB_BAR_DP) + bottomInset,
            ).apply { gravity = Gravity.BOTTOM }
            (tabBar.getChildAt(1) as? View)?.setPadding(0, 0, 0, bottomInset)
            (miniPlayer.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.bottomMargin = Ui.dp(this, TAB_BAR_DP + MINI_GAP_DP) + bottomInset
                miniPlayer.layoutParams = lp
            }
            // The sheet is full-screen: its own content keeps clear of
            // the status bar and the gesture area instead.
            sheetFrame.setPadding(0, bars.top, 0, bars.bottom)
            applyContentPadding()
            insets
        }

        io.execute {
            SampleData.seedIfEmpty(this, library)
            mainHandler.post { refresh() }
        }
        applyGateActions(gate.ensureConnected())
        try {
            contentResolver.registerContentObserver(MediaStoreScanner.audioCollection, true, mediaObserver)
        } catch (_: Exception) {
            // Observer is a nicety; the on-start scan still runs.
        }
        scanAndRefresh()
    }

    override fun onResume() {
        super.onResume()
        val nowGranted = hasAudioPermission()
        if (nowGranted && !lastHasAudioPermission) {
            lastHasAudioPermission = true
            scanAndRefresh()
        } else {
            lastHasAudioPermission = nowGranted
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
        outState.putBoolean("sheetOpen", sheetOpen)
        outState.putInt("sheetTab", sheetTab)
    }

    override fun onDestroy() {
        saveFallbackResume()
        fallbackSleep?.release()
        // Stop the position polling loop and any pending sleep-timer callback
        // with this instance: before this fix, every rotation left another
        // loop running forever against a detached view hierarchy.
        destroyed = true
        sheetDriver?.cancel()
        contentPadAnimator?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        try {
            contentResolver.unregisterContentObserver(mediaObserver)
        } catch (_: Exception) {
        }
        controllerFuture?.let { MediaController.releaseFuture(it) }
        // The fallback player is owned by this activity: closing the
        // screen ends its playback (the session player is unaffected).
        localPlayer?.release()
        localPlayer = null
        auditionPlayer?.release()
        auditionPlayer = null
        io.shutdown()
        playIo.shutdown()
        super.onDestroy()
    }

    private fun prefs() = getSharedPreferences("amateur", Context.MODE_PRIVATE)

    /**
     * The content area always ends above the tab bar — and above the mini
     * player while it is shown — so no screen's content can ever slide
     * underneath a bar (the v0.5.0 field screenshot had the Now screen's
     * edit button and unbundle link disappearing behind the tab bar).
     * Per-screen bottom padding is now just breathing room.
     */
    /** The content's resting bottom padding for the current bar state. */
    private fun contentBottomTarget(): Int =
        Ui.dp(this, TAB_BAR_DP) + bottomInset +
            if (miniVisible) Ui.dp(this, MINI_HEIGHT_DP + MINI_GAP_DP) else 0

    private fun applyContentPadding() {
        // An instant change (insets arriving, reduced motion) cancels
        // any padding animation in flight and lands on the target.
        contentPadAnimator?.cancel()
        contentPadAnimator = null
        contentPadBottom = contentBottomTarget()
        contentFrame.setPadding(0, topInset, 0, contentPadBottom)
    }

    /**
     * OP-08: the mini player's arrival used to resize the content area
     * in one instant step — the shelf jumped at the exact moment of the
     * app's happiest event (a song starting). The padding now travels
     * with the bar over BASE_MS, and a flip mid-animation restarts from
     * the padding as it currently stands.
     */
    private fun animateContentPadding() {
        if (!Motion.animationsEnabled(this)) {
            applyContentPadding()
            return
        }
        val from = if (contentPadBottom >= 0) contentPadBottom else contentBottomTarget()
        val to = contentBottomTarget()
        contentPadAnimator?.cancel()
        if (from == to) {
            applyContentPadding()
            return
        }
        contentPadAnimator = android.animation.ValueAnimator.ofInt(from, to).apply {
            duration = Motion.BASE_MS
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { anim ->
                contentPadBottom = anim.animatedValue as Int
                contentFrame.setPadding(0, topInset, 0, contentPadBottom)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    contentPadAnimator = null
                }
            })
            start()
        }
    }

    /** Dialog buttons in the app palette: red confirm, gray cancel/neutral.
     *  DR-02: the confirm label uses the deeper text-red for contrast. */
    private fun android.app.AlertDialog.styleDialogButtons() {
        getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.apply {
            setTextColor(Ui.ACCENT_TEXT)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(Ui.MUTED)
        getButton(android.app.AlertDialog.BUTTON_NEUTRAL)?.setTextColor(Ui.ACCENT_TEXT)
    }

    // ---------- rendering ----------

    /** Apple Music–style tab bar: translucent surface, hairline on top, red selection. */
    private fun buildTabBar(): FrameLayout {
        val container = FrameLayout(this).apply {
            setBackgroundColor(Ui.TAB_BAR_BG)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, TAB_BAR_DP),
            ).apply { gravity = Gravity.BOTTOM }
        }
        val hairline = View(this).apply {
            setBackgroundColor(Ui.HAIRLINE)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, 1),
            ).apply { gravity = Gravity.TOP }
        }
        container.addView(hairline)
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        listOf("棚", "入れる").forEachIndexed { i, label ->
            val tv = Ui.text(this, label, Ui.TYPE_MICRO, Ui.MUTED, bold = false).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener { tab = i; render() }
            }
            Motion.pressable(tv, 0)
            tv.tag = "tab-$i"
            bar.addView(tv)
        }
        container.addView(bar)
        return container
    }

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
        if (destroyed) return
        snapshot = snap
        purgeStaleQueueItems(snap)
        val current = currentVersionId
        if (current == null) {
            currentVersionId = snap.resume?.versionId
        } else if (!snap.hasVersion(current)) {
            currentVersionId = activePlayer()?.currentMediaItem?.mediaId
                ?.takeIf { snap.hasVersion(it) }
            if (currentVersionId == null) {
                loadedSongId = null
                sheetOpen = false
            }
        }
        scheduleRender()
    }

    /**
     * Removes from the player exactly the queue entries whose version no
     * longer exists. The song that is playing keeps playing unless it is
     * itself gone, in which case the player moves on to the next entry; an
     * emptied queue stops playback.
     */
    private fun purgeStaleQueueItems(snap: LibrarySnapshot) {
        val p = activePlayer() ?: return
        val count = p.mediaItemCount
        if (count == 0) return
        val ids = (0 until count).map { p.getMediaItemAt(it).mediaId }
        val stale = QueueOps.staleIndices(ids) { snap.hasVersion(it) }
        if (stale.isEmpty()) return
        for (index in stale) { // highest first: earlier indices stay valid
            queue.removeAt(index)
            p.removeMediaItem(index)
        }
        if (p.mediaItemCount == 0) {
            p.stop()
            p.clearMediaItems()
            queue.clear()
            currentVersionId = null
            loadedSongId = null
            sheetOpen = false
        } else {
            currentVersionId = p.currentMediaItem?.mediaId
            currentVersionId?.let { id -> snap.version(id)?.let { loadedSongId = it.songId } }
        }
        persistQueue()
    }

    /**
     * OP-16: coalesced render. Player callbacks and background
     * completions often arrive in bursts (a transition fires three
     * listeners at once); each used to trigger its own full rebuild.
     * scheduleRender() folds a burst into ONE rebuild on the next
     * frame. Direct user actions keep calling render() — their feedback
     * must be immediate (principle 3), never queued.
     */
    private fun scheduleRender() {
        if (destroyed || renderQueued) return
        renderQueued = true
        mainHandler.post {
            renderQueued = false
            if (!destroyed) render()
        }
    }

    /**
     * Mini player (v0.4.0): the Apple Music signature bar floating just
     * above the tab bar — small artwork, title, play/pause; tap opens the
     * expanded player sheet (v0.8.0; the 「いま」 tab it used to open is
     * abolished). Shown whenever something is loaded, except while the
     * sheet itself is open.
     * No real background blur is available to plain Views, so the surface is
     * a near-opaque tint with a hairline edge (same approach as the tab bar).
     */
    private fun buildMiniPlayer(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Ui.dp(this@MainActivity, Ui.RADIUS_TILE).toFloat()
                setColor(Ui.MINI_BG)
                setStroke(1, Ui.HAIRLINE)
            }
            elevation = Ui.dp(this@MainActivity, 8).toFloat()
            setPadding(
                Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 8),
                Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 8),
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, MINI_HEIGHT_DP),
            ).apply {
                gravity = Gravity.BOTTOM
                leftMargin = Ui.dp(this@MainActivity, 10)
                rightMargin = Ui.dp(this@MainActivity, 10)
                // Tab bar + gap (+ the gesture inset, added by the
                // window-insets listener when it arrives).
                bottomMargin = Ui.dp(this@MainActivity, TAB_BAR_DP + MINI_GAP_DP)
            }
            tag = "miniplayer"
            visibility = View.GONE
            setOnClickListener { openSheet() }
        }
        // OP-04: the bar itself answers the press (it is the sheet's
        // door — the press feedback is the start of that continuity).
        Motion.pressable(bar, Ui.RADIUS_TILE)
        return bar
    }

    private fun updateMiniPlayer(snap: LibrarySnapshot) {
        val version = currentVersionId?.let { snap.version(it) }
        val song = version?.let { snap.song(it.songId) }?.song
        val shouldShow = !sheetOpen && song != null
        // OP-08: visibility flips are animated (the bar slides up from
        // below the tab bar while the content padding travels with it);
        // a flip back mid-animation reverses from the current position.
        if (shouldShow != miniVisible) {
            miniVisible = shouldShow
            val travel = Ui.dp(this, MINI_HEIGHT_DP + MINI_GAP_DP).toFloat()
            if (Motion.animationsEnabled(this)) {
                if (shouldShow) {
                    miniPlayer.visibility = View.VISIBLE
                    if (miniPlayer.translationY == 0f) {
                        miniPlayer.translationY = travel
                        miniPlayer.alpha = 0f
                    }
                    miniPlayer.animate().translationY(0f).alpha(1f)
                        .setDuration(Motion.BASE_MS)
                        .setInterpolator(android.view.animation.DecelerateInterpolator())
                        .start()
                } else {
                    miniPlayer.animate().translationY(travel).alpha(0f)
                        .setDuration(Motion.BASE_MS)
                        .setInterpolator(android.view.animation.DecelerateInterpolator())
                        .withEndAction {
                            if (!miniVisible) miniPlayer.visibility = View.GONE
                        }
                        .start()
                }
                animateContentPadding()
            } else {
                miniPlayer.animate().cancel()
                miniPlayer.translationY = 0f
                miniPlayer.alpha = 1f
                miniPlayer.visibility = if (shouldShow) View.VISIBLE else View.GONE
                applyContentPadding()
            }
        }
        miniPlayView = null
        if (song == null) return
        miniPlayer.removeAllViews()
        // #35: the embedded jacket replaces the color tile here too,
        // once extraction has landed it in the cache.
        val miniBitmap = version?.let { artworkBitmaps.get(it.id) }
        if (miniBitmap != null) {
            miniPlayer.addView(android.widget.ImageView(this).apply {
                setImageBitmap(miniBitmap)
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: android.graphics.Outline) {
                        outline.setRoundRect(
                            0, 0, view.width, view.height,
                            Ui.dp(this@MainActivity, Ui.RADIUS_TILE).toFloat(),
                        )
                    }
                }
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@MainActivity, 42), Ui.dp(this@MainActivity, 42),
                )
            })
        } else {
            miniPlayer.addView(Ui.artwork(this, song.id, 42, Ui.RADIUS_TILE).apply {
                layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 42), Ui.dp(this@MainActivity, 42))
            })
        }
        val texts = Ui.column(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(Ui.dp(this@MainActivity, 10), 0, Ui.dp(this@MainActivity, 6), 0)
        }
        texts.addView(Ui.text(this, song.title, 15f, Ui.TEXT, bold = true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val sub = listOf(song.service, Ui.formatDate(song.createdAtMs))
            .filter { it.isNotEmpty() }.joinToString(" ・ ")
        texts.addView(Ui.text(this, sub, 12f, Ui.MUTED).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        miniPlayer.addView(texts)
        val playing = activePlayer()?.isPlaying == true
        val play = ImageView(this).apply {
            setImageDrawable(PlayPauseDrawable(Ui.TEXT, playing))
            contentDescription = if (playing) "一時停止" else "再生"
            tag = "miniplaybtn"
            layoutParams = LinearLayout.LayoutParams(
                Ui.dp(this@MainActivity, 52), ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setPadding(
                Ui.dp(this@MainActivity, 14), Ui.dp(this@MainActivity, 10),
                Ui.dp(this@MainActivity, 14), Ui.dp(this@MainActivity, 10),
            )
            setOnClickListener { onTogglePlayPause() }
        }
        Motion.pressable(play, -1)
        miniPlayView = play
        miniPlayShowingPlaying = playing
        miniPlayer.addView(play)
    }

    private fun render() {
        val snap = snapshot ?: return
        // While the user is typing in the search field, the rebuild must
        // hand focus back to its replacement (see Screens.shelf).
        val focusedField = contentFrame.findFocus() as? EditText
        val searchHadFocus = searchOpen && focusedField?.tag == "searchfield"
        // OP-07: the cursor goes back where the user's finger left it,
        // not to the end of the text.
        searchSelStart = if (searchHadFocus) focusedField.selectionStart else -1
        // OP-02: remember where each tab's list was scrolled to BEFORE
        // the rebuild throws the old ScrollView away; the new one is
        // restored below. (Saved under renderedTab — the tab field has
        // already been switched by the click that caused this render.)
        (contentFrame.getChildAt(0) as? ScrollView)?.let {
            contentScrollY[renderedTab] = it.scrollY
        }
        contentFrame.removeAllViews()
        if (tab != 1 && auditioningPendingId != null) {
            stopAudition()
        }
        val focusSearchNow = searchHadFocus || justOpenedSearch
        justOpenedSearch = false
        val currentSongId = currentVersionId?.let { snap.version(it)?.songId }
        val view = when (tab) {
            0 -> Screens.shelf(
                this, snap, filter,
                permissionAsked = prefs().getBoolean("permissionAsked", false),
                hasPermission = hasAudioPermission(),
                // Hide the 「続きから」 card while searching, while the mini
                // player is already showing the same song, or on fresh launch
                // before any playback has occurred.
                hideResumeCard = searchQuery.isNotBlank() ||
                    (snap.resume != null && (
                        snap.resume.songId == loadedSongId ||
                            snap.resume.songId == currentSongId ||
                            snap.resume.positionMs <= 0L
                        )),
                searchOpen = searchOpen,
                searchQuery = searchQuery,
                searchFocus = focusSearchNow,
                searchSelection = searchSelStart,
                sort = sort,
                onSearchToggle = {
                    searchOpen = !searchOpen
                    if (searchOpen) {
                        justOpenedSearch = true
                    } else {
                        searchQuery = ""
                    }
                    render()
                },
                onSearchQuery = { q ->
                    // OP-07: the first keystroke renders at once;
                    // a burst of typing coalesces into one trailing
                    // render instead of a full rebuild per character.
                    if (q != searchQuery) {
                        searchQuery = q
                        // Capture the cursor NOW, at the keystroke —
                        // by the time a debounced render runs, this is
                        // the position the replacement field must
                        // restore (render() re-reads it if the field is
                        // still focused then, which agrees).
                        (contentFrame.findFocus() as? EditText)?.let { f ->
                            if (f.tag == "searchfield") searchSelStart = f.selectionStart
                        }
                        val now = android.os.SystemClock.uptimeMillis()
                        mainHandler.removeCallbacks(searchRenderRunnable)
                        if (now - lastSearchRenderMs >= SEARCH_DEBOUNCE_MS) {
                            lastSearchRenderMs = now
                            render()
                        } else {
                            mainHandler.postDelayed(searchRenderRunnable, SEARCH_DEBOUNCE_MS)
                        }
                    }
                },
                onSortTap = { showSortDialog() },
                onFilter = { filter = it; render() },
                cb = this,
            )
            else -> Screens.inbox(
                this, snap, this,
                auditioningPendingId = auditioningPendingId,
                isAuditionPlaying = auditionPlayer?.isPlaying == true,
            )
        }
        contentFrame.addView(view)
        renderedTab = tab
        // OP-02: restore this tab's scroll position into the new list.
        // Twice on purpose: immediately (right when the previous view
        // was already laid out) and posted (covers the first layout of
        // a fresh view, which clamps an early scrollTo to 0).
        val restoreY = contentScrollY[tab] ?: 0
        if (restoreY > 0) {
            (view as? ScrollView)?.let { sv ->
                sv.scrollTo(0, restoreY)
                sv.post { sv.scrollTo(0, restoreY) }
            }
        }
        // Two tabs since v0.8.0. The old 「いま」 tab also carried a ▶
        // glyph that read as a play button (minimal audit O17, blocking
        // noise) — it is gone with the tab.
        val glyphs = listOf("♫", "⬇")
        for (i in 0..1) {
            val tv = tabBar.findViewWithTag<TextView>("tab-$i") ?: continue
            val active = i == tab
            val dot = if (i == 1 && snap.pending.isNotEmpty()) " ●" else ""
            // Icon larger than its label, Apple Music tab proportions.
            val label = glyphs[i] + "\n" + listOf("棚", "入れる")[i] + dot
            val span = android.text.SpannableString(label)
            span.setSpan(
                android.text.style.RelativeSizeSpan(1.7f), 0, glyphs[i].length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            tv.text = span
            tv.setTextColor(if (active) Ui.ACCENT else Ui.MUTED)
            tv.setTypeface(tv.typeface, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        sheetFrame.visibility = if (sheetOpen) View.VISIBLE else View.GONE
        // When closed, drop the sheet's views too — a GONE frame still
        // holding the last song's sheet would be stale weight (and made
        // the closed state unverifiable in JVM tests).
        if (sheetOpen) renderSheet(snap) else sheetFrame.removeAllViews()
        updateMiniPlayer(snap)
    }

    /** Builds the expanded player sheet's content for the loaded song. */
    private fun renderSheet(snap: LibrarySnapshot) {
        // OP-02: the sheet's own scroll position (lyrics reading, the
        // queue list) survives rebuilds too — a play/pause change must
        // not throw the reader back to the top.
        (sheetFrame.getChildAt(0) as? ScrollView)?.let { sheetScrollY = it.scrollY }
        sheetFrame.removeAllViews()
        val player = activePlayer()
        val positionMs = player?.currentPosition
            ?: (snap.resume?.takeIf { it.versionId == currentVersionId }?.positionMs ?: 0L)
        val current = currentVersionId?.let { snap.version(it) }
        val song = current?.let { snap.song(it.songId) }?.song
        // Queue rows (#13): the model order, with the player's current
        // index marked. The sub line is the version label + duration —
        // enough to tell versions of different songs apart at a glance.
        val currentIndex = player?.currentMediaItemIndex ?: -1
        // With shuffle on, the player does not walk the list top to
        // bottom. 「つぎ」 shows the order the tracks will really play in
        // (the timeline's shuffle order); every row still carries its REAL
        // queue index, so jump / remove act on the right entry.
        val shuffleOn = player?.shuffleModeEnabled == true
        val playOrder: List<Int> =
            if (shuffleOn && player != null && queue.ids.size == player.mediaItemCount) {
                val timeline = player.currentTimeline
                QueueOps.playOrder(
                    queue.ids.size, timeline.getFirstWindowIndex(true),
                ) { timeline.getNextWindowIndex(it, Player.REPEAT_MODE_OFF, true) }
            } else {
                queue.ids.indices.toList()
            }
        val queueEntries = playOrder.map { i ->
            val versionId = queue.ids[i]
            val v = snap.version(versionId)
            val owner = v?.let { snap.song(it.songId) }?.song
            QueueEntryView(
                versionId = versionId,
                title = owner?.title ?: v?.fileName ?: versionId,
                sub = listOf(v?.label ?: "", v?.let { Ui.formatDuration(it.durationMs) } ?: "")
                    .filter { it.isNotEmpty() }.joinToString(" ・ "),
                isCurrent = i == currentIndex,
                queueIndex = i,
            )
        }
        val historyEntries = snap.history.take(HISTORY_ROWS).mapNotNull { h ->
            val owner = snap.song(h.songId)?.song ?: return@mapNotNull null
            HistoryEntryView(
                songId = h.songId,
                title = owner.title,
                dateLabel = Ui.formatDate(h.playedAtMs),
            )
        }
        // Timed lyrics (#36): parsed per render from the song's lyrics;
        // the current line follows the player's position.
        val lrcLines = song?.let { cachedLrcFor(it) }
        val lrcIndex = lrcLines?.let { Lrc.lineIndexAt(it, positionMs) } ?: -1
        val lrcIndexChanged = lrcIndex != lastLrcIndex
        lastLrcIndex = lrcIndex
        val isPlayingNow = player?.isPlaying == true
        sheetPlayShowingPlaying = isPlayingNow
        val audioManager = getSystemService(android.media.AudioManager::class.java)
        sheetFrame.addView(
            Screens.playerSheet(
                this, snap,
                currentVersionId = currentVersionId,
                isPlaying = isPlayingNow,
                // v0.6.0: the resume position is only shown when it belongs
                // to the version on screen. Before, any song's player
                // inherited the resume song's position (the field screenshot
                // showed the sample song's 0:05 against a 3:53 song), which
                // made a never-started player look "loaded at 0:05".
                positionMs = positionMs,
                sheetTab = sheetTab,
                sleepLabel = SleepTimer.activeLabel(
                    System.currentTimeMillis(), sleepDeadlineMs, sleepEndOfTrack,
                ),
                queueEntries = queueEntries,
                historyEntries = historyEntries,
                shuffleOn = shuffleOn,
                // Manual reordering is a list-order operation; while the
                // player plays in shuffled order it would be misleading.
                reorderEnabled = !shuffleOn,
                repeatMode = player?.repeatMode ?: Player.REPEAT_MODE_OFF,
                speed = playbackSpeed,
                volumeMax = audioManager?.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC) ?: 0,
                volumeLevel = audioManager?.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) ?: 0,
                crossfadeOn = prefs().getBoolean("crossfade", false),
                artworkBitmap = currentVersionId?.let { artworkBitmaps.get(it) },
                lrcLines = lrcLines,
                lrcIndex = lrcIndex,
                cb = this,
            )
        )
        // Restore the sheet's scroll position (posted after the LRC
        // follow below is decided: when the sung line changed, ITS
        // scroll is posted later and wins — following the song is the
        // newer intent).
        val sheetScroll = sheetFrame.getChildAt(0) as? ScrollView
        if (sheetScroll != null && sheetScrollY > 0) {
            val y = sheetScrollY
            sheetScroll.scrollTo(0, y)
            sheetScroll.post { sheetScroll.scrollTo(0, y) }
        }
        // OP-06: the artwork "breathes" with playback — but as a real
        // transition. The rebuilt artwork is created at its resting
        // scale by Screens; when the play state just flipped, start it
        // at the PREVIOUS resting scale in this same frame (before any
        // draw) and animate it home, so the change is seen as motion,
        // not as another teleport. 300ms with a small overshoot — the
        // old 450ms exceeded the 400ms gate.
        val fromScale = artScaleFrom
        artScaleFrom = null
        if (fromScale != null && Motion.animationsEnabled(this)) {
            val art = sheetFrame.findViewWithTag<View>("artwork")
            val targetScale = if (player?.isPlaying == true) 1f else 0.86f
            if (art != null && fromScale != targetScale) {
                art.scaleX = fromScale
                art.scaleY = fromScale
                art.animate().scaleX(targetScale).scaleY(targetScale)
                    .setDuration(300)
                    .setInterpolator(android.view.animation.OvershootInterpolator(0.7f))
                    .start()
            }
        }
        // Keep the sung LRC line in view — but only when the line
        // actually changed, so the sheet's periodic refresh never fights
        // the user's own scrolling through the lyrics.
        if (sheetTab == 0 && lrcLines != null && lrcIndex >= 0 && lrcIndexChanged) {
            scrollLyricsToLine(lrcIndex)
        }
    }

    private fun cachedLrcFor(song: Song): List<LrcLine>? {
        val key = "${song.id}:${song.lyrics.hashCode()}"
        if (cachedLrcKey != key) {
            cachedLrcKey = key
            cachedLrcLines = Lrc.parse(song.lyrics)
        }
        return cachedLrcLines
    }

    /** Scrolls the sheet so LRC line [index] is visible (#36). The sheet
     *  is a ScrollView whose single child is the content column; the
     *  lyrics box is found by tag and the target is the line's top. */
    private fun scrollLyricsToLine(index: Int) {
        val box = sheetFrame.findViewWithTag<ViewGroup>("lyricsbox") ?: return
        val line = box.getChildAt(index) ?: return
        val scroll = sheetFrame.getChildAt(0) as? ScrollView ?: return
        // The line's Y inside the scrolled content: walk up the parents.
        var y = 0
        var v: View? = line
        while (v != null && v !== scroll.getChildAt(0)) {
            y += v.top
            v = v.parent as? View
        }
        scroll.post { scroll.smoothScrollTo(0, (y - Ui.dp(this, 120)).coerceAtLeast(0)) }
    }

    /** The sheet's slide driver: one spring for the sheet's whole
     *  life, so opening, closing and interrupting either are the same
     *  motion retargeted — never a restart (principle 5). */
    private fun sheetSpringDriver(): SpringDriver {
        sheetDriver?.let { return it }
        val driver = SpringDriver(
            SpringValue(sheetFrame.translationY),
            Motion.SPRING_SHEET_W, Motion.SPRING_SHEET_Z,
            apply = { sheetFrame.translationY = it },
            onSettled = {
                if (sheetClosing) {
                    // The close landed: only NOW does the logical state
                    // flip and the frame clear (render()).
                    sheetClosing = false
                    sheetOpen = false
                    sheetFrame.translationY = 0f
                    if (!destroyed) render()
                }
            },
        )
        sheetDriver = driver
        return driver
    }

    private fun sheetHeightPx(): Float =
        if (sheetFrame.height > 0) sheetFrame.height.toFloat()
        else resources.displayMetrics.heightPixels.toFloat()

    /** Opens the player sheet (mini player tap). Only meaningful while a
     *  song is loaded — the sheet has no empty state (audit I21). */
    private fun openSheet() {
        val snap = snapshot ?: return
        val hasSong = currentVersionId?.let { snap.version(it) } != null ||
            snap.resume != null
        if (!hasSong) return
        // OP-01: the sheet grows out of the mini player at the bottom
        // of the screen — a slide on an analytic spring, interruptible
        // at any point. Through v0.9.0 this was an instant visibility
        // flip, chosen for JVM-test determinism; that concern is now
        // answered on the test side (animations disabled there, which
        // is the same instant path reduced-motion takes — OP-14).
        val wasClosing = sheetClosing
        sheetClosing = false
        sheetOpen = true
        render()
        Motion.haptic(sheetFrame, Motion.Haptic.TICK)
        if (!Motion.animationsEnabled(this)) {
            sheetDriver?.cancel()
            sheetFrame.translationY = 0f
            return
        }
        val driver = sheetSpringDriver()
        if (!wasClosing && !driver.isRunning) {
            // Fresh open: start below the screen and spring home. The
            // value is set before the first draw of the visible frame,
            // so the sheet is never seen at its resting place first.
            driver.spring.value = sheetHeightPx()
            driver.spring.velocity = 0f
            sheetFrame.translationY = driver.spring.value
        }
        driver.retarget(0f)
    }

    private fun closeSheet(initialVelocity: Float = 0f) {
        if (!sheetOpen || sheetClosing) return
        Motion.haptic(sheetFrame, Motion.Haptic.TICK)
        if (!Motion.animationsEnabled(this)) {
            sheetOpen = false
            sheetFrame.translationY = 0f
            render()
            return
        }
        sheetClosing = true
        val driver = sheetSpringDriver()
        driver.spring.value = sheetFrame.translationY
        driver.spring.velocity = initialVelocity
        driver.retarget(sheetHeightPx())
    }

    /**
     * Expanded player sheet container with smooth vertical drag-to-dismiss:
     * intercepts downward drags when the inner ScrollView is at scrollY == 0
     * or when starting from the top grabber/header area. Sheet follows the
     * finger via translationY, dismisses past threshold or downward fling,
     * otherwise springs back cleanly.
     */
    private inner class SheetFrameLayout(context: Context) : FrameLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var startX = 0f
        private var startY = 0f
        private var startRawY = 0f
        private var startTranslationY = 0f
        private var canDrag = false
        private var dragging = false
        private var velocityTracker: VelocityTracker? = null

        private fun innerScrollY(): Int = (getChildAt(0) as? ScrollView)?.scrollY ?: 0

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (!sheetOpen) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = ev.x
                    startY = ev.y
                    startRawY = ev.rawY
                    startTranslationY = translationY
                    val inTopHeader = ev.y <= paddingTop + Ui.dp(context, 72)
                    canDrag = inTopHeader || innerScrollY() == 0
                    dragging = false
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(ev)
                    val dx = ev.x - startX
                    val dy = ev.y - startY
                    if (!dragging && canDrag && dy > touchSlop && abs(dy) > abs(dx) &&
                        (startY <= paddingTop + Ui.dp(context, 72) || innerScrollY() == 0)
                    ) {
                        dragging = true
                        sheetClosing = false
                        sheetDriver?.cancel()
                        startRawY = ev.rawY
                        startTranslationY = translationY
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                    return false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocityTracker?.recycle()
                    velocityTracker = null
                    dragging = false
                    canDrag = false
                    return false
                }
            }
            return false
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (!sheetOpen) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(ev)
                    val dy = ev.rawY - startRawY
                    if (!dragging && canDrag && dy > touchSlop) {
                        dragging = true
                        sheetClosing = false
                        sheetDriver?.cancel()
                        startRawY = ev.rawY
                        startTranslationY = translationY
                    }
                    if (dragging) {
                        translationY = (startTranslationY + (ev.rawY - startRawY)).coerceAtLeast(0f)
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        velocityTracker?.addMovement(ev)
                        velocityTracker?.computeCurrentVelocity(1000)
                        val vy = velocityTracker?.yVelocity ?: 0f
                        velocityTracker?.recycle()
                        velocityTracker = null
                        dragging = false
                        canDrag = false
                        val dismissThreshold = sheetHeightPx() * 0.22f
                        val flingThreshold = Ui.dp(context, 350).toFloat()
                        if (ev.actionMasked == MotionEvent.ACTION_UP &&
                            (translationY > dismissThreshold || vy > flingThreshold)
                        ) {
                            closeSheet(vy.coerceAtLeast(0f))
                        } else if (!Motion.animationsEnabled(context)) {
                            translationY = 0f
                        } else {
                            val driver = sheetSpringDriver()
                            driver.spring.value = translationY
                            driver.spring.velocity = vy
                            driver.retarget(0f)
                        }
                        return true
                    }
                    velocityTracker?.recycle()
                    velocityTracker = null
                }
            }
            return super.onTouchEvent(ev)
        }
    }

    // ---------- import ----------

    private fun scanAndRefresh() {
        if (!hasAudioPermission()) {
            refresh()
            return
        }
        io.execute {
            val scan = MediaStoreScanner.scan(this)
            // Housekeeping only after a scan that actually succeeded: an
            // empty list from a failed query must never read as "all the
            // files are gone". Vanished files are dropped (or re-pointed
            // at a same-named scanned file) BEFORE importing, so a restore
            // onto a new device keeps lyrics/stars instead of duplicating.
            if (scan.complete) {
                val plan = library.planScanCleanup(scan.files) { uri ->
                    MediaStoreScanner.probe(this, uri)
                }
                library.applyScanCleanup(plan)
            }
            if (scan.files.isNotEmpty()) library.importScanned(scan.files)
            // F16: once real songs exist, the first-run samples retire.
            library.retireSamplesIfRealSongsExist()
            val snap = library.snapshot()
            mainHandler.post { adoptSnapshot(snap) }
        }
    }

    private fun audioPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, audioPermission()) == PackageManager.PERMISSION_GRANTED

    // ---------- playback ----------

    /**
     * Interprets the gate's decisions. This is the ONLY place connections
     * are started, plays are executed, and connection errors are shown —
     * one path, so a request cannot fall between two half-paths again.
     */
    private fun applyGateActions(actions: List<PlaybackGate.Action>) {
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
        if (!destroyed) applyGateActions(gate.onConnectTimeout())
    }

    private fun startConnectAttempt() {
        val attempt = ++connectSeq
        try {
            val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
            val future = MediaController.Builder(this, token)
                .setListener(controllerListener)
                .buildAsync()
            controllerFuture = future
            future.addListener({
                if (attempt != connectSeq || destroyed) return@addListener
                mainHandler.removeCallbacks(connectTimeoutRunnable)
                controller = try {
                    future.get()
                } catch (e: Exception) {
                    // v0.7.0 diagnostics: never swallow a connection
                    // failure silently again (v0.6.0 caught the manifest
                    // IllegalArgumentException and dropped it, which is
                    // why the field failure could not be identified from
                    // the device). Full exception to the log, short reason
                    // kept for the on-screen message.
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
                // A play request queued while connecting runs NOW — this
                // is the step whose absence made taps evaporate in v0.5.0.
                applyGateActions(gate.onConnected())
                // The service restores the saved queue and keeps the sleep
                // timer: pick both up from what the session already holds.
                adoptPlayerState(c)
                readSleepExtras(c.sessionExtras)
                render()
            }, MoreExecutors.directExecutor())
            mainHandler.postDelayed(connectTimeoutRunnable, CONNECT_TIMEOUT_MS)
        } catch (e: Exception) {
            // Token construction itself can throw (through v0.6.0 the
            // manifest's wrong service action made SessionToken throw
            // IllegalArgumentException here, on every attempt). Log it and
            // keep the reason — the gate turns it into a retry, then the
            // fallback / visible error.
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
        sleepDeadlineMs = deadline.takeIf { it > System.currentTimeMillis() }
        sleepEndOfTrack = extras.getBoolean(SleepTimerExtras.KEY_END_OF_TRACK, false)
        val firedAt = extras.getLong(SleepTimerExtras.KEY_FIRED_AT_MS, 0L)
        if (lastSleepFiredAtMs >= 0L && firedAt > lastSleepFiredAtMs && firedAt > 0L) {
            Toast.makeText(this, "スリープタイマーで停止しました", Toast.LENGTH_SHORT).show()
        }
        lastSleepFiredAtMs = firedAt
        if (!destroyed) scheduleRender()
    }

    /** Takes over whatever the session already holds (a queue the service
     *  restored after a restart, or one this activity did not start). */
    private fun adoptPlayerState(c: Player) {
        if (c.mediaItemCount == 0) return
        val ids = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }
        queue.setAll(ids)
        c.currentMediaItem?.mediaId?.let { id ->
            currentVersionId = id
            snapshot?.version(id)?.let { loadedSongId = it.songId }
        }
        c.setPlaybackSpeed(playbackSpeed)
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
            this,
            "再生の準備ができませんでした$reason",
            Toast.LENGTH_LONG,
        ).show()
    }

    // ---------- local fallback player (v0.7.0) ----------

    /** The player every screen reads and controls: the session controller
     *  normally, the local fallback player once it has taken over. Both
     *  are Media3 [Player]s, so all transport code is shared. */
    private fun activePlayer(): Player? =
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
     * screen controls, and playback ends when this screen is closed,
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
            // Minimal audit W3/R13: the full explanation (with the reason)
            // is needed the first time the fallback ever takes over; on
            // later takeovers the same long text is a re-read, so it
            // shrinks to the short form. The limit itself (playback ends
            // when the screen closes) is safety information and stays in
            // both forms.
            val firstTime = !prefs().getBoolean("fallbackAnnounced", false)
            if (firstTime) {
                prefs().edit().putBoolean("fallbackAnnounced", true).apply()
                val reason = lastConnectError?.let { "（理由：$it）" } ?: ""
                Toast.makeText(
                    this,
                    "再生サービスに接続できませんでした$reason。簡易再生します（画面を閉じると再生は止まります）",
                    Toast.LENGTH_LONG,
                ).show()
            } else {
                Toast.makeText(
                    this,
                    "接続できませんでした。簡易再生中（画面を閉じると止まります）",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
        executePlaySong(songId)
    }

    private fun ensureLocalPlayer(): ExoPlayer {
        localPlayer?.let { return it }
        val p = ExoPlayer.Builder(this)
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
            scheduler = HandlerScheduler(mainHandler),
            now = { System.currentTimeMillis() },
            pause = {
                localPlayer?.pause()
                Toast.makeText(this, "スリープタイマーで停止しました", Toast.LENGTH_SHORT).show()
            },
            onChanged = { state, _ ->
                sleepDeadlineMs = state.deadlineMs
                sleepEndOfTrack = state.endOfTrack
                scheduleRender()
            },
        )
        startPositionPolling()
        return p
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // OP-06: the artwork scale animation starts HERE, in the
            // state-change callback — renderSheet() picks the previous
            // resting scale up and animates from it. (Through v0.9.0
            // the animation lived in the polling loop, where the
            // listener's own rebuild had already replaced the artwork
            // at its final scale — the breath was implemented but never
            // actually seen.)
            if (sheetOpen) {
                artScaleFrom = if (isPlaying) 0.86f else 1f
                scheduleRender()
            }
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
                currentVersionId = mediaId
                snapshot?.version(mediaId)?.let { version ->
                    loadedSongId = version.songId
                    if (fallback.active &&
                        reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
                    ) {
                        io.execute {
                            library.recordPlay(
                                version.songId, version.id, System.currentTimeMillis(),
                            )
                        }
                    }
                    ensureArtwork(version.id)
                }
            }
            syncQueueFromPlayer()
            lastLrcIndex = -2 // new song: recompute the sung line
            scheduleRender()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (fallback.active && playbackState == Player.STATE_ENDED) {
                fallbackSleep?.onPlaybackEnded()
            }
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            // Queue edits (ours, or a lock-screen skip changing the
            // timeline) keep the model and the persisted copy in step.
            syncQueueFromPlayer()
        }

        override fun onPlayerError(error: PlaybackException) {
            // Playback audit PB-01: a dead file (deleted/moved after
            // import) or an undecodable format used to fail silently
            // — the player just stopped, the UI kept showing the
            // song, and pressing play did nothing. Surface it, and
            // move on to the next queued song when there is one.
            // OP-03: when the parallel preflight already reported this
            // exact file as missing, its message is the clearer one —
            // don't stack this one on top of it.
            val erroredId = activePlayer()?.currentMediaItem?.mediaId
            if (erroredId != null && erroredId == notFoundVersionId) {
                notFoundVersionId = null
            } else {
                Toast.makeText(
                    this@MainActivity,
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
     * The one entry point for "play this song" (shelf rows, the resume
     * card, the mini player and the Now play button all land here).
     *
     * The choice is reflected on screen immediately (the mini player
     * shows the tapped song even while the connection is still being
     * established), the file's existence is checked before anything is
     * queued, and the gate then guarantees the request either reaches
     * play() or ends in a visible error.
     */
    private fun requestPlaySong(songId: String) {
        stopAudition()
        val snap = snapshot ?: return
        val version = chosenVersion(snap, songId)
        version?.let { currentVersionId = it.id }
        render()
        lastPlayRequestSongId = songId
        // OP-03: the play request goes out NOW, on this tap. Through
        // v0.9.0 it waited in line behind the file-existence check AND
        // the jacket extraction on the single io thread — which a
        // running Downloads scan could delay further — so the sound
        // started measurably after the tap. The check and the artwork
        // are decoration beside the main act; they now run BESIDE the
        // request (own executor), never in front of it.
        // Once the fallback owns playback, requests never go back
        // to the session funnel (no retries, no double playback).
        if (fallback.routeForPlay() == FallbackState.Route.LOCAL) {
            startFallbackPlayback(songId, announce = false)
        } else {
            applyGateActions(gate.requestPlay(songId))
        }
        if (version != null) {
            // The jacket lands when it lands; the sheet / mini player
            // swap it in on arrival (ensureArtwork re-renders).
            ensureArtwork(version.id)
            // The existence check, in parallel: a file deleted/moved
            // after import must still be reported honestly — but as a
            // follow-up, not a gate. If the player has already taken
            // the song and the file turns out to be gone, stop it and
            // say why; if the player errors first, its own path (with
            // the not-found suppression) covers it.
            playIo.execute {
                if (isUriPlayable(version.uri)) return@execute
                mainHandler.post {
                    // A newer tap supersedes this request.
                    if (destroyed || lastPlayRequestSongId != songId) return@post
                    val c = activePlayer() ?: return@post
                    if (c.currentMediaItem?.mediaId != version.id) return@post
                    notFoundVersionId = version.id
                    c.stop()
                    Toast.makeText(
                        this@MainActivity,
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
                "content" -> contentResolver.openInputStream(uri)?.use { true } ?: false
                "file" -> uri.path?.let { File(it).exists() } ?: false
                else -> true // Unknown scheme: let the player try; its error path reports.
            }
        } catch (_: Exception) {
            false
        }
    }

    /** The version a play of [songId] starts with: the resume version for
     *  the resume song, the latest version otherwise. */
    private fun chosenVersion(snap: LibrarySnapshot, songId: String): SongVersion? {
        val swv = snap.song(songId) ?: return null
        return when {
            snap.resume?.songId == songId ->
                swv.versions.firstOrNull { it.id == snap.resume.versionId }
                    ?: swv.versions.lastOrNull()
            else -> swv.versions.lastOrNull()
        }
    }

    /** Executes a play on the active player (session controller, or the
     *  local fallback player once it has taken over). If the session
     *  player was expected but lost anyway, the request re-enters the
     *  funnel instead of being dropped. */
    private fun executePlaySong(songId: String, playWhenReady: Boolean = true) {
        val snap = snapshot ?: return
        val c = activePlayer() ?: run {
            applyGateActions(gate.requestPlay(songId, playWhenReady))
            return
        }
        // Playlist = the list the user is looking at (baseline check
        // §2-B, fixed in v0.9.0): ShelfQuery's visible list — filter,
        // search and sort applied — one chosen version per song. Through
        // v0.8.0 the queue always walked the WHOLE shelf, so playing
        // from ★だけ still advanced into unstarred songs. Items and the
        // start index are built in a single pass so they can never drift
        // apart (the old code counted the index over all songs but the
        // items over only the ones that built successfully).
        val visible = ShelfQuery.visible(snap, filter, searchQuery, sort)
        val items = mutableListOf<MediaItem>()
        var startIndex = -1
        var startPos = 0L
        for (swv in visible) {
            val chosen = chosenVersion(snap, swv.song.id) ?: continue
            val item = mediaItem(chosen.id) ?: continue
            if (swv.song.id == songId) {
                startIndex = items.size
                currentVersionId = chosen.id
                if (snap.resume?.songId == songId) startPos = snap.resume.positionMs
            }
            items.add(item)
        }
        if (items.isEmpty() || startIndex < 0) return
        loadedSongId = songId
        c.setMediaItems(items, startIndex, startPos)
        c.setPlaybackSpeed(playbackSpeed)
        c.prepare()
        c.playWhenReady = playWhenReady
        // The queue model takes the same ids in the same order. Persisting
        // it (restart restore), the history entry and the "heard" flag are
        // the service's job: it sees this playlist arrive and the first
        // audible play, whether or not this screen is still around.
        queue.setAll(items.map { it.mediaId })
        persistQueue()
        if (fallback.active) {
            val startedVersion = currentVersionId
            io.execute {
                library.setHeard(songId)
                if (startedVersion != null) {
                    library.recordPlay(songId, startedVersion, System.currentTimeMillis())
                }
            }
        }
        render()
        if (playWhenReady) armStartWatchdog()
    }

    /** The playback service persists the real queue for the restart
     *  restore. The activity writes it itself only while the local
     *  fallback player (no service) is the one playing. */
    private fun persistQueue() {
        if (!fallback.active) return
        val index = activePlayer()?.currentMediaItemIndex ?: 0
        prefs().edit()
            .putString("queueIds", queue.serialize())
            .putInt("queueIndex", index)
            .apply()
    }

    /** Mirrors the player's timeline into the queue model (the timeline
     *  is the truth after transitions and external edits, e.g. lock
     *  screen skips). */
    private fun syncQueueFromPlayer() {
        val p = activePlayer() ?: return
        if (p.mediaItemCount == 0) return
        val ids = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId }
        if (ids != queue.ids) {
            queue.setAll(ids)
        }
        persistQueue()
    }

    /**
     * After a play is issued, check once that sound is actually on its
     * way. The silent case this catches: play() is accepted but playback
     * never begins (e.g. audio focus held by another app) — no error is
     * delivered, the position just never moves. A deliberate pause clears
     * playWhenReady, so it never trips this (PlaybackRules.startStalled).
     */
    private fun armStartWatchdog() {
        mainHandler.postDelayed(object : Runnable {
            override fun run() {
                if (destroyed) return
                val c = activePlayer() ?: return
                if (PlaybackRules.startStalled(
                        isPlaying = c.isPlaying,
                        isBuffering = c.playbackState == Player.STATE_BUFFERING,
                        playWhenReady = c.playWhenReady,
                    )
                ) {
                    Toast.makeText(
                        this@MainActivity,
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
        mainHandler.post(object : Runnable {
            override fun run() {
                if (destroyed) return
                val c = activePlayer()
                val playing = c?.isPlaying == true
                if (c != null && miniPlayView != null && playing != miniPlayShowingPlaying) {
                    miniPlayShowingPlaying = playing
                    miniPlayView?.setImageDrawable(PlayPauseDrawable(Ui.TEXT, playing))
                    miniPlayView?.contentDescription = if (playing) "一時停止" else "再生"
                }
                if (c != null && sheetOpen) {
                    val seek = sheetFrame.findViewWithTag<SeekBar>("seek")
                    val remain = sheetFrame.findViewWithTag<TextView>("remain")
                    val elapsed = sheetFrame.findViewWithTag<TextView>("elapsed")
                    val play = sheetFrame.findViewWithTag<ImageView>("playbtn")
                    val dragging = seek?.isPressed == true
                    if (seek != null && !dragging) {
                        val dur = c.duration
                        if (dur > 0 && seek.max != dur.toInt()) seek.max = dur.toInt()
                        seek.progress = c.currentPosition.toInt()
                    }
                    if (!dragging) {
                        if (remain != null) {
                            val left = (c.duration - c.currentPosition).coerceAtLeast(0)
                            remain.text = "-${Ui.formatDuration(left)}"
                        }
                        if (elapsed != null) elapsed.text = Ui.formatDuration(c.currentPosition)
                    }
                    if (play != null && playing != sheetPlayShowingPlaying) {
                        sheetPlayShowingPlaying = playing
                        play.setImageDrawable(PlayPauseDrawable(Ui.TEXT, playing))
                        play.contentDescription = if (playing) "一時停止" else "再生"
                    }
                    // Live sleep-timer countdown update while active.
                    if (sleepDeadlineMs != null || sleepEndOfTrack) {
                        sheetFrame.findViewWithTag<TextView>("sleeptimer")?.text =
                            SleepTimer.activeLabel(System.currentTimeMillis(), sleepDeadlineMs, sleepEndOfTrack)
                    }
                    // Live LRC synced lyrics auto-follow: update highlight in-place
                    // and smoothly scroll to the active line whenever it changes.
                    if (sheetTab == 0) {
                        val snap = snapshot
                        val song = currentVersionId?.let { snap?.version(it) }?.let { snap?.song(it.songId) }?.song
                        val lrcLines = song?.let { cachedLrcFor(it) }
                        if (lrcLines != null) {
                            val idx = Lrc.lineIndexAt(lrcLines, c.currentPosition)
                            if (idx != lastLrcIndex) {
                                lastLrcIndex = idx
                                val box = sheetFrame.findViewWithTag<ViewGroup>("lyricsbox")
                                if (box != null) {
                                    for (i in 0 until box.childCount) {
                                        val tv = box.getChildAt(i) as? TextView ?: continue
                                        val active = i == idx
                                        tv.setTextColor(if (active) Ui.TEXT else Ui.MUTED)
                                        tv.setTypeface(
                                            null,
                                            if (active) android.graphics.Typeface.BOLD
                                            else android.graphics.Typeface.NORMAL,
                                        )
                                    }
                                    if (idx >= 0) scrollLyricsToLine(idx)
                                }
                            }
                        }
                    }
                }
                mainHandler.postDelayed(this, POLL_MS)
            }
        })
    }

    /** With the session player the service saves the position. Only the
     *  local fallback player (no service) is saved from here. */
    private fun saveFallbackResume() {
        if (!fallback.active) return
        val c = activePlayer() ?: return
        val versionId = c.currentMediaItem?.mediaId ?: return
        val snap = snapshot ?: return
        val version = snap.version(versionId) ?: return
        // Playback audit PB-04: a track that ran to the end used to store
        // its end as the resume point, so the next play finished instantly.
        // PlaybackRules stores 0 for a finished track instead.
        val dur = c.duration.takeIf { it > 0 } ?: version.durationMs
        val pos = PlaybackRules.resumePosition(c.currentPosition, dur)
        io.execute { library.saveResume(version.songId, version.id, pos) }
    }

    /** A queue item for [versionId]. The jacket is referenced by URI (no
     *  disk read here, no picture bytes through the session IPC); the
     *  service extracts it ahead of playback. */
    private fun mediaItem(versionId: String): MediaItem? {
        val snap = snapshot ?: return null
        return MediaItems.build(snap, versionId, EmbeddedArtwork.uri(this, versionId))
    }

    /**
     * Extracts the embedded jacket for [versionId] on the io thread
     * (once per version per activity) and re-renders when one lands, so
     * the sheet / mini player swap the color tile for the real picture.
     */
    private fun ensureArtwork(versionId: String) {
        if (artworkBitmaps.get(versionId) != null || versionId in artworkAttempted) return
        artworkAttempted += versionId
        val version = snapshot?.version(versionId) ?: return
        io.execute {
            val bmp = EmbeddedArtwork.bitmap(
                EmbeddedArtwork.extract(this, versionId, version.uri)
            )
            if (bmp != null) {
                mainHandler.post {
                    artworkBitmaps.put(versionId, bmp)
                    if (!destroyed) scheduleRender()
                }
            }
        }
    }

    override fun onPlaySong(songId: String) {
        // v0.6.0 experience change, Apple Music style: play in place. The
        // tapped song starts where the user is (shelf / inbox) and the
        // mini player appears with it; tapping the mini player opens the
        // player sheet (v0.8.0). Before v0.6.0, the tap also jumped to a
        // player tab — and, with no live controller, silently did nothing.
        requestPlaySong(songId)
    }

    override fun onOpenNow() {
        openSheet()
    }

    override fun onClosePlayerSheet() {
        closeSheet()
    }

    override fun onTogglePlayPause() {
        stopAudition()
        val c = activePlayer()
        if (c != null && c.mediaItemCount > 0) {
            if (c.isPlaying) {
                c.pause()
            } else {
                // Playback audit PB-03: play() alone does not restart a player
                // that ran to the end (STATE_ENDED) or stopped on an error
                // (STATE_IDLE) — the button looked dead. Rewind / re-prepare
                // first, then play.
                when (c.playbackState) {
                    Player.STATE_ENDED -> c.seekToDefaultPosition()
                    Player.STATE_IDLE -> c.prepare()
                }
                c.play()
                armStartWatchdog()
            }
            render()
            return
        }
        // Nothing is loaded in the player (or the controller is not up
        // yet): start the song on screen through the funnel — the
        // displayed song first, the resume song second. Before v0.6.0
        // this path only knew the resume song (so the play button on
        // another song's Now screen started the wrong song), and with no
        // controller it did nothing at all (PB-08's reconnect dropped
        // the request on the floor).
        val snap = snapshot ?: return
        val songId = currentVersionId?.let { snap.version(it)?.songId }
            ?: snap.resume?.songId
            ?: return
        requestPlaySong(songId)
    }

    /** Transport buttons on いま: walk the existing shelf-order playlist —
     *  the same queue the lock-screen next/previous already uses. */
    override fun onNextTrack() {
        try {
            activePlayer()?.seekToNext()
        } catch (_: Exception) {
            // No live player (e.g. JVM tests): nothing to skip.
        }
    }

    override fun onPreviousTrack() {
        try {
            activePlayer()?.seekToPrevious()
        } catch (_: Exception) {
            // No live player (e.g. JVM tests): nothing to skip.
        }
    }

    // --- v0.9.0 transport additions (#4/#5/#6/#7/#8/#41) ---------------

    override fun onToggleShuffle() {
        val p = activePlayer() ?: return
        p.shuffleModeEnabled = !p.shuffleModeEnabled
        render()
    }

    override fun onToggleRepeat() {
        val p = activePlayer() ?: return
        // OFF -> ALL -> ONE -> OFF, the mainstream cycle; the sheet's
        // repeat icon shows the "1" while ONE is active.
        p.repeatMode = when (p.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        render()
    }

    override fun onSeekBy(deltaMs: Long) {
        val p = activePlayer() ?: return
        p.seekTo(PlaybackRules.seekTarget(p.currentPosition, deltaMs, p.duration))
        render()
    }

    override fun onSpeedTap() {
        val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        val next = speeds.firstOrNull { it > playbackSpeed + 0.001f } ?: speeds.first()
        playbackSpeed = next
        prefs().edit().putFloat("speed", next).apply()
        activePlayer()?.setPlaybackSpeed(next)
        render()
    }

    override fun onVolumeChange(level: Int) {
        getSystemService(android.media.AudioManager::class.java)
            ?.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, level, 0)
    }

    override fun onSheetTab(index: Int) {
        sheetTab = index
        render()
    }

    override fun onCrossfadeToggle() {
        val now = !prefs().getBoolean("crossfade", false)
        prefs().edit().putBoolean("crossfade", now).apply()
        render()
    }

    // --- v0.9.0 queue editing (#13/#14/#15) -----------------------------

    override fun onQueueMove(index: Int, delta: Int) {
        val p = activePlayer() ?: return
        val edit = queue.move(index, index + delta)
        if (edit is QueueState.Edit.Move) {
            p.moveMediaItem(edit.from, edit.to)
        }
        persistQueue()
        render()
    }

    override fun onQueueRemove(index: Int) {
        val p = activePlayer() ?: return
        val wasCurrent = p.currentMediaItemIndex == index
        queue.removeAt(index)
        p.removeMediaItem(index)
        if (p.mediaItemCount == 0) {
            currentVersionId = null
            loadedSongId = null
            sheetOpen = false
        } else if (wasCurrent) {
            currentVersionId = p.currentMediaItem?.mediaId
            snapshot?.version(currentVersionId ?: "")?.let { loadedSongId = it.songId }
        }
        persistQueue()
        render()
    }

    override fun onQueueJump(index: Int) {
        stopAudition()
        val p = activePlayer() ?: return
        if (index !in 0 until p.mediaItemCount) return
        p.seekTo(index, 0L)
        p.prepare()
        p.play()
        render()
    }

    override fun onSongLongPress(songId: String) {
        val snap = snapshot ?: return
        val swv = snap.song(songId) ?: return
        val song = swv.song
        val starLabel = if (song.starred) "★ お気に入りを外す" else "★ お気に入りに入れる"
        AlertDialog.Builder(this)
            .setTitle(song.title)
            .setItems(arrayOf("次に再生", "あとで再生", starLabel, "共有")) { _, which ->
                when (which) {
                    0 -> insertIntoQueue(songId, next = true)
                    1 -> insertIntoQueue(songId, next = false)
                    2 -> onToggleStar(songId)
                    3 -> shareSong(song, swv.versions.lastOrNull())
                }
            }
            .setNegativeButton("閉じる", null)
            .show().apply { styleDialogButtons() }
    }

    private fun shareSong(song: Song, version: SongVersion?) {
        try {
            val uri = version?.uri?.let { Uri.parse(it) }
            val intent = if (uri != null && uri.scheme == "content") {
                Intent(Intent.ACTION_SEND).apply {
                    type = "audio/*"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, song.title)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                val text = buildString {
                    append(song.title)
                    if (song.service.isNotBlank()) append(" (${song.service})")
                    if (song.lyrics.isNotBlank()) append("\n\n").append(song.lyrics)
                }
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, song.title)
                    putExtra(Intent.EXTRA_TEXT, text)
                }
            }
            startActivity(Intent.createChooser(intent, "曲を共有"))
        } catch (_: Exception) {
            Toast.makeText(this, "共有できるアプリが見つかりませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    private fun insertIntoQueue(songId: String, next: Boolean) {
        val snap = snapshot ?: return
        val version = chosenVersion(snap, songId) ?: return
        val p = activePlayer()
        if (p == null || p.mediaItemCount == 0) {
            // No queue to insert into: "play next" degrades to playing
            // the song (its visible-list queue starts from it).
            onPlaySong(songId)
            return
        }
        val edit = if (next) {
            queue.insertNext(version.id, p.currentMediaItemIndex)
        } else {
            queue.appendLater(version.id)
        }
        when (edit) {
            is QueueState.Edit.Insert -> {
                val item = mediaItem(version.id) ?: return
                p.addMediaItem(edit.index, item)
            }
            is QueueState.Edit.Move -> p.moveMediaItem(edit.from, edit.to)
            else -> Unit // None: already queued next / is the current song
        }
        persistQueue()
        Toast.makeText(
            this,
            if (next) "次に再生します" else "あとで再生に入れました",
            Toast.LENGTH_SHORT,
        ).show()
        render()
    }

    // --- v0.9.0 delete / discard (#25) ----------------------------------

    override fun onDeleteSong(song: Song) {
        AlertDialog.Builder(this)
            .setTitle("この曲を削除しますか？")
            .setMessage(
                "「${song.title}」をアプリから外します。\n" +
                    "ファイルは端末に残りますが、このアプリでは二度と取り込みません。\n" +
                    "（安全のため、実ファイルの削除は行いません）"
            )
            .setPositiveButton("削除する") { _, _ ->
                // Only this song's versions leave the queue (the snapshot
                // that follows drives adoptSnapshot -> purgeStaleQueueItems):
                // if it is playing the player moves on to the next entry,
                // everything else stays queued.
                io.execute {
                    library.deleteSong(song.id)
                    mainHandler.post { if (!destroyed) refresh() }
                }
            }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    override fun onDiscardPending(item: PendingItem) {
        AlertDialog.Builder(this)
            .setTitle("このファイルを破棄しますか？")
            .setMessage(
                "「${item.fileName}」をアプリから外します。\n" +
                    "ファイルは端末に残りますが、このアプリでは二度と取り込みません。\n" +
                    "（安全のため、実ファイルの削除は行いません）"
            )
            .setPositiveButton("破棄する") { _, _ ->
                if (auditioningPendingId == item.id) stopAudition()
                io.execute {
                    library.discardPending(item.id)
                    mainHandler.post { if (!destroyed) refresh() }
                }
            }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    /** Sort picker (#20): a single-choice dialog from the shelf's sort
     *  row; the choice persists by enum name. */
    private fun showSortDialog() {
        val sorts = ShelfSort.entries
        AlertDialog.Builder(this)
            .setTitle("並び替え")
            .setSingleChoiceItems(
                sorts.map { it.label }.toTypedArray(),
                sorts.indexOf(sort),
            ) { dialog, which ->
                sort = sorts[which]
                prefs().edit().putString("shelfSort", sort.name).apply()
                dialog.dismiss()
                render()
            }
            .setNegativeButton("閉じる", null)
            .show().apply { styleDialogButtons() }
    }

    override fun onSelectVersion(versionId: String) {
        val snap = snapshot ?: return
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
        currentVersionId = versionId
        io.execute { library.saveResume(target.songId, target.id, plan.positionMs) }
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
                    queue.setAll(updatedItems.map { it.mediaId })
                    persistQueue()
                }
            }
        }
        render()
    }

    override fun onToggleStar(songId: String) {
        val snap = snapshot ?: return
        val starred = snap.song(songId)?.song?.starred == true
        io.execute {
            library.setStarred(songId, !starred)
            mainHandler.post { refresh() }
        }
    }

    override fun onSeekTo(positionMs: Long) {
        activePlayer()?.seekTo(positionMs)
    }

    override fun onSleepTimerTap() {
        val minutesList = SleepTimer.OPTIONS_MINUTES
        val labels = (minutesList.map { "${it}分" } + listOf("この曲の終わり", "オフ")).toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("スリープタイマー")
            .setItems(labels) { _, which ->
                val mode = when {
                    which < minutesList.size -> minutesList[which]
                    which == minutesList.size -> SleepTimer.END_OF_TRACK
                    else -> 0
                }
                setSleepTimer(mode)
            }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    /** Sets the timer where it runs: in the playback service (so it keeps
     *  working with this screen gone), or on the local fallback player. */
    private fun setSleepTimer(mode: Int) {
        if (fallback.active) {
            fallbackSleep?.apply(mode)
            return
        }
        val c = controller
        if (c == null) {
            Toast.makeText(this, "再生サービスに接続できていません", Toast.LENGTH_SHORT).show()
            return
        }
        val args = Bundle().apply { putInt(SleepTimerExtras.ARG_MODE, mode) }
        c.sendCustomCommand(SessionCommand(SleepTimerExtras.COMMAND_SET, Bundle.EMPTY), args)
        // The label follows the session extras the service publishes back.
    }

    // ---------- permission / onboarding ----------

    override fun onPermissionAllow() {
        val systemRequested = prefs().getBoolean("permissionSystemRequested", false)
        if (!systemRequested || shouldShowRequestPermissionRationale(audioPermission())) {
            permissionLauncher.launch(audioPermission())
        } else {
            showPermissionSettingsGuidanceDialog()
        }
    }

    override fun onPermissionLater() {
        prefs().edit().putBoolean("permissionAsked", true).apply()
        render()
    }

    private fun showPermissionSettingsGuidanceDialog() {
        AlertDialog.Builder(this)
            .setTitle("取り込みの許可")
            .setMessage("取り込みの許可は端末の設定から有効にできます。「設定を開く」からアプリの許可を開いてください。")
            .setPositiveButton("設定を開く") { _, _ ->
                try {
                    startActivity(
                        Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$packageName"),
                        )
                    )
                } catch (_: Exception) {
                    // Settings deep link unavailable; the shelf row remains.
                }
            }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    /** Gear on the shelf: shows privacy note, permission status/recovery,
     *  manual file import (ACTION_OPEN_DOCUMENT), and ignored-song recovery. */
    override fun onPermissionSettings() {
        io.execute {
            val ignored = library.ignoredCount()
            mainHandler.post {
                if (destroyed) return@post
                val granted = hasAudioPermission()
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(
                        Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 12),
                        Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 4),
                    )
                }
                val statusText = if (granted) {
                    "自動取り込みは有効です（Download / Recordings / Music）"
                } else {
                    "自動取り込みは止まっています"
                }
                box.addView(Ui.text(this, statusText, Ui.TYPE_SUB, Ui.TEXT, bold = true))
                box.addView(Ui.text(this, "端末内のみ保存・外部送信なし", Ui.TYPE_CAPTION, Ui.MUTED).apply {
                    setPadding(0, Ui.dp(this@MainActivity, 4), 0, Ui.dp(this@MainActivity, 14))
                })
                var dialogRef: AlertDialog? = null
                if (!granted) {
                    box.addView(Ui.primaryButton(this, "自動取り込みを許可する") {
                        dialogRef?.dismiss()
                        onPermissionAllow()
                    }, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = Ui.dp(this@MainActivity, 10) })
                }
                box.addView(Ui.secondaryButton(this, "ファイルを選んで追加") {
                    dialogRef?.dismiss()
                    try {
                        openDocumentLauncher.launch(arrayOf("audio/*"))
                    } catch (_: Exception) {
                        Toast.makeText(this, "ファイル選択画面を開けませんでした", Toast.LENGTH_SHORT).show()
                    }
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = Ui.dp(this@MainActivity, 10) })
                box.addView(Ui.secondaryButton(this, "ライブラリを書き出す（バックアップ）") {
                    dialogRef?.dismiss()
                    try {
                        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.JAPAN)
                            .format(java.util.Date())
                        exportLauncher.launch("amateur-library-$stamp.json")
                    } catch (_: Exception) {
                        Toast.makeText(this, "保存先の選択画面を開けませんでした", Toast.LENGTH_SHORT).show()
                    }
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = Ui.dp(this@MainActivity, 10) })
                box.addView(Ui.secondaryButton(this, "ライブラリを読み込む（置き換え）") {
                    dialogRef?.dismiss()
                    try {
                        importLibraryLauncher.launch(
                            arrayOf("application/json", "text/plain", "application/octet-stream"),
                        )
                    } catch (_: Exception) {
                        Toast.makeText(this, "ファイル選択画面を開けませんでした", Toast.LENGTH_SHORT).show()
                    }
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = Ui.dp(this@MainActivity, 10) })
                if (ignored > 0) {
                    box.addView(Ui.secondaryButton(this, "削除・破棄した曲を再取り込み（${ignored}件）") {
                        dialogRef?.dismiss()
                        io.execute {
                            val cleared = library.clearIgnored()
                            mainHandler.post {
                                if (!destroyed) {
                                    Toast.makeText(
                                        this@MainActivity,
                                        "${cleared}件の再取り込みを有効にしました",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                    scanAndRefresh()
                                }
                            }
                        }
                    }, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ))
                }
                dialogRef = AlertDialog.Builder(this)
                    .setTitle("取り込みの設定")
                    .setView(box)
                    .setNegativeButton("閉じる", null)
                    .show().apply { styleDialogButtons() }
            }
        }
    }

    // ---------- library backup file (書き出し / 読み込み) ----------

    /** Writes the whole library (songs, lyrics, prompts, stars, versions,
     *  resume, history) as one JSON file the user chose. Audio files are
     *  not included — only references to them. */
    private fun exportLibraryTo(uri: Uri) {
        io.execute {
            val ok = try {
                val text = library.exportJson()
                contentResolver.openOutputStream(uri, "wt")?.use {
                    it.write(text.toByteArray(Charsets.UTF_8))
                } != null
            } catch (e: Exception) {
                Log.w(TAG, "library export failed", e)
                false
            }
            mainHandler.post {
                if (destroyed) return@post
                Toast.makeText(
                    this,
                    if (ok) "ライブラリを書き出しました" else "書き出せませんでした",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun confirmImportLibrary(uri: Uri) {
        AlertDialog.Builder(this)
            .setTitle("ライブラリを読み込みますか？")
            .setMessage(
                "いまの棚（曲・歌詞・プロンプト・★・続き）を、選んだファイルの内容に置き換えます。\n" +
                    "置き換え前の内容はアプリ内に1つだけ控えを残します。"
            )
            .setPositiveButton("読み込む") { _, _ -> importLibraryFrom(uri) }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    private fun importLibraryFrom(uri: Uri) {
        io.execute {
            val ok = try {
                val text = contentResolver.openInputStream(uri)?.use {
                    it.readBytes().toString(Charsets.UTF_8)
                }
                text != null && library.importJson(text)
            } catch (e: Exception) {
                Log.w(TAG, "library import failed", e)
                false
            }
            mainHandler.post {
                if (destroyed) return@post
                Toast.makeText(
                    this,
                    if (ok) "ライブラリを読み込みました" else "読み込めませんでした（ライブラリのファイルではありません）",
                    Toast.LENGTH_LONG,
                ).show()
                if (ok) refresh()
            }
        }
    }

    private fun importPickedAudioUri(uri: Uri) {
        io.execute {
            val fileName = queryDisplayName(uri) ?: "imported_${System.currentTimeMillis()}.mp3"
            var resolvedUri = uri.toString()
            val persisted = try {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
                true
            } catch (_: Exception) {
                false
            }
            if (!persisted) {
                // Fallback: copy into app-private storage so playback stays
                // valid even after the temporary SAF grant expires.
                try {
                    val dir = File(filesDir, "imported").apply { mkdirs() }
                    val safeName = fileName.replace(Regex("[^A-Za-z0-9._\\-\\p{L}]"), "_")
                    val dest = File(dir, "${UUID.randomUUID()}_$safeName")
                    contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (dest.exists() && dest.length() > 0L) {
                        resolvedUri = Uri.fromFile(dest).toString()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to copy picked audio file", e)
                }
            }
            val durationMs = extractDurationMs(Uri.parse(resolvedUri))
            val scanned = ScannedFile(
                uri = resolvedUri,
                fileName = fileName,
                titleMeta = null,
                durationMs = durationMs,
                dateMs = System.currentTimeMillis(),
            )
            val result = library.importScanned(listOf(scanned))
            library.retireSamplesIfRealSongsExist()
            mainHandler.post {
                if (!destroyed) {
                    val msg = if (result.addedSongs + result.addedVersions + result.addedPending > 0) {
                        "「$fileName」を取り込みました"
                    } else {
                        "「$fileName」はすでに取り込まれています"
                    }
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    refresh()
                }
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }

    private fun extractDurationMs(uri: Uri): Long {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(this, uri)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
    }

    // ---------- unbundle / song text (R2-01 / R2-03) ----------

    override fun onUnbundleVersion(version: SongVersion) {
        AlertDialog.Builder(this)
            .setTitle("このバージョンを外しますか")
            .setMessage("「${version.fileName}」を棚から外して「入れる」に戻します。そこで束ね直したり、新しい曲にできます。")
            .setPositiveButton("外す") { _, _ ->
                // The version leaves the queue through the same purge as a
                // delete (only its own entry is removed).
                io.execute {
                    library.unbundleVersion(version.id)
                    mainHandler.post {
                        // Show where it landed: close the sheet (the
                        // version it showed is gone) and go to 入れる.
                        sheetOpen = false
                        tab = 1
                        refresh()
                    }
                }
            }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    override fun onEditSongText(song: Song) {
        fun field(hint: String, value: String, lines: Int) = EditText(this).apply {
            this.hint = hint
            setText(value)
            minLines = lines
        }
        // #24 (v0.9.0): the title joins this dialog — renaming was the
        // one metadata edit with no home before. It goes through
        // Library.renameSong (baseKey stays, so bundling is untouched).
        val title = field("曲名", song.title, 1)
        val lyrics = field("歌詞", song.lyrics, 3)
        val prompt = field("プロンプト", song.prompt, 2)
        val service = field("サービス（例：Suno）", song.service, 1)
        val model = field("モデル（例：v4）", song.model, 1)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 16), 0, Ui.dp(this@MainActivity, 16), 0)
            addView(title)
            addView(lyrics)
            addView(prompt)
            addView(service)
            addView(model)
        }
        val scroll = ScrollView(this).apply { addView(box) }
        AlertDialog.Builder(this)
            .setTitle("曲名・歌詞・プロンプトを編集")
            .setView(scroll)
            .setPositiveButton("保存") { _, _ ->
                io.execute {
                    library.renameSong(song.id, title.text.toString())
                    library.setSongText(
                        song.id,
                        lyrics.text.toString(),
                        prompt.text.toString(),
                        service.text.toString(),
                        model.text.toString(),
                    )
                    mainHandler.post { refresh() }
                }
            }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    // ---------- inbox ----------

    override fun onPastePending(item: PendingItem) {
        fun field(hint: String, value: String, lines: Int) = EditText(this).apply {
            this.hint = hint
            setText(value)
            minLines = lines
        }
        val title = field("曲名", item.title, 1)
        val lyrics = field("歌詞", item.lyrics, 3)
        val prompt = field("プロンプト", item.prompt, 2)
        val service = field("サービス（例：Suno）", item.service, 1)
        val model = field("モデル（例：v4）", item.model, 1)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 16), 0, Ui.dp(this@MainActivity, 16), 0)
            addView(title)
            addView(lyrics)
            addView(prompt)
            addView(service)
            addView(model)
        }
        val scroll = ScrollView(this).apply { addView(box) }
        AlertDialog.Builder(this)
            .setTitle("曲名・歌詞・プロンプトを入力")
            .setView(scroll)
            .setPositiveButton("保存") { _, _ ->
                io.execute {
                    library.setPendingText(
                        item.id,
                        lyrics.text.toString(),
                        prompt.text.toString(),
                        title = title.text.toString(),
                        service = service.text.toString(),
                        model = model.text.toString(),
                    )
                    mainHandler.post { refresh() }
                }
            }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    override fun onResolvePending(item: PendingItem, targetSongId: String?) {
        if (auditioningPendingId == item.id) stopAudition()
        io.execute {
            library.resolvePending(item.id, targetSongId)
            // Resolving a real file can be the moment the first real song
            // lands — the samples retire then too (F16).
            library.retireSamplesIfRealSongsExist()
            mainHandler.post { refresh() }
        }
    }

    override fun onCopyText(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, "${label}をコピーしました", Toast.LENGTH_SHORT).show()
    }

    override fun onAuditionPending(item: PendingItem) {
        val existing = auditionPlayer
        if (auditioningPendingId == item.id && existing != null) {
            if (existing.isPlaying) {
                existing.pause()
            } else {
                activePlayer()?.takeIf { it.isPlaying }?.pause()
                if (existing.playbackState == Player.STATE_ENDED) {
                    existing.seekTo(0L)
                }
                existing.play()
            }
            render()
            return
        }
        activePlayer()?.takeIf { it.isPlaying }?.pause()
        try {
            val player = existing ?: ExoPlayer.Builder(this)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    /* handleAudioFocus = */ true,
                )
                .build().also { p ->
                    p.addListener(object : Player.Listener {
                        override fun onIsPlayingChanged(isPlaying: Boolean) {
                            if (!destroyed) scheduleRender()
                        }

                        override fun onPlaybackStateChanged(playbackState: Int) {
                            if (playbackState == Player.STATE_ENDED) {
                                auditioningPendingId = null
                                if (!destroyed) scheduleRender()
                            }
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            auditioningPendingId = null
                            if (!destroyed) {
                                Toast.makeText(
                                    this@MainActivity,
                                    "このファイルは試聴できませんでした",
                                    Toast.LENGTH_SHORT,
                                ).show()
                                scheduleRender()
                            }
                        }
                    })
                    auditionPlayer = p
                }
            auditioningPendingId = item.id
            player.setMediaItem(MediaItem.fromUri(item.uri))
            player.prepare()
            player.play()
            render()
        } catch (_: Exception) {
            auditioningPendingId = null
            Toast.makeText(this, "試聴を開始できませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopAudition() {
        auditioningPendingId = null
        auditionPlayer?.let {
            it.stop()
            it.clearMediaItems()
        }
    }

    companion object {
        /** Log tag for connection diagnostics (v0.7.0): every connection
         *  failure lands here with its full exception. */
        const val TAG = "AmateurPlayback"

        /** Play-history rows shown in the sheet's つぎ segment (#23). */
        const val HISTORY_ROWS = 10

        // Bar geometry shared by the tab bar, the mini player and the
        // content insets, so the three can never drift into overlap.
        const val TAB_BAR_DP = 62
        const val MINI_HEIGHT_DP = 58
        const val MINI_GAP_DP = 8

        /** A controller connection that has neither succeeded nor failed
         *  within this window counts as stuck and is retried. */
        const val CONNECT_TIMEOUT_MS = 4_000L

        /** After issuing play, sound must be on its way within this
         *  window or the user is told (PlaybackRules.startStalled). */
        const val START_WATCHDOG_MS = 2_500L

        /** Position polling grain (OP-06): fine enough that the seek
         *  bar flows instead of stepping. */
        const val POLL_MS = 100L

        /** Search render debounce (OP-07): keystrokes inside this
         *  window coalesce into one trailing rebuild. */
        const val SEARCH_DEBOUNCE_MS = 120L

        /** MediaStore change bursts settle for this long before one scan. */
        const val SCAN_DEBOUNCE_MS = 1_500L
    }
}
