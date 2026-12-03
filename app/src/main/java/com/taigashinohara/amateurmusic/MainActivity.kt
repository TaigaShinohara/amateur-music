package com.taigashinohara.amateurmusic

import android.Manifest
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.taigashinohara.amateurmusic.data.EmbeddedArtwork
import com.taigashinohara.amateurmusic.data.Library
import com.taigashinohara.amateurmusic.data.LibraryStore
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.MediaStoreScanner
import com.taigashinohara.amateurmusic.data.PendingItem
import com.taigashinohara.amateurmusic.data.SampleData
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.playback.FallbackState
import com.taigashinohara.amateurmusic.playback.Lrc
import com.taigashinohara.amateurmusic.playback.PlaybackGate
import com.taigashinohara.amateurmusic.playback.PlaybackRules
import com.taigashinohara.amateurmusic.playback.PlaybackService
import com.taigashinohara.amateurmusic.playback.QueueState
import com.taigashinohara.amateurmusic.playback.SleepTimer
import com.taigashinohara.amateurmusic.ui.HistoryEntryView
import com.taigashinohara.amateurmusic.ui.QueueEntryView
import com.taigashinohara.amateurmusic.ui.ScreenCallbacks
import com.taigashinohara.amateurmusic.ui.Screens
import com.taigashinohara.amateurmusic.ui.ShelfFilter
import com.taigashinohara.amateurmusic.ui.ShelfQuery
import com.taigashinohara.amateurmusic.ui.ShelfSort
import com.taigashinohara.amateurmusic.ui.Ui
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

class MainActivity : ComponentActivity(), ScreenCallbacks {

    private val io = Executors.newSingleThreadExecutor()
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
    private var sleepMinutes: Int? = null
    private var lastResumeSaveMs = 0L

