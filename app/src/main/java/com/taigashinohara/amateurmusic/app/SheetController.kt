package com.taigashinohara.amateurmusic.app

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.Player
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.playback.Lrc
import com.taigashinohara.amateurmusic.playback.LrcLine
import com.taigashinohara.amateurmusic.playback.QueueOps
import com.taigashinohara.amateurmusic.playback.SleepTimer
import com.taigashinohara.amateurmusic.ui.HistoryEntryView
import com.taigashinohara.amateurmusic.ui.Motion
import com.taigashinohara.amateurmusic.ui.PlayPauseDrawable
import com.taigashinohara.amateurmusic.ui.QueueEntryView
import com.taigashinohara.amateurmusic.ui.SheetDragLayout
import com.taigashinohara.amateurmusic.ui.SheetHost
import com.taigashinohara.amateurmusic.ui.SheetList
import com.taigashinohara.amateurmusic.ui.SheetState
import com.taigashinohara.amateurmusic.ui.SpringDriver
import com.taigashinohara.amateurmusic.ui.SpringValue
import com.taigashinohara.amateurmusic.ui.Ui

/**
 * The expanded player sheet: the full-screen layer above the tabs and the
 * mini player. It owns the slide (one spring for the sheet's whole life, so
 * opening, closing and interrupting are the same motion retargeted), the
 * drag-to-dismiss host, what is drawn into [SheetList] for the loaded song,
 * and the moving parts kept in step with playback between renders (scrubber,
 * play glyph, sleep countdown, the sung lyrics line).
 */
