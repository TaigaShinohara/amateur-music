package com.taigashinohara.amateurmusic

import android.Manifest
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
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
import com.taigashinohara.amateurmusic.playback.PlaybackRules
import com.taigashinohara.amateurmusic.playback.PlaybackService
import com.taigashinohara.amateurmusic.playback.SleepTimer
import com.taigashinohara.amateurmusic.ui.ScreenCallbacks
import com.taigashinohara.amateurmusic.ui.Screens
import com.taigashinohara.amateurmusic.ui.ShelfFilter
import com.taigashinohara.amateurmusic.ui.Ui
import java.util.concurrent.Executors

class MainActivity : ComponentActivity(), ScreenCallbacks {

    private val io = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var library: Library
    private var snapshot: LibrarySnapshot? = null

    private var tab = 0 // 0 棚 / 1 いま / 2 入れる
    private var filter = ShelfFilter.RECENT
    private var showLyrics = true
    private var currentVersionId: String? = null
    private var sleepMinutes: Int? = null
    private var lastResumeSaveMs = 0L

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var connecting = false
    private var pollingStarted = false
    private var destroyed = false

    private lateinit var contentFrame: FrameLayout
    private lateinit var tabBar: FrameLayout
    private lateinit var miniPlayer: LinearLayout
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
            tab = savedInstanceState.getInt("tab", 0)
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
        setContentView(root)
        // Edge-to-edge: keep content clear of the status bar.
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            contentFrame.setPadding(0, bars.top, 0, contentFrame.paddingBottom)
            insets
        }

        io.execute {
            SampleData.seedIfEmpty(this, library)
            mainHandler.post { refresh() }
        }
        connectController()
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
        io.shutdown()
        super.onDestroy()
    }

    private fun prefs() = getSharedPreferences("amateur", Context.MODE_PRIVATE)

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
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, 62),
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
        listOf("棚", "いま", "入れる").forEachIndexed { i, label ->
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
     * above the tab bar — small artwork, title, play/pause; tap opens いま.
     * Shown whenever something is loaded, except on the いま screen itself.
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
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, 58),
            ).apply {
                gravity = Gravity.BOTTOM
                leftMargin = Ui.dp(this@MainActivity, 10)
                rightMargin = Ui.dp(this@MainActivity, 10)
                bottomMargin = Ui.dp(this@MainActivity, 70) // 62 tab bar + 8 gap
            }
            tag = "miniplayer"
            visibility = View.GONE
            setOnClickListener { tab = 1; render() }
        }
        return bar
    }

    private fun updateMiniPlayer(snap: LibrarySnapshot) {
        val version = currentVersionId?.let { snap.version(it) }
        val song = version?.let { snap.song(it.songId) }?.song
        miniVisible = tab != 1 && song != null
        miniPlayer.visibility = if (miniVisible) View.VISIBLE else View.GONE
        contentFrame.setPadding(
            0, contentFrame.paddingTop, 0,
            if (miniVisible) Ui.dp(this, 68) else 0,
        )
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
            this, if (controller?.isPlaying == true) "❚❚" else "▶", 22f, Ui.TEXT, bold = true,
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
                onFilter = { filter = it; render() },
                cb = this,
            )
            1 -> Screens.now(
                this, snap,
                currentVersionId = currentVersionId,
                isPlaying = controller?.isPlaying == true,
                positionMs = controller?.currentPosition ?: (snap.resume?.positionMs ?: 0L),
                showLyrics = showLyrics,
                sleepLabel = SleepTimer.label(sleepMinutes),
                onToggleInfoTab = { showLyrics = it; render() },
                cb = this,
            )
            else -> Screens.inbox(this, snap, this)
        }
        contentFrame.addView(view)
        val glyphs = listOf("♫", "▶", "⬇")
        for (i in 0..2) {
            val tv = tabBar.findViewWithTag<TextView>("tab-$i") ?: continue
            val active = i == tab
            val dot = if (i == 2 && snap.pending.isNotEmpty()) " ●" else ""
            // Icon larger than its label, Apple Music tab proportions.
            val label = glyphs[i] + "\n" + listOf("棚", "いま", "入れる")[i] + dot
            val span = android.text.SpannableString(label)
            span.setSpan(
                android.text.style.RelativeSizeSpan(1.7f), 0, glyphs[i].length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            tv.text = span
            tv.setTextColor(if (active) Ui.ACCENT else Ui.MUTED)
            tv.setTypeface(tv.typeface, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        updateMiniPlayer(snap)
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

    private fun connectController() {
        if (connecting || controller != null) return
        connecting = true
        try {
            connectControllerInner()
        } catch (_: Exception) {
            // No session service available (e.g. JVM tests): UI still works.
            controller = null
            connecting = false
        }
    }

    private fun connectControllerInner() {
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        controllerFuture?.addListener({
            connecting = false
            controller = try {
                controllerFuture?.get()
            } catch (_: Exception) {
                null
            }
            controller?.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (tab == 1) render()
                    if (!isPlaying) saveResumeNow()
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    mediaItem?.mediaId?.let { currentVersionId = it }
                    updateWidgetTitle()
                    if (tab == 1) render()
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
                    val c = controller ?: return
                    if (c.hasNextMediaItem()) {
                        c.seekToNextMediaItem()
                        c.prepare()
                        c.play()
                    }
                }
            })
            startPositionPolling()
            render()
        }, MoreExecutors.directExecutor())
    }

    private fun startPositionPolling() {
        if (pollingStarted) return
        pollingStarted = true
        mainHandler.post(object : Runnable {
            override fun run() {
                if (destroyed) return
                val c = controller
                if (c != null) {
                    miniPlayView?.text = if (c.isPlaying) "❚❚" else "▶"
                    if (c.isPlaying != lastPollPlaying) {
                        lastPollPlaying = c.isPlaying
                        // Artwork breathes with playback: full size while
                        // playing, settled smaller when paused.
                        if (tab == 1) {
                            val target = if (c.isPlaying) 1f else 0.86f
                            contentFrame.findViewWithTag<View>("artwork")?.animate()
                                ?.scaleX(target)?.scaleY(target)
                                ?.setDuration(450)
                                ?.setInterpolator(android.view.animation.OvershootInterpolator(0.7f))
                                ?.start()
                        }
                    }
                }
                if (c != null && tab == 1) {
                    val seek = contentFrame.findViewWithTag<SeekBar>("seek")
                    val remain = contentFrame.findViewWithTag<TextView>("remain")
                    val elapsed = contentFrame.findViewWithTag<TextView>("elapsed")
                    val play = contentFrame.findViewWithTag<TextView>("playbtn")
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
        val c = controller ?: return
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
        val snap = snapshot ?: return
        // Playlist = shelf order, one current version per song, so the lock
        // screen "next" walks the shelf (FLOW_v1).
        val items = mutableListOf<MediaItem>()
        var startIndex = 0
        var startPos = 0L
        snap.songs.forEachIndexed { index, swv ->
            val chosen = when {
                snap.resume?.songId == swv.song.id ->
                    swv.versions.firstOrNull { it.id == snap.resume.versionId } ?: swv.versions.last()
                else -> swv.versions.last()
            }
            if (swv.song.id == songId) {
                startIndex = index
                currentVersionId = chosen.id
                if (snap.resume?.songId == songId) startPos = snap.resume.positionMs
            }
            mediaItem(chosen.id)?.let { items.add(it) }
        }
        val c = controller
        if (c != null && items.isNotEmpty()) {
            c.setMediaItems(items, startIndex, startPos)
            c.prepare()
            c.play()
        }
        io.execute { library.setHeard(songId) }
        updateWidgetTitle(songId)
        tab = 1
        refresh()
    }

    override fun onOpenNow() {
        tab = 1
        render()
    }

    override fun onTogglePlayPause() {
        val c = controller
        if (c == null) {
            // Playback audit PB-08: if the session connection failed once,
            // every later play tap used to do nothing at all. Retry the
            // connection instead of failing silently.
            connectController()
            return
        }
        if (c.mediaItemCount == 0) {
            snapshot?.resume?.songId?.let { onPlaySong(it) }
            return
        }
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
        }
        render()
    }

    /** Transport buttons on いま: walk the existing shelf-order playlist —
     *  the same queue the lock-screen next/previous already uses. */
    override fun onNextTrack() {
        try {
            controller?.seekToNext()
        } catch (_: Exception) {
            // No live session (e.g. JVM tests): nothing to skip.
        }
    }

    override fun onPreviousTrack() {
        try {
            controller?.seekToPrevious()
        } catch (_: Exception) {
            // No live session (e.g. JVM tests): nothing to skip.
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
        val pos = controller?.currentPosition
            ?: snap.resume?.takeIf { it.songId == target.songId }?.positionMs
            ?: 0L
        // PB-07: never carry a position at/past the new version's end —
        // seeking there ends playback instantly.
        val clamped = PlaybackRules.switchPosition(pos, target.durationMs)
        currentVersionId = versionId
        io.execute { library.saveResume(target.songId, target.id, clamped) }
        val c = controller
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
        controller?.seekTo(positionMs)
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
        controller?.pause()
        sleepMinutes = null
        if (tab == 1) render()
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
            AlertDialog.Builder(this)
                .setTitle("取り込みの設定")
                .setMessage("ダウンロードした曲の取り込みは有効です。新しい曲は自動で棚に入ります。")
                .setPositiveButton("OK", null)
                .show().apply { styleDialogButtons() }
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
                        controller?.stop()
                        controller?.clearMediaItems()
                    } catch (_: Exception) {
                        // No live session (e.g. JVM tests): nothing to stop.
                    }
                    currentVersionId = null
                }
                io.execute {
                    library.unbundleVersion(version.id)
                    mainHandler.post {
                        tab = 2 // Show where it landed: 入れる.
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
}