    // v0.9.0 (baseline check): search / sort / queue / transport state.
    private var searchOpen = false
    private var searchQuery = ""
    private var sort = ShelfSort.NEWEST
    private var playbackSpeed = 1.0f
    /** The play queue as an explicit model (QueueState), mirrored to the
     *  player with primitive ops and persisted for restart restore. */
    private val queue = QueueState()
    private var queueRestored = false
    /** Embedded jacket bitmaps by version id (#35), extracted on the io
     *  thread; the color tile stays until one lands. */
    private val artworkBitmaps = mutableMapOf<String, android.graphics.Bitmap>()
    private val artworkAttempted = mutableSetOf<String>()
    /** Last highlighted LRC line, so the polling loop re-renders the
     *  sheet only when the sung line actually changes (#36). */
    private var lastLrcIndex = -2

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
    private var miniPlayView: TextView? = null
    private var miniVisible = false
    private var lastPollPlaying = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        prefs().edit().putBoolean("permissionAsked", true).apply()
        if (granted) scanAndRefresh()
        refresh()
    }

    private val mediaObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            // Downloads changed: pick new files up automatically (柱①).
            scanAndRefresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.applyTheme(this)
        library = Library(LibraryStore.create(this))
        // Rotation recreates the activity; without this the selected tab and
        // a running sleep timer silently reset (playback audit, v0.5.0).
        if (savedInstanceState != null) {
            // Clamp: pre-v0.8.0 state could carry tab=2 (old 入れる index).
            tab = savedInstanceState.getInt("tab", 0).coerceIn(0, 1)
            sheetOpen = savedInstanceState.getBoolean("sheetOpen", false)
            sheetTab = savedInstanceState.getInt("sheetTab", 0).coerceIn(0, 2)
            val mins = savedInstanceState.getInt("sleepMinutes", -1)
            sleepMinutes = if (mins > 0) mins else null
            sleepMinutes?.let { m ->
                // Re-arm for the full length from now: the pre-rotation
                // elapsed time is not tracked.
                val delay = SleepTimer.deadlineMs(System.currentTimeMillis(), m) -
                    System.currentTimeMillis()
                mainHandler.postDelayed(sleepRunnable, delay)
            }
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
        // tabs and the mini player while open (Apple Music style).
        sheetFrame = FrameLayout(this).apply {
            setBackgroundColor(Ui.BG)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
            visibility = View.GONE
        }
        root.addView(sheetFrame)
        setContentView(root)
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
        outState.putBoolean("sheetOpen", sheetOpen)
        outState.putInt("sheetTab", sheetTab)
        outState.putInt("sleepMinutes", sleepMinutes ?: -1)
    }

    override fun onDestroy() {
        saveResumeNow()
        // Stop the 500ms polling loop and any pending sleep-timer callback
        // with this instance: before this fix, every rotation left another
        // loop running forever against a detached view hierarchy.
        destroyed = true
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
        io.shutdown()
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
    private fun applyContentPadding() {
        val bottom = Ui.dp(this, TAB_BAR_DP) + bottomInset +
            if (miniVisible) Ui.dp(this, MINI_HEIGHT_DP + MINI_GAP_DP) else 0
        contentFrame.setPadding(0, topInset, 0, bottom)
    }

    /** Dialog buttons in the app palette: red confirm, gray cancel.
     *  DR-02: the confirm label uses the deeper text-red for contrast. */
    private fun android.app.AlertDialog.styleDialogButtons() {
        getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.apply {
            setTextColor(Ui.ACCENT_TEXT)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(Ui.MUTED)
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
            tv.tag = "tab-$i"
            bar.addView(tv)
        }
        container.addView(bar)
        return container
    }

    fun refresh() {
        io.execute {
            val snap = library.snapshot()
            mainHandler.post {
                snapshot = snap
                if (currentVersionId == null) {
                    currentVersionId = snap.resume?.versionId
                }
                render()
            }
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
        return bar
    }

    private fun updateMiniPlayer(snap: LibrarySnapshot) {
        val version = currentVersionId?.let { snap.version(it) }
        val song = version?.let { snap.song(it.songId) }?.song
        miniVisible = !sheetOpen && song != null
        miniPlayer.visibility = if (miniVisible) View.VISIBLE else View.GONE
        applyContentPadding()
        miniPlayView = null
        if (song == null) return
        miniPlayer.removeAllViews()
        // #35: the embedded jacket replaces the color tile here too,
        // once extraction has landed it in the cache.
        val miniBitmap = version?.let { artworkBitmaps[it.id] }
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
        val play = Ui.text(
            this, if (activePlayer()?.isPlaying == true) "❚❚" else "▶", 22f, Ui.TEXT, bold = true,
        ).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                Ui.dp(this@MainActivity, 52), ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setOnClickListener { onTogglePlayPause() }
        }
        miniPlayView = play
        miniPlayer.addView(play)
    }

    private fun render() {
        val snap = snapshot ?: return
        // While the user is typing in the search field, the rebuild must
        // hand focus back to its replacement (see Screens.shelf).
        val searchHadFocus = searchOpen &&
            contentFrame.findFocus()?.tag == "searchfield"
        contentFrame.removeAllViews()
        val view = when (tab) {
            0 -> Screens.shelf(
                this, snap, filter,
                permissionAsked = prefs().getBoolean("permissionAsked", false),
                hasPermission = hasAudioPermission(),
                // R1: resume card and mini player would show the same
                // song twice on one screen once it is the loaded one.
                // While searching, the card also steps aside: the query
                // is the screen's one subject then.
                hideResumeCard = searchQuery.isNotBlank() ||
                    (snap.resume != null && snap.resume.songId == loadedSongId),
                searchOpen = searchOpen,
                searchQuery = searchQuery,
                searchFocus = searchHadFocus,
                sort = sort,
                onSearchToggle = {
                    searchOpen = !searchOpen
                    if (!searchOpen) searchQuery = ""
                    render()
                },
                onSearchQuery = { q ->
                    if (q != searchQuery) {
                        searchQuery = q
                        render()
                    }
                },
                onSortTap = { showSortDialog() },
                onFilter = { filter = it; render() },
                cb = this,
            )
            else -> Screens.inbox(this, snap, this)
        }
        contentFrame.addView(view)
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
        val queueEntries = queue.ids.mapIndexed { i, versionId ->
            val v = snap.version(versionId)
            val owner = v?.let { snap.song(it.songId) }?.song
            QueueEntryView(
                versionId = versionId,
                title = owner?.title ?: v?.fileName ?: versionId,
                sub = listOf(v?.label ?: "", v?.let { Ui.formatDuration(it.durationMs) } ?: "")
                    .filter { it.isNotEmpty() }.joinToString(" ・ "),
                isCurrent = i == currentIndex,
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
        val lrcLines = song?.let { Lrc.parse(it.lyrics) }
        val lrcIndex = lrcLines?.let { Lrc.lineIndexAt(it, positionMs) } ?: -1
        val lrcIndexChanged = lrcIndex != lastLrcIndex
        lastLrcIndex = lrcIndex
        val audioManager = getSystemService(android.media.AudioManager::class.java)
        sheetFrame.addView(
            Screens.playerSheet(
                this, snap,
                currentVersionId = currentVersionId,
                isPlaying = player?.isPlaying == true,
                // v0.6.0: the resume position is only shown when it belongs
                // to the version on screen. Before, any song's player
                // inherited the resume song's position (the field screenshot
                // showed the sample song's 0:05 against a 3:53 song), which
                // made a never-started player look "loaded at 0:05".
                positionMs = positionMs,
                sheetTab = sheetTab,
                sleepLabel = SleepTimer.label(sleepMinutes),
                queueEntries = queueEntries,
                historyEntries = historyEntries,
                shuffleOn = player?.shuffleModeEnabled == true,
                repeatMode = player?.repeatMode ?: Player.REPEAT_MODE_OFF,
                speed = playbackSpeed,
                volumeMax = audioManager?.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC) ?: 0,
                volumeLevel = audioManager?.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) ?: 0,
                crossfadeOn = prefs().getBoolean("crossfade", false),
                artworkBitmap = currentVersionId?.let { artworkBitmaps[it] },
                lrcLines = lrcLines,
                lrcIndex = lrcIndex,
                cb = this,
            )
        )
        // Keep the sung LRC line in view — but only when the line
        // actually changed, so the sheet's 500ms refresh never fights
        // the user's own scrolling through the lyrics.
        if (sheetTab == 0 && lrcLines != null && lrcIndex > 0 && lrcIndexChanged) {
            scrollLyricsToLine(lrcIndex)
        }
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

    /** Opens the player sheet (mini player tap). Only meaningful while a
     *  song is loaded — the sheet has no empty state (audit I21). */
    private fun openSheet() {
        val snap = snapshot ?: return
        val hasSong = currentVersionId?.let { snap.version(it) } != null ||
            snap.resume != null
        if (!hasSong) return
        sheetOpen = true
        render()
        // No slide animation: the sheet's appearance is instant so its
        // resting state is always the whole story (the audit's staged-
        // display check for the sheet is recorded as 未確認; a frozen
        // mid-animation state under JVM screenshot tests would be worse
        // than no animation).
    }

    private fun closeSheet() {
        sheetOpen = false
        render()
    }

    // ---------- import ----------

    private fun scanAndRefresh() {
        if (!hasAudioPermission()) {
            refresh()
            return
        }
        io.execute {
            val files = MediaStoreScanner.scanDownloads(this)
            if (files.isNotEmpty()) library.importScanned(files)
            // F16: once real songs exist, the first-run samples retire.
            library.retireSamplesIfRealSongsExist()
            val snap = library.snapshot()
            mainHandler.post {
                snapshot = snap
                render()
            }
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
                is PlaybackGate.Action.Execute -> executePlaySong(action.songId)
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
            val future = MediaController.Builder(this, token).buildAsync()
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
                // #16: with nothing queued to play, bring the persisted
                // queue back (paused) so a restart keeps its context.
                restoreQueueIfNeeded()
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
        startPositionPolling()
        return p
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (sheetOpen) render()
            if (!isPlaying) saveResumeNow()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            mediaItem?.mediaId?.let { mediaId ->
                currentVersionId = mediaId
                snapshot?.version(mediaId)?.let { version ->
                    loadedSongId = version.songId
                    // History (#23): a transition into a song is a play.
                    // (The initial play is recorded in executePlaySong;
                    // Library collapses consecutive same-song entries.)
                    if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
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
            updateWidgetTitle()
            render()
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
            Toast.makeText(
                this@MainActivity,
                "このファイルは再生できませんでした",
                Toast.LENGTH_LONG,
            ).show()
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
        val snap = snapshot ?: return
        chosenVersion(snap, songId)?.let { currentVersionId = it.id }
        render()
        lastPlayRequestSongId = songId
        // Preflight on the io thread: a file deleted/moved after import
        // used to fail inside the player with nothing on screen. Check
        // the chosen version's URI is openable first, and say so when not.
        io.execute {
            val version = snapshot?.let { chosenVersion(it, songId) }
            val playable = version != null && isUriPlayable(version.uri)
            // #35: pull the jacket now (io thread) so the media item
            // built for this play already carries it into the
            // notification; the bitmap also feeds the sheet / mini tile.
            if (version != null) {
                val bmp = EmbeddedArtwork.bitmap(
                    EmbeddedArtwork.extract(this, version.id, version.uri)
                )
                if (bmp != null) {
                    mainHandler.post {
                        artworkBitmaps[version.id] = bmp
                        artworkAttempted += version.id
                    }
                }
            }
            mainHandler.post {
                // A newer tap supersedes this request.
                if (destroyed || lastPlayRequestSongId != songId) return@post
                if (!playable) {
                    Toast.makeText(
                        this@MainActivity,
                        "ファイルが見つかりませんでした（削除・移動された可能性があります）",
                        Toast.LENGTH_LONG,
                    ).show()
                    return@post
                }
                // Once the fallback owns playback, requests never go back
                // to the session funnel (no retries, no double playback).
                if (fallback.routeForPlay() == FallbackState.Route.LOCAL) {
                    startFallbackPlayback(songId, announce = false)
                } else {
                    applyGateActions(gate.requestPlay(songId))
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
    private fun executePlaySong(songId: String) {
        val snap = snapshot ?: return
        val c = activePlayer() ?: run {
            applyGateActions(gate.requestPlay(songId))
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
        c.play()
        // The queue model takes the same ids in the same order, and is
        // persisted so a restart can restore it (#16).
        queue.setAll(items.map { it.mediaId })
        persistQueue()
        val startedVersion = currentVersionId
        io.execute {
            library.setHeard(songId)
            if (startedVersion != null) {
                library.recordPlay(songId, startedVersion, System.currentTimeMillis())
            }
        }
        updateWidgetTitle(songId)
        render()
        armStartWatchdog()
    }

    /** Persists the queue model + current index for the restart
     *  restore (#16). The position itself already lives in the resume
     *  point, so the restore reuses it. */
    private fun persistQueue() {
        val index = activePlayer()?.currentMediaItemIndex ?: 0
        prefs().edit()
            .putString("queueIds", queue.serialize())
            .putInt("queueIndex", index)
            .apply()
    }

    /** Mirrors the player's timeline into the queue model (the timeline
     *  is the truth after transitions and external edits, e.g. lock
     *  screen skips), then persists it. */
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
     * Restart restore (#16): after the controller connects, if nothing
     * was asked to play and the player is empty, reload the persisted
     * queue — paused, at the saved index and (via the resume point) the
     * saved position. Runs once per activity; a play request that raced
     * the connection always wins over the restore.
     */
    private fun restoreQueueIfNeeded() {
        if (queueRestored) return
        queueRestored = true
        val c = controller ?: return
        if (c.mediaItemCount > 0) return
        val snap = snapshot ?: return
        val saved = QueueState.deserialize(prefs().getString("queueIds", null))
            .filter { snap.version(it) != null }
        if (saved.isEmpty()) return
        val index = prefs().getInt("queueIndex", 0).coerceIn(0, saved.lastIndex)
        val items = saved.mapNotNull { mediaItem(it) }
        if (items.isEmpty()) return
        val startVersionId = saved[index]
        val startPos = snap.resume?.takeIf { it.versionId == startVersionId }?.positionMs ?: 0L
        queue.setAll(saved)
        currentVersionId = startVersionId
        loadedSongId = snap.version(startVersionId)?.songId
        c.setMediaItems(items, index, startPos)
        c.setPlaybackSpeed(playbackSpeed)
        c.prepare()
        c.playWhenReady = false
        render()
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
                if (c != null) {
                    miniPlayView?.text = if (c.isPlaying) "❚❚" else "▶"
                    if (c.isPlaying != lastPollPlaying) {
                        lastPollPlaying = c.isPlaying
                        // Artwork breathes with playback: full size while
                        // playing, settled smaller when paused.
                        if (sheetOpen) {
                            val target = if (c.isPlaying) 1f else 0.86f
                            sheetFrame.findViewWithTag<View>("artwork")?.animate()
                                ?.scaleX(target)?.scaleY(target)
                                ?.setDuration(450)
                                ?.setInterpolator(android.view.animation.OvershootInterpolator(0.7f))
                                ?.start()
                        }
                    }
                }
                if (c != null && sheetOpen) {
                    val seek = sheetFrame.findViewWithTag<SeekBar>("seek")
                    val remain = sheetFrame.findViewWithTag<TextView>("remain")
                    val elapsed = sheetFrame.findViewWithTag<TextView>("elapsed")
                    val play = sheetFrame.findViewWithTag<TextView>("playbtn")
                    if (seek != null && !seek.isPressed) {
                        // The bar's max starts from the stored metadata
                        // duration, which can be 0 or stale for real files;
                        // sync it to the player's actual duration.
                        val dur = c.duration
                        if (dur > 0 && seek.max != dur.toInt()) seek.max = dur.toInt()
                        seek.progress = c.currentPosition.toInt()
                    }
                    if (remain != null) {
                        val left = (c.duration - c.currentPosition).coerceAtLeast(0)
                        remain.text = "-${Ui.formatDuration(left)}"
                    }
                    if (elapsed != null) elapsed.text = Ui.formatDuration(c.currentPosition)
                    if (play != null) play.text = if (c.isPlaying) "❚❚" else "▶"
                    val now = System.currentTimeMillis()
                    if (c.isPlaying && now - lastResumeSaveMs > 5_000) {
                        lastResumeSaveMs = now
                        saveResumeNow()
                    }
                }
                mainHandler.postDelayed(this, 500)
            }
        })
    }

    private fun saveResumeNow() {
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

    private fun mediaItem(versionId: String): MediaItem? {
        val snap = snapshot ?: return null
        val v = snap.version(versionId) ?: return null
        val song = snap.song(v.songId)?.song
        // #35: the embedded jacket rides in the metadata — this is what
        // puts a picture on the media notification and the lock screen.
        // Disk-cache bytes only here (extraction happens on the io
        // thread in requestPlaySong / ensureArtwork).
        val artwork = EmbeddedArtwork.cachedBytes(this, versionId)
        val metadata = MediaMetadata.Builder()
            .setTitle(song?.title ?: v.fileName)
            .apply {
                if (artwork != null) {
                    setArtworkData(artwork, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                }
            }
            .build()
        return MediaItem.Builder()
            .setMediaId(v.id)
            .setUri(v.uri)
            .setMediaMetadata(metadata)
            .build()
    }

    /**
     * Extracts the embedded jacket for [versionId] on the io thread
     * (once per version per activity) and re-renders when one lands, so
     * the sheet / mini player swap the color tile for the real picture.
     */
    private fun ensureArtwork(versionId: String) {
        if (artworkBitmaps.containsKey(versionId) || versionId in artworkAttempted) return
        artworkAttempted += versionId
        val version = snapshot?.version(versionId) ?: return
        io.execute {
            val bmp = EmbeddedArtwork.bitmap(
                EmbeddedArtwork.extract(this, versionId, version.uri)
            )
            if (bmp != null) {
                mainHandler.post {
                    artworkBitmaps[versionId] = bmp
                    if (!destroyed) render()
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
        val c = activePlayer()
        if (c != null && c.mediaItemCount > 0) {
            if (c.isPlaying) {
                c.pause()
                saveResumeNow()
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

    /**
     * 次に再生 / あとで再生 (#15). Placement decision (also recorded in
     * the delivery notes): the shelf row's LONG-PRESS menu. Rationale —
     * the minimal audit removed every always-visible element that was
     * not the shelf's one job (find and play); per-row buttons would
     * re-add two controls to every row, while long-press is an existing
     * pattern in this app (the resume-point save) and this action is
     * rare and deliberate by nature. Tapping a row still plays at once.
     */
    override fun onSongLongPress(songId: String) {
        val snap = snapshot ?: return
        val song = snap.song(songId)?.song ?: return
        AlertDialog.Builder(this)
            .setTitle(song.title)
            .setItems(arrayOf("次に再生", "あとで再生")) { _, which ->
                insertIntoQueue(songId, next = which == 0)
            }
            .show()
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
                val wasLoaded = loadedSongId == song.id
                if (wasLoaded) {
                    activePlayer()?.let {
                        it.stop()
                        it.clearMediaItems()
                    }
                    queue.setAll(emptyList())
                    persistQueue()
                    currentVersionId = null
                    loadedSongId = null
                    sheetOpen = false
                }
                io.execute {
                    library.deleteSong(song.id)
                    mainHandler.post { if (!destroyed) refresh() }
                }
            }
            .setNegativeButton("やめる", null)
            .show()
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
                io.execute {
                    library.discardPending(item.id)
                    mainHandler.post { if (!destroyed) refresh() }
                }
            }
            .setNegativeButton("やめる", null)
            .show()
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
            .show()
    }

    override fun onSelectVersion(versionId: String) {
        val snap = snapshot ?: return
        val target = snap.version(versionId) ?: return
        // Playback audit PB-02: the selection is recorded first, whether or
        // not anything is playing yet. Before this fix, tapping a version
        // chip before the first play (empty queue) did nothing at all —
        // the chip never even lit up, and play then started the old
        // version. The resume point now follows the selection, so the
        // next play starts this version at the carried-over position.
        val pos = activePlayer()?.currentPosition
            ?: snap.resume?.takeIf { it.songId == target.songId }?.positionMs
            ?: 0L
        // PB-07: never carry a position at/past the new version's end —
        // seeking there ends playback instantly.
        val clamped = PlaybackRules.switchPosition(pos, target.durationMs)
        currentVersionId = versionId
        io.execute { library.saveResume(target.songId, target.id, clamped) }
        val c = activePlayer()
        if (c != null && c.mediaItemCount > 0) {
            // Swap the playing item only when the queue's current item is
            // another version of the same song; otherwise the selection
            // takes effect on the next play.
            val currentSongId = c.currentMediaItem?.mediaId?.let { snap.version(it)?.songId }
            if (currentSongId == target.songId) {
                mediaItem(versionId)?.let { item ->
                    c.replaceMediaItem(c.currentMediaItemIndex, item)
                    c.seekTo(clamped)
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
        sleepMinutes = when (sleepMinutes) {
            null -> SleepTimer.OPTIONS_MINUTES[0]
            15 -> 30
            30 -> 60
            else -> null
        }
        mainHandler.removeCallbacks(sleepRunnable)
        sleepMinutes?.let { mins ->
            val delay = SleepTimer.deadlineMs(System.currentTimeMillis(), mins) - System.currentTimeMillis()
            mainHandler.postDelayed(sleepRunnable, delay)
        }
        render()
    }

    private val sleepRunnable = Runnable {
        activePlayer()?.pause()
        sleepMinutes = null
        if (sheetOpen) render()
    }

    // ---------- permission / onboarding ----------

    override fun onPermissionAllow() {
        permissionLauncher.launch(audioPermission())
    }

    override fun onPermissionLater() {
        prefs().edit().putBoolean("permissionAsked", true).apply()
        render()
    }

    /** Gear on the shelf (MOCK_v1: 取り込み置き場の許可だけ). R2-02: even
     *  after 「あとで」 or a denial, the permission flow stays reachable from
     *  inside the app — re-request while the system still allows it, and
     *  deep-link to the system settings once it no longer does. */
    override fun onPermissionSettings() {
        if (hasAudioPermission()) {
            // Minimal audit W8/R12: the gear used to open a dialog whose
            // whole content was a status sentence the user had to dismiss
            // — a state check does not need a dialog. The gear is now
            // only the re-permission / settings route; the enabled state
            // gets a transient toast, and a *stopped* state is what the
            // shelf's persistent row is for.
            Toast.makeText(this, "取り込みは有効です", Toast.LENGTH_SHORT).show()
            return
        }
        val asked = prefs().getBoolean("permissionAsked", false)
        if (!asked || shouldShowRequestPermissionRationale(audioPermission())) {
            onPermissionAllow()
        } else {
            AlertDialog.Builder(this)
                .setTitle("取り込みの設定")
                .setMessage("取り込みの許可は端末の設定から有効にできます。「設定を開く」からアプリの許可を開いてください。")
                .setPositiveButton("設定を開く") { _, _ ->
                    try {
                        startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:$packageName"),
                            )
                        )
                    } catch (_: Exception) {
                        // Settings deep link unavailable; the shelf row remains.
                    }
                }
                .setNegativeButton("やめる", null)
                .show().apply { styleDialogButtons() }
        }
    }

    // ---------- unbundle / song text (R2-01 / R2-03) ----------

    override fun onUnbundleVersion(version: SongVersion) {
        AlertDialog.Builder(this)
            .setTitle("このバージョンを外しますか")
            .setMessage("「${version.fileName}」を棚から外して「入れる」に戻します。そこで束ね直したり、新しい曲にできます。")
            .setPositiveButton("外す") { _, _ ->
                if (currentVersionId == version.id) {
                    try {
                        activePlayer()?.stop()
                        activePlayer()?.clearMediaItems()
                    } catch (_: Exception) {
                        // No live player (e.g. JVM tests): nothing to stop.
                    }
                    currentVersionId = null
                }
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
        AlertDialog.Builder(this)
            .setTitle("曲名・歌詞・プロンプトを編集")
            .setView(box)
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
        val lyrics = EditText(this).apply {
            hint = "歌詞"
            setText(item.lyrics)
            minLines = 3
        }
        val prompt = EditText(this).apply {
            hint = "プロンプト"
            setText(item.prompt)
            minLines = 2
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 16), 0, Ui.dp(this@MainActivity, 16), 0)
            addView(lyrics)
            addView(prompt)
        }
        AlertDialog.Builder(this)
            .setTitle("歌詞・プロンプトを貼る")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                io.execute {
                    library.setPendingText(item.id, lyrics.text.toString(), prompt.text.toString())
                    mainHandler.post { refresh() }
                }
            }
            .setNegativeButton("やめる", null)
            .show().apply { styleDialogButtons() }
    }

    override fun onResolvePending(item: PendingItem, targetSongId: String?) {
        io.execute {
            library.resolvePending(item.id, targetSongId)
            // Resolving a real file can be the moment the first real song
            // lands — the samples retire then too (F16).
            library.retireSamplesIfRealSongsExist()
            mainHandler.post { refresh() }
        }
    }

    // ---------- widget ----------

    private fun updateWidgetTitle(songId: String? = null) {
        val snap = snapshot ?: return
        val id = songId ?: currentVersionId?.let { snap.version(it)?.songId } ?: return
        val song = snap.song(id)?.song ?: return
        // DR-08: the widget also gets the song id (for its per-song artwork
        // color, matching the in-app tile) and a real subtitle line, so it
        // no longer shows one fixed color / fixed tagline for every song.
        val sub = listOf(song.service, Ui.formatDate(song.createdAtMs))
            .filter { it.isNotEmpty() }.joinToString(" ・ ")
        getSharedPreferences("widget", Context.MODE_PRIVATE).edit()
            .putString("nowTitle", song.title)
            .putString("nowSongId", song.id)
            .putString("nowSub", sub)
            .apply()
        PlayerWidgetProvider.refreshAll(this)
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
    }
}
