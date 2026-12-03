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
import com.taigashinohara.amateurmusic.data.Library
import com.taigashinohara.amateurmusic.data.LibraryStore
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.MediaStoreScanner
import com.taigashinohara.amateurmusic.data.PendingItem
import com.taigashinohara.amateurmusic.data.SampleData
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.playback.FallbackState
import com.taigashinohara.amateurmusic.playback.PlaybackGate
import com.taigashinohara.amateurmusic.playback.PlaybackRules
import com.taigashinohara.amateurmusic.playback.PlaybackService
import com.taigashinohara.amateurmusic.playback.SleepTimer
import com.taigashinohara.amateurmusic.ui.ScreenCallbacks
import com.taigashinohara.amateurmusic.ui.Screens
import com.taigashinohara.amateurmusic.ui.ShelfFilter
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
    private var showLyrics = true
    private var currentVersionId: String? = null
    private var sleepMinutes: Int? = null
    private var lastResumeSaveMs = 0L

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
        val art = Ui.artwork(this, song.id, 42, Ui.RADIUS_TILE).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 42), Ui.dp(this@MainActivity, 42))
        }
        miniPlayer.addView(art)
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
        contentFrame.removeAllViews()
        val view = when (tab) {
            0 -> Screens.shelf(
                this, snap, filter,
                permissionAsked = prefs().getBoolean("permissionAsked", false),
                hasPermission = hasAudioPermission(),
                // R1: resume card and mini player would show the same
                // song twice on one screen once it is the loaded one.
                hideResumeCard = snap.resume != null && snap.resume.songId == loadedSongId,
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
        sheetFrame.addView(
            Screens.playerSheet(
                this, snap,
                currentVersionId = currentVersionId,
                isPlaying = activePlayer()?.isPlaying == true,
                // v0.6.0: the resume position is only shown when it belongs
                // to the version on screen. Before, any song's player
                // inherited the resume song's position (the field screenshot
                // showed the sample song's 0:05 against a 3:53 song), which
                // made a never-started player look "loaded at 0:05".
                positionMs = activePlayer()?.currentPosition
                    ?: (snap.resume?.takeIf { it.versionId == currentVersionId }?.positionMs ?: 0L),
                showLyrics = showLyrics,
                sleepLabel = SleepTimer.label(sleepMinutes),
                onToggleInfoTab = { showLyrics = it; render() },
                cb = this,
            )
        )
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
                snapshot?.version(mediaId)?.let { loadedSongId = it.songId }
            }
            updateWidgetTitle()
            render()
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
        // Playlist = shelf order, one current version per song, so the lock
        // screen "next" walks the shelf (FLOW_v1). Items and the start
        // index are built in a single pass so they can never drift apart
        // (the old code counted the index over all songs but the items
        // over only the ones that built successfully).
        val items = mutableListOf<MediaItem>()
        var startIndex = -1
        var startPos = 0L
        for (swv in snap.songs) {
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
        c.prepare()
        c.play()
        io.execute { library.setHeard(songId) }
        updateWidgetTitle(songId)
        render()
        armStartWatchdog()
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
        return MediaItem.Builder()
            .setMediaId(v.id)
            .setUri(v.uri)
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(song?.title ?: v.fileName).build()
            )
            .build()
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
        val lyrics = field("歌詞", song.lyrics, 3)
        val prompt = field("プロンプト", song.prompt, 2)
        val service = field("サービス（例：Suno）", song.service, 1)
        val model = field("モデル（例：v4）", song.model, 1)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 16), 0, Ui.dp(this@MainActivity, 16), 0)
            addView(lyrics)
            addView(prompt)
            addView(service)
            addView(model)
        }
        AlertDialog.Builder(this)
            .setTitle("歌詞・プロンプトを編集")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                io.execute {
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
