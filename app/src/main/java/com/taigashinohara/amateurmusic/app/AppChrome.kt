package com.taigashinohara.amateurmusic.app

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.Player
import com.taigashinohara.amateurmusic.R
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.ui.Motion
import com.taigashinohara.amateurmusic.ui.Ui
import com.taigashinohara.amateurmusic.ui.WaveSource
import com.taigashinohara.amateurmusic.ui.WaveTile
import com.taigashinohara.amateurmusic.ui.WaveView

/**
 * The screen's fixed furniture: the content area (which always ends above
 * the bars), the tab bar and the mini player floating above it. Keeps all
 * three clear of the status bar and the gesture area, and moves the content
 * padding together with the mini player's arrival.
 */
class AppChrome(
    private val env: AppEnv,
    private val playback: PlaybackController,
    private val artwork: ArtworkLoader,
    private val waves: WaveSource,
    /** The mini player's tap: open the player sheet. */
    private val onOpenSheet: () -> Unit,
) {
    private val activity = env.activity
    private val state = env.state

    // System-bar insets, captured from the window-insets listener and used
    // to keep every bar (tab bar / mini player / content) clear of the
    // status bar and the gesture area.
    private var topInset = 0
    private var bottomInset = 0

    val contentFrame: FrameLayout = FrameLayout(activity).apply {
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
        )
    }
    val miniPlayer: LinearLayout = buildMiniPlayer()
    val tabBar: FrameLayout = buildTabBar()

    private var miniPlayView: ImageView? = null
    private var miniPlayShowingPlaying: Boolean? = null
    private var miniWaveView: WaveView? = null
    private var miniVisible = false

    /** The mini player's content-padding animator, so a flip mid-animation
     *  restarts from the current padding instead of jumping. */
    private var contentPadAnimator: android.animation.ValueAnimator? = null
    private var contentPadBottom = -1

    /** Until the first snapshot lands the content area shows a quiet loading
     *  state, not a blank background. */
    fun showLoading() {
        val loading = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        loading.addView(android.widget.ProgressBar(activity).apply {
            isIndeterminate = true
        })
        loading.addView(Ui.text(activity, "読み込み中", Ui.TYPE_CAPTION, Ui.MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(activity, 10), 0, 0)
        })
        contentFrame.addView(loading)
        updateTabs(pendingWaiting = false)
    }

    /** Puts [list] in the content area. Switching tabs swaps which list is
     *  attached; each keeps its own scroll position because it is never
     *  rebuilt. */
    fun showContent(list: View) {
        if (contentFrame.getChildAt(0) !== list || contentFrame.childCount != 1) {
            contentFrame.removeAllViews()
            contentFrame.addView(list)
        }
    }

    /** Edge-to-edge: the tab bar grows by the bottom inset and lifts its
     *  labels clear of the gesture area, the mini player floats above it,
     *  and the content area ends above both. */
    fun applyInsets(top: Int, bottom: Int) {
        topInset = top
        bottomInset = bottom
        tabBar.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, TAB_BAR_DP) + bottomInset,
        ).apply { gravity = Gravity.BOTTOM }
        (tabBar.getChildAt(1) as? View)?.setPadding(0, 0, 0, bottomInset)
        (miniPlayer.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.bottomMargin = Ui.dp(activity, TAB_BAR_DP + MINI_GAP_DP) + bottomInset
            miniPlayer.layoutParams = lp
        }
        applyContentPadding()
    }

    /** Two tabs; the player lives in the mini player's expanded sheet.
     *  [pendingWaiting]: files are waiting in 入れる (unknown, so false, until
     *  the first snapshot lands). */
    fun updateTabs(pendingWaiting: Boolean) {
        for (i in 0..1) {
            val tab = tabBar.findViewWithTag<LinearLayout>("tab-$i") ?: continue
            val active = i == state.tab
            val waiting = i == 1 && pendingWaiting
            val color = if (active) Ui.TEXT else Ui.MUTED
            val iconBox = tab.getChildAt(0) as FrameLayout
            (iconBox.getChildAt(0) as ImageView).setImageDrawable(Ui.icon(activity, TAB_ICONS[i], color))
            iconBox.getChildAt(1).visibility = if (waiting) View.VISIBLE else View.GONE
            (tab.getChildAt(1) as TextView).apply {
                setTextColor(color)
                typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            tab.isSelected = active
            tab.contentDescription = TAB_LABELS[i] + if (waiting) "、未確定あり" else ""
        }
    }

    /** Between renders: the mini player's button and waveform follow the player. */
    fun syncWithPlayer(player: Player, playing: Boolean) {
        val play = miniPlayView ?: return
        if (playing != miniPlayShowingPlaying) showMiniPlaying(play, playing)
        val total = player.duration
        if (total > 0) miniWaveView?.fraction = player.currentPosition.toFloat() / total
    }

    private fun showMiniPlaying(play: ImageView, playing: Boolean) {
        miniPlayShowingPlaying = playing
        Ui.showPlaying(play, playing, Ui.TEXT)
        miniWaveView?.colors(if (playing) Ui.LIVE else Ui.TEXT)
    }

    fun cancelAnimations() {
        contentPadAnimator?.cancel()
    }

    /**
     * The content area always ends above the tab bar — and above the mini
     * player while it is shown — so no content can slide underneath a bar.
     * Per-screen bottom padding is just breathing room.
     */
    /** The content's resting bottom padding for the current bar state. */
    private fun contentBottomTarget(): Int =
        Ui.dp(activity, TAB_BAR_DP) + bottomInset +
            if (miniVisible) Ui.dp(activity, MINI_HEIGHT_DP + MINI_GAP_DP) else 0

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
        if (!Motion.animationsEnabled(activity)) {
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

    /** Two tabs on the page color, set off by a hairline. */
    private fun buildTabBar(): FrameLayout {
        val container = FrameLayout(activity).apply {
            setBackgroundColor(Ui.BG)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, TAB_BAR_DP),
            ).apply { gravity = Gravity.BOTTOM }
        }
        container.addView(Ui.hairline(activity))
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        TAB_LABELS.forEachIndexed { i, label ->
            val tab = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                tag = "tab-$i"
                Motion.pressable(this, 0)
                setOnClickListener { state.tab = i; env.screen.render() }
            }
            val iconBox = FrameLayout(activity)
            iconBox.addView(ImageView(activity), FrameLayout.LayoutParams(
                Ui.dp(activity, 24), Ui.dp(activity, 24), Gravity.CENTER,
            ))
            // Files are waiting in 入れる.
            iconBox.addView(View(activity).apply {
                background = Ui.card(activity, Ui.RADIUS_PILL, Ui.TEXT)
            }, FrameLayout.LayoutParams(
                Ui.dp(activity, 8), Ui.dp(activity, 8), Gravity.TOP or Gravity.END,
            ))
            tab.addView(iconBox, LinearLayout.LayoutParams(Ui.dp(activity, 40), Ui.dp(activity, 26)))
            tab.addView(Ui.text(activity, label, Ui.TYPE_MICRO, Ui.MUTED), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            bar.addView(tab)
        }
        container.addView(bar)
        return container
    }

    /**
     * Mini player: the bar just above the tab bar — song tile, title over its
     * waveform, play/pause; tap opens the player sheet. Shown while something
     * is loaded, except while the sheet is open or the shelf's 続きから card
     * is saying the same thing.
     */
    private fun buildMiniPlayer(): LinearLayout {
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.card(activity, Ui.RADIUS_TILE, Ui.SURFACE)
            setPadding(
                Ui.dp(activity, 8), Ui.dp(activity, 8),
                Ui.dp(activity, 6), Ui.dp(activity, 8),
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, MINI_HEIGHT_DP),
            ).apply {
                gravity = Gravity.BOTTOM
                leftMargin = Ui.dp(activity, 10)
                rightMargin = Ui.dp(activity, 10)
                // Tab bar + gap (+ the gesture inset, added by the
                // window-insets listener when it arrives).
                bottomMargin = Ui.dp(activity, TAB_BAR_DP + MINI_GAP_DP)
            }
            tag = "miniplayer"
            visibility = View.GONE
            setOnClickListener { onOpenSheet() }
        }
        // The bar itself answers the press: it is the sheet's door.
        Motion.pressable(bar, Ui.RADIUS_TILE)
        return bar
    }

    fun updateMiniPlayer(snap: LibrarySnapshot) {
        val version = state.currentVersionId?.let { snap.version(it) }
        val song = version?.let { snap.song(it.songId) }?.song
        val shouldShow = !state.sheetOpen && !state.resumeCardShown && song != null
        // Visibility flips are animated (the bar slides up from below the tab
        // bar while the content padding travels with it); a flip back
        // mid-animation reverses from the current position.
        if (shouldShow != miniVisible) {
            miniVisible = shouldShow
            val travel = Ui.dp(activity, MINI_HEIGHT_DP + MINI_GAP_DP).toFloat()
            if (Motion.animationsEnabled(activity)) {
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
        miniWaveView = null
        if (version == null || song == null) return
        miniPlayer.removeAllViews()
        val wave = waves.get(version.uri)
        if (wave == null) waves.request(version.uri)
        // The file's own jacket, when it has one, stands in for the tile.
        val jacket = artwork.bitmap(version.id)
        miniPlayer.addView(
            if (jacket != null) Ui.jacket(activity, jacket, 44)
            else WaveTile(activity).apply { bind(song.id, wave) },
            LinearLayout.LayoutParams(Ui.dp(activity, 44), Ui.dp(activity, 44)),
        )
        val texts = Ui.column(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(Ui.dp(activity, 12), 0, Ui.dp(activity, 6), 0)
        }
        texts.addView(Ui.line(activity, song.title, Ui.TYPE_LABEL, Ui.TEXT, bold = true))
        val player = playback.activePlayer()
        val total = player?.duration?.takeIf { it > 0 } ?: version.durationMs
        val position = player?.takeIf { it.mediaItemCount > 0 }?.currentPosition
            ?: snap.resume?.takeIf { it.songId == version.songId }?.positionMs ?: 0L
        val waveView = WaveView(activity, barDp = 2, gapDp = 2).apply {
            this.wave = wave
            fraction = if (total > 0) position.toFloat() / total else 0f
        }
        miniWaveView = waveView
        texts.addView(waveView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, 18),
        ).apply { topMargin = Ui.dp(activity, 2) })
        miniPlayer.addView(texts)
        val play = Ui.iconButton(activity, R.drawable.ic_play, "再生", iconDp = 26) {
            playback.togglePlayPause()
        }.apply { tag = "miniplaybtn" }
        showMiniPlaying(play, player?.isPlaying == true)
        miniPlayView = play
        miniPlayer.addView(play)
    }

    companion object {
        // Bar geometry shared by the tab bar, the mini player and the
        // content insets, so the three can never drift into overlap.
        const val TAB_BAR_DP = 64
        const val MINI_HEIGHT_DP = 60
        const val MINI_GAP_DP = 8

        private val TAB_LABELS = listOf("棚", "入れる")
        private val TAB_ICONS = listOf(R.drawable.ic_shelf, R.drawable.ic_inbox)
    }
}
