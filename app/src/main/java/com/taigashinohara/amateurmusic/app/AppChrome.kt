package com.taigashinohara.amateurmusic.app

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.Player
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.ui.Motion
import com.taigashinohara.amateurmusic.ui.PlayPauseDrawable
import com.taigashinohara.amateurmusic.ui.Ui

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

    /** Two tabs; the player lives in the mini player's expanded sheet. */
    fun updateTabs(snap: LibrarySnapshot) {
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
            tv.contentDescription = when {
                i == 1 && snap.pending.isNotEmpty() -> "入れる、未確定の曲あり"
                else -> listOf("棚", "入れる")[i]
            }
            tv.setTextColor(if (active) Ui.ACCENT else Ui.MUTED)
            tv.setTypeface(tv.typeface, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
    }

    /** Between renders: the mini player's play/pause glyph follows the player. */
    fun syncPlayGlyph(player: Player, playing: Boolean) {
        if (miniPlayView != null && playing != miniPlayShowingPlaying) {
            miniPlayShowingPlaying = playing
            miniPlayView?.setImageDrawable(PlayPauseDrawable(Ui.TEXT, playing))
            miniPlayView?.contentDescription = if (playing) "一時停止" else "再生"
        }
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

    /** Apple Music–style tab bar: translucent surface, hairline on top, red selection. */
    private fun buildTabBar(): FrameLayout {
        val container = FrameLayout(activity).apply {
            setBackgroundColor(Ui.TAB_BAR_BG)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, TAB_BAR_DP),
            ).apply { gravity = Gravity.BOTTOM }
        }
        val hairline = View(activity).apply {
            setBackgroundColor(Ui.HAIRLINE)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, 1),
            ).apply { gravity = Gravity.TOP }
        }
        container.addView(hairline)
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        listOf("棚", "入れる").forEachIndexed { i, label ->
            val tv = Ui.text(activity, label, Ui.TYPE_MICRO, Ui.MUTED, bold = false).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener { state.tab = i; env.screen.render() }
            }
            Motion.pressable(tv, 0)
            tv.tag = "tab-$i"
            bar.addView(tv)
        }
        container.addView(bar)
        return container
    }

    /**
     * Mini player: the bar floating just above the tab bar — small artwork,
     * title, play/pause; tap opens the expanded player sheet. Shown whenever
     * something is loaded, except while the sheet itself is open.
     * Plain Views have no real background blur, so the surface is a
     * near-opaque tint with a hairline edge (same as the tab bar).
     */
    private fun buildMiniPlayer(): LinearLayout {
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Ui.dp(activity, Ui.RADIUS_TILE).toFloat()
                setColor(Ui.MINI_BG)
                setStroke(1, Ui.HAIRLINE)
            }
            elevation = Ui.dp(activity, 8).toFloat()
            setPadding(
                Ui.dp(activity, 8), Ui.dp(activity, 8),
                Ui.dp(activity, 8), Ui.dp(activity, 8),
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
        val shouldShow = !state.sheetOpen && song != null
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
        if (song == null) return
        miniPlayer.removeAllViews()
        // The embedded jacket replaces the color tile here too, once
        // extraction has landed it in the cache.
        val miniBitmap = version?.let { artwork.bitmap(it.id) }
        if (miniBitmap != null) {
            miniPlayer.addView(android.widget.ImageView(activity).apply {
                setImageBitmap(miniBitmap)
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: android.graphics.Outline) {
                        outline.setRoundRect(
                            0, 0, view.width, view.height,
                            Ui.dp(activity, Ui.RADIUS_TILE).toFloat(),
                        )
                    }
                }
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(activity, 42), Ui.dp(activity, 42),
                )
            })
        } else {
            miniPlayer.addView(Ui.artwork(activity, song.id, 42, Ui.RADIUS_TILE).apply {
                layoutParams = LinearLayout.LayoutParams(Ui.dp(activity, 42), Ui.dp(activity, 42))
            })
        }
        val texts = Ui.column(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(Ui.dp(activity, 10), 0, Ui.dp(activity, 6), 0)
        }
        texts.addView(Ui.text(activity, song.title, 15f, Ui.TEXT, bold = true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val sub = listOf(song.service, Ui.formatDate(song.createdAtMs))
            .filter { it.isNotEmpty() }.joinToString(" ・ ")
        texts.addView(Ui.text(activity, sub, 12f, Ui.MUTED).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        miniPlayer.addView(texts)
        val playing = playback.activePlayer()?.isPlaying == true
        val play = ImageView(activity).apply {
            setImageDrawable(PlayPauseDrawable(Ui.TEXT, playing))
            contentDescription = if (playing) "一時停止" else "再生"
            tag = "miniplaybtn"
            layoutParams = LinearLayout.LayoutParams(
                Ui.dp(activity, 52), ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setPadding(
                Ui.dp(activity, 14), Ui.dp(activity, 10),
                Ui.dp(activity, 14), Ui.dp(activity, 10),
            )
            setOnClickListener { playback.togglePlayPause() }
        }
        Motion.pressable(play, -1)
        miniPlayView = play
        miniPlayShowingPlaying = playing
        miniPlayer.addView(play)
    }

    companion object {
        // Bar geometry shared by the tab bar, the mini player and the
        // content insets, so the three can never drift into overlap.
        const val TAB_BAR_DP = 62
        const val MINI_HEIGHT_DP = 58
        const val MINI_GAP_DP = 8
    }
}
