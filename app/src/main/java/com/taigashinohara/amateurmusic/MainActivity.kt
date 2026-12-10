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
import android.view.View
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
import com.taigashinohara.amateurmusic.app.AppEnv
import com.taigashinohara.amateurmusic.app.ArtworkLoader
import com.taigashinohara.amateurmusic.app.AuditionController
import com.taigashinohara.amateurmusic.app.ImportController
import com.taigashinohara.amateurmusic.app.PlaybackController
import com.taigashinohara.amateurmusic.app.PlaybackEvents
import com.taigashinohara.amateurmusic.app.QueueController
import com.taigashinohara.amateurmusic.app.SheetController
import com.taigashinohara.amateurmusic.app.SongActions
import com.taigashinohara.amateurmusic.app.styleDialogButtons
import com.taigashinohara.amateurmusic.app.ScreenHost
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
import com.taigashinohara.amateurmusic.ui.InboxList
import com.taigashinohara.amateurmusic.ui.InboxState
import com.taigashinohara.amateurmusic.ui.ScreenCallbacks
import com.taigashinohara.amateurmusic.ui.SheetList
import com.taigashinohara.amateurmusic.ui.SheetState
import com.taigashinohara.amateurmusic.ui.ShelfActions
import com.taigashinohara.amateurmusic.ui.ShelfList
import com.taigashinohara.amateurmusic.ui.ShelfState
import com.taigashinohara.amateurmusic.ui.SheetDragLayout
import com.taigashinohara.amateurmusic.ui.SheetHost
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



    // System-bar insets, captured by the window-insets listener and used
    // to keep every bar (tab bar / mini player / content) clear of the
    // status bar and the gesture area.
    private var topInset = 0
    private var bottomInset = 0

    private lateinit var contentFrame: FrameLayout
    private lateinit var tabBar: FrameLayout
    private lateinit var miniPlayer: LinearLayout
    private lateinit var sheet: SheetController
    private var miniPlayView: ImageView? = null
    private var miniPlayShowingPlaying: Boolean? = null
    private var miniVisible = false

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
        override fun onIsPlayingChanged(isPlaying: Boolean) = sheet.onIsPlayingChanged(isPlaying)

        override fun onTrackChanged() = sheet.onTrackChanged()

        override fun onPollTick(player: Player?) {
            val playing = player?.isPlaying == true
            if (player != null && miniPlayView != null && playing != miniPlayShowingPlaying) {
                miniPlayShowingPlaying = playing
                miniPlayView?.setImageDrawable(PlayPauseDrawable(Ui.TEXT, playing))
                miniPlayView?.contentDescription = if (playing) "一時停止" else "再生"
            }
            if (player != null) sheet.syncWithPlayer(player, playing)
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

    /** The mini player's content-padding animator, so a flip mid-animation
     *  restarts from the current padding instead of jumping. */
    private var contentPadAnimator: android.animation.ValueAnimator? = null
    private var contentPadBottom = -1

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
        audition = AuditionController(env) { playback.activePlayer() }
        playback = PlaybackController(env, audition, artwork, playbackEvents)
        queueCtl = QueueController(env, playback, audition)
        playback.queue = queueCtl
        sheet = SheetController(env, playback, artwork, this)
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
        root.addView(sheet.frame)
        shelfList = ShelfList(this, this, shelfActions)
        inboxList = InboxList(this, this)
        setContentView(root)
        // Until the first snapshot lands the content area shows a quiet
        // loading state, not a blank background; render() replaces it.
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
                    if (state.sheetOpen) {
                        sheet.close()
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            },
        )
        // Edge-to-edge: the tab bar grows by the bottom inset and lifts its
        // labels clear of the gesture area, the mini player floats above it,
        // and the content area ends above both (see applyContentPadding).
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
            sheet.frame.setPadding(0, bars.top, 0, bars.bottom)
            applyContentPadding()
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
        // with this instance: before this fix, every rotation left another
        // loop running forever against a detached view hierarchy.
        env.destroyed = true
        sheet.cancelAnimation()
        contentPadAnimator?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        importer.stop()
        playback.release()
        audition.release()
        io.shutdown()
        super.onDestroy()
    }

    private fun prefs() = getSharedPreferences("amateur", Context.MODE_PRIVATE)

    /**
     * The content area always ends above the tab bar — and above the mini
     * player while it is shown — so no content can slide underneath a bar.
     * Per-screen bottom padding is just breathing room.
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
     * The mini player's arrival moves the content padding with the bar over
     * BASE_MS (an instant resize made the shelf jump when a song starts); a
     * flip mid-animation restarts from the padding as it currently stands.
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
                setOnClickListener { state.tab = i; render() }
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

    /**
     * Mini player: the bar floating just above the tab bar — small artwork,
     * title, play/pause; tap opens the expanded player sheet. Shown whenever
     * something is loaded, except while the sheet itself is open.
     * Plain Views have no real background blur, so the surface is a
     * near-opaque tint with a hairline edge (same as the tab bar).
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
            setOnClickListener { sheet.open() }
        }
        // The bar itself answers the press: it is the sheet's door.
        Motion.pressable(bar, Ui.RADIUS_TILE)
        return bar
    }

    private fun updateMiniPlayer(snap: LibrarySnapshot) {
        val version = state.currentVersionId?.let { snap.version(it) }
        val song = version?.let { snap.song(it.songId) }?.song
        val shouldShow = !state.sheetOpen && song != null
        // Visibility flips are animated (the bar slides up from below the tab
        // bar while the content padding travels with it); a flip back
        // mid-animation reverses from the current position.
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
        // The embedded jacket replaces the color tile here too, once
        // extraction has landed it in the cache.
        val miniBitmap = version?.let { artwork.bitmap(it.id) }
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
        val playing = playback.activePlayer()?.isPlaying == true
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
        val snap = state.snapshot ?: return
        if (state.tab != 1 && audition.pendingId != null) {
            audition.stop()
        }
        val focusSearchNow = state.justOpenedSearch
        state.justOpenedSearch = false
        val currentSongId = state.currentVersionId?.let { snap.version(it)?.songId }
        val list = if (state.tab == 0) {
            shelfList.update(
                ShelfState(
                    snap = snap,
                    filter = state.filter,
                    permissionAsked = prefs().getBoolean("permissionAsked", false),
                    hasPermission = importer.hasAudioPermission(),
                    // Hide the 「続きから」 card while searching, while the mini
                    // player is already showing the same song, or on fresh
                    // launch before any playback has occurred.
                    hideResumeCard = state.searchQuery.isNotBlank() ||
                        (snap.resume != null && (
                            snap.resume.songId == state.loadedSongId ||
                                snap.resume.songId == currentSongId ||
                                snap.resume.positionMs <= 0L
                            )),
                    searchOpen = state.searchOpen,
                    searchQuery = state.searchQuery,
                    sort = state.sort,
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
                ),
            )
            inboxList.view
        }
        // Switching tabs swaps which list is attached; each keeps its own
        // scroll position because it is never rebuilt.
        if (contentFrame.getChildAt(0) !== list || contentFrame.childCount != 1) {
            contentFrame.removeAllViews()
            contentFrame.addView(list)
        }
        // Two tabs; the player lives in the mini player's expanded sheet.
        val glyphs = listOf("♫", "⬇")
        for (i in 0..1) {
            val tv = tabBar.findViewWithTag<TextView>("tab-$i") ?: continue
            val active = i == state.tab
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
        sheet.update(snap)
        updateMiniPlayer(snap)
    }

    override fun onPlaySong(songId: String) {
        // Play in place: the tapped song starts where the user is (shelf /
        // inbox) and the mini player appears with it; tapping the mini player
        // opens the player sheet.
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

    override fun onSeekBy(deltaMs: Long) = playback.seekBy(deltaMs)

    override fun onSpeedTap() = playback.cycleSpeed()

    override fun onVolumeChange(level: Int) = playback.setVolume(level)

    override fun onSheetTab(index: Int) = sheet.setTab(index)

    override fun onCrossfadeToggle() = sheet.toggleCrossfade()

    // --- queue editing ---------------------------------------------

    override fun onQueueMove(index: Int, delta: Int) = queueCtl.move(index, delta)

    override fun onQueueRemove(index: Int) = queueCtl.remove(index)

    override fun onQueueJump(index: Int) = queueCtl.jump(index)

    override fun onSongLongPress(songId: String) = actions.showSongMenu(songId)

    override fun onDeleteSong(song: Song) = actions.confirmDeleteSong(song)

    override fun onDiscardPending(item: PendingItem) = actions.confirmDiscardPending(item)

    override fun onSelectVersion(versionId: String) = playback.selectVersion(versionId)

    override fun onToggleStar(songId: String) = actions.toggleStar(songId)

    override fun onSeekTo(positionMs: Long) = playback.seekTo(positionMs)

    override fun onSleepTimerTap() = actions.showSleepTimerDialog()

    override fun onPermissionAllow() = importer.onPermissionAllow()

    override fun onPermissionLater() = importer.onPermissionLater()

    override fun onPermissionSettings() = importer.onPermissionSettings()

    // ---------- unbundle / song text (R2-01 / R2-03) ----------

    override fun onUnbundleVersion(version: SongVersion) = actions.confirmUnbundle(version)

    override fun onEditSongText(song: Song) = actions.editSongText(song)

    override fun onPastePending(item: PendingItem) = actions.editPendingText(item)

    override fun onResolvePending(item: PendingItem, targetSongId: String?) =
        actions.resolvePending(item, targetSongId)

    override fun onCopyText(label: String, text: String) = actions.copyText(label, text)

    override fun onAuditionPending(item: PendingItem) = audition.toggle(item)

    companion object {
        /** Log tag for connection diagnostics: every connection failure lands
         *  here with its full exception. */
        const val TAG = "AmateurPlayback"

        /** Play-history rows shown in the sheet's つぎ segment. */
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

        /** Position polling grain: fine enough that the seek bar flows
         *  instead of stepping. */
        const val POLL_MS = 100L

        /** Search render debounce: keystrokes inside this window coalesce into
         *  one trailing rebuild. */
        const val SEARCH_DEBOUNCE_MS = 120L

    }
}