class SheetController(
    private val env: AppEnv,
    private val playback: PlaybackController,
    private val artwork: ArtworkLoader,
    cb: com.taigashinohara.amateurmusic.ui.ScreenCallbacks,
) {
    private val activity = env.activity
    private val state = env.state
    private val sheetList = SheetList(activity, cb)

    /** The slide's driver; [sheetClosing] is true while a close animation is
     *  in flight — the logical [AppState.sheetOpen] flips only when it lands. */
    private var sheetDriver: SpringDriver? = null
    private var sheetClosing = false

    /** The scale the sheet's artwork animates FROM on the next sheet render
     *  (the previous resting scale); set when the play state flips and
     *  consumed by [render]. */
    private var artScaleFrom: Float? = null

    /** Last highlighted LRC line, so the poll updates the highlight and
     *  scrolls only when the sung line actually changes. */
    private var lastLrcIndex = -2
    private var cachedLrcKey: String? = null
    private var cachedLrcLines: List<LrcLine>? = null
    private var sheetPlayShowingPlaying: Boolean? = null

    /** The sheet is full-screen: its own content keeps clear of the status
     *  bar and the gesture area. */
    fun applyInsets(top: Int, bottom: Int) {
        frame.setPadding(0, top, 0, bottom)
    }

    /** Shows or hides the layer for the current [AppState.sheetOpen], and
     *  feeds it. When closed the sheet's views are dropped too — a hidden
     *  layer still holding the last song's sheet would be stale weight. */
    fun update(snap: LibrarySnapshot) {
        frame.visibility = if (state.sheetOpen) View.VISIBLE else View.GONE
        if (state.sheetOpen) {
            render(snap)
        } else {
            frame.removeAllViews()
            sheetList.clear()
        }
    }

    fun cancelAnimation() {
        sheetDriver?.cancel()
    }

    fun onIsPlayingChanged(isPlaying: Boolean) {
        // The artwork scale animation starts HERE, in the state-change
        // callback: render() picks the previous resting scale up and animates
        // from it (in the poll the listener's own rebuild would already have
        // replaced the artwork at its final scale).
        if (state.sheetOpen) {
            artScaleFrom = if (isPlaying) 0.86f else 1f
            env.screen.scheduleRender()
        }
    }

    /** A new song: recompute the sung line. */
    fun onTrackChanged() {
        lastLrcIndex = -2
    }

    fun setTab(index: Int) {
        state.sheetTab = index
        env.screen.render()
    }

    fun toggleCrossfade() {
        val now = !env.prefs().getBoolean("crossfade", false)
        env.prefs().edit().putBoolean("crossfade", now).apply()
        env.screen.render()
    }

    /** Between renders: the play/pause glyph, the scrubber and times, the
     *  sleep-timer countdown and the sung lyrics line follow the player. */
    fun syncWithPlayer(c: Player, playing: Boolean) {
        if (!state.sheetOpen) return
        val seek = frame.findViewWithTag<SeekBar>("seek")
        val remain = frame.findViewWithTag<TextView>("remain")
        val elapsed = frame.findViewWithTag<TextView>("elapsed")
        val play = frame.findViewWithTag<ImageView>("playbtn")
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
        if (state.sleepDeadlineMs != null || state.sleepEndOfTrack) {
            frame.findViewWithTag<TextView>("sleeptimer")?.text =
                SleepTimer.activeLabel(System.currentTimeMillis(), state.sleepDeadlineMs, state.sleepEndOfTrack)
        }
        // Live LRC synced lyrics auto-follow: when the sung line changes,
        // the two affected rows are re-bound and the list scrolls the new
        // line into view.
        if (state.sheetTab == 0) {
            val snap = state.snapshot
            val song = state.currentVersionId?.let { snap?.version(it) }?.let { snap?.song(it.songId) }?.song
            val lrcLines = song?.let { cachedLrcFor(it) }
            if (lrcLines != null) {
                val idx = Lrc.lineIndexAt(lrcLines, c.currentPosition)
                if (idx != lastLrcIndex) {
                    lastLrcIndex = idx
                    sheetList.setLrcIndex(idx)
                    if (idx >= 0) sheetList.scrollToLrc(idx)
                }
            }
        }
    }

    /** Feeds the expanded player sheet's list for the loaded song. */
    fun render(snap: LibrarySnapshot) {
        val player = playback.activePlayer()
        val positionMs = player?.currentPosition
            ?: (snap.resume?.takeIf { it.versionId == state.currentVersionId }?.positionMs ?: 0L)
        val current = state.currentVersionId?.let { snap.version(it) }
        val song = current?.let { snap.song(it.songId) }?.song
            ?: snap.resume?.let { snap.song(it.songId) }?.song
        val swv = song?.let { snap.song(it.id) }
        if (song == null || current == null || swv == null) {
            // Defensive only: the sheet opens solely while a song is loaded.
            frame.removeAllViews()
            sheetList.clear()
            return
        }
        if (sheetList.view.parent !== frame) {
            frame.removeAllViews()
            frame.addView(sheetList.view)
        }
        // Queue rows: the model order, the player's current index marked. The
        // sub line (version label + duration) tells versions of different
        // songs apart at a glance.
        val currentIndex = player?.currentMediaItemIndex ?: -1
        // With shuffle on, the player does not walk the list top to
        // bottom. 「つぎ」 shows the order the tracks will really play in
        // (the timeline's shuffle order); every row still carries its REAL
        // queue index, so jump / remove act on the right entry.
        val shuffleOn = player?.shuffleModeEnabled == true
        val playOrder: List<Int> =
            if (shuffleOn && player != null && state.queue.ids.size == player.mediaItemCount) {
                val timeline = player.currentTimeline
                QueueOps.playOrder(
                    state.queue.ids.size, timeline.getFirstWindowIndex(true),
                ) { timeline.getNextWindowIndex(it, Player.REPEAT_MODE_OFF, true) }
            } else {
                state.queue.ids.indices.toList()
            }
        val queueEntries = playOrder.map { i ->
            val versionId = state.queue.ids[i]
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
        // Timed lyrics: the current line follows the player's position.
        val lrcLines = cachedLrcFor(song)
        val lrcIndex = lrcLines?.let { Lrc.lineIndexAt(it, positionMs) } ?: -1
        val lrcIndexChanged = lrcIndex != lastLrcIndex
        lastLrcIndex = lrcIndex
        val isPlayingNow = player?.isPlaying == true
        sheetPlayShowingPlaying = isPlayingNow
        val audioManager = activity.getSystemService(android.media.AudioManager::class.java)
        // The artwork "breathes" with playback as a real transition: the
        // header (and its artwork, at the new resting scale) is rebuilt when
        // the play state flips, so the artwork starts at the PREVIOUS
        // resting scale in the same frame (before any draw) and animates
        // home — 300ms with a small overshoot (the motion budget is 400ms).
        val fromScale = artScaleFrom
        artScaleFrom = null
        sheetList.update(
            SheetState(
                song = song,
                swv = swv,
                current = current,
                isPlaying = isPlayingNow,
                positionMs = positionMs,
                sheetTab = state.sheetTab,
                sleepLabel = SleepTimer.activeLabel(
                    System.currentTimeMillis(), state.sleepDeadlineMs, state.sleepEndOfTrack,
                ),
                queueEntries = queueEntries,
                historyEntries = historyEntries,
                shuffleOn = shuffleOn,
                // Manual reordering is a list-order operation; while the
                // player plays in shuffled order it would be misleading.
                reorderEnabled = !shuffleOn,
                repeatMode = player?.repeatMode ?: Player.REPEAT_MODE_OFF,
                speed = state.playbackSpeed,
                volumeMax = audioManager?.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC) ?: 0,
                volumeLevel = audioManager?.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) ?: 0,
                crossfadeOn = env.prefs().getBoolean("crossfade", false),
                artworkBitmap = artwork.bitmap(current.id),
                lrcLines = lrcLines,
                lrcIndex = lrcIndex,
            ),
        ) {
            // The rows are in place now.
            if (fromScale != null && Motion.animationsEnabled(activity)) {
                val art = frame.findViewWithTag<View>("artwork")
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
            if (state.sheetTab == 0 && lrcLines != null && lrcIndex >= 0 && lrcIndexChanged) {
                sheetList.scrollToLrc(lrcIndex)
            }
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

    /** The sheet's slide driver: one spring for the sheet's whole
     *  life, so opening, closing and interrupting either are the same
     *  motion retargeted — never a restart (principle 5). */
    private fun sheetSpringDriver(): SpringDriver {
        sheetDriver?.let { return it }
        val driver = SpringDriver(
            SpringValue(frame.translationY),
            Motion.SPRING_SHEET_W, Motion.SPRING_SHEET_Z,
            apply = { frame.translationY = it },
            onSettled = {
                if (sheetClosing) {
                    // The close landed: only NOW does the logical state
                    // flip and the frame clear.
                    sheetClosing = false
                    state.sheetOpen = false
                    frame.translationY = 0f
                    if (!env.destroyed) env.screen.render()
                }
            },
        )
        sheetDriver = driver
        return driver
    }

    private fun sheetHeightPx(): Float =
        if (frame.height > 0) frame.height.toFloat()
        else activity.resources.displayMetrics.heightPixels.toFloat()

    /** The drag layout's view of this sheet's state. */
    private val host = object : SheetHost {
        override val isSheetOpen: Boolean get() = state.sheetOpen

        override fun onSheetDragStarted() {
            sheetClosing = false
            sheetDriver?.cancel()
        }

        override fun sheetHeightPx(): Float = this@SheetController.sheetHeightPx()

        override fun closeSheet(velocity: Float) = close(velocity)

        override fun springSheetHome(fromTranslationY: Float, velocity: Float) {
            val driver = sheetSpringDriver()
            driver.spring.value = fromTranslationY
            driver.spring.velocity = velocity
            driver.retarget(0f)
        }
    }

    /** Full-screen overlay holding the sheet's list. */
    val frame: SheetDragLayout = SheetDragLayout(activity, host).apply {
        setBackgroundColor(Ui.BG)
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
        )
        tag = "sheetframe"
        visibility = View.GONE
    }


    /** Opens the player sheet (mini player tap). Only meaningful while a
     *  song is loaded — the sheet has no empty state. */
    fun open() {
        val snap = state.snapshot ?: return
        val hasSong = state.currentVersionId?.let { snap.version(it) } != null ||
            snap.resume != null
        if (!hasSong) return
        // The sheet grows out of the mini player at the bottom of the screen:
        // a slide on an analytic spring, interruptible at any point. JVM
        // tests disable animations, which is the same instant path
        // reduced-motion takes.
        val wasClosing = sheetClosing
        sheetClosing = false
        state.sheetOpen = true
        env.screen.render()
        Motion.haptic(frame, Motion.Haptic.TICK)
        if (!Motion.animationsEnabled(activity)) {
            sheetDriver?.cancel()
            frame.translationY = 0f
            return
        }
        val driver = sheetSpringDriver()
        if (!wasClosing && !driver.isRunning) {
            // Fresh open: start below the screen and spring home. The
            // value is set before the first draw of the visible frame,
            // so the sheet is never seen at its resting place first.
            driver.spring.value = sheetHeightPx()
            driver.spring.velocity = 0f
            frame.translationY = driver.spring.value
        }
        driver.retarget(0f)
    }

    fun close(initialVelocity: Float = 0f) {
        if (!state.sheetOpen || sheetClosing) return
        Motion.haptic(frame, Motion.Haptic.TICK)
        if (!Motion.animationsEnabled(activity)) {
            state.sheetOpen = false
            frame.translationY = 0f
            env.screen.render()
            return
        }
        sheetClosing = true
        val driver = sheetSpringDriver()
        driver.spring.value = frame.translationY
        driver.spring.velocity = initialVelocity
        driver.retarget(sheetHeightPx())
    }

    // ---------- playback ----------

    private companion object {
        /** Play-history rows shown in the sheet's つぎ segment. */
        const val HISTORY_ROWS = 10
    }
}
