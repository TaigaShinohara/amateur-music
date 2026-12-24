package com.taigashinohara.amateurmusic.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.taigashinohara.amateurmusic.R
import com.taigashinohara.amateurmusic.data.PendingItem
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Callbacks from the two screens and the player sheet back to the host. */
interface ScreenCallbacks {
    fun onPlaySong(songId: String)
    fun onOpenNow()
    fun onClosePlayerSheet()
    fun onTogglePlayPause()
    fun onNextTrack()
    fun onPreviousTrack()
    fun onSelectVersion(versionId: String)
    fun onToggleStar(versionId: String)
    fun onSeekTo(positionMs: Long)
    fun onSleepTimerTap()
    fun onPermissionAllow()
    fun onPermissionLater()
    fun onPermissionSettings()
    fun onPastePending(item: PendingItem)
    fun onResolvePending(item: PendingItem, targetSongId: String?)

    // Queue, transport and library-exit actions.
    /** Shelf row long-press: the 次に再生／あとで再生 menu. */
    fun onSongLongPress(songId: String)
    fun onToggleShuffle()
    fun onToggleRepeat()
    /** ±seconds seek buttons. */
    fun onSeekBy(deltaMs: Long)
    /** Playback speed cycle button. */
    fun onSpeedTap()
    /** Player sheet segment: 0 歌詞 / 1 つぎ / 2 作った時. */
    fun onSheetTab(index: Int)
    /** Queue row ↑/↓ buttons: move by [delta] (-1 / +1). */
    fun onQueueMove(index: Int, delta: Int)
    /** Queue row ✕ button. */
    fun onQueueRemove(index: Int)
    /** Queue row body tap: jump & play that item immediately. */
    fun onQueueJump(index: Int)
    /** Copy lyrics or prompt text to clipboard with brief toast. */
    fun onCopyText(label: String, text: String)
    /** Tap-to-preview play/pause on an inbox pending card. */
    fun onAuditionPending(item: PendingItem)
    /** The sheet's 「…」: edit, share, crossfade, unbundle, delete. */
    fun onSheetMenu(song: Song, version: SongVersion)
    /** An inbox file's 「…」. */
    fun onPendingMenu(item: PendingItem)
    /** 「ほかの曲を選ぶ」: ask for a shelf song, then call [onPicked]. */
    fun onPickSong(onPicked: (songId: String) -> Unit)
}

/** One queue row as the sheet renders it. */
data class QueueEntryView(
    val versionId: String,
    val title: String,
    val sub: String,
    val isCurrent: Boolean,
    val queueIndex: Int = 0,
)

/** One play-history row as the sheet renders it. */
data class HistoryEntryView(
    val songId: String,
    val title: String,
    val dateLabel: String,
)

enum class ShelfFilter { RECENT, STARRED, UNHEARD }

/**
 * The app's design vocabulary (docs/ART_DIRECTION.md, docs/UI_CATALOG.md):
 * plain white / true-black surfaces, black-and-white controls, and one red
 * ([LIVE]) that only ever marks sound that is playing right now. Each song
 * is shown by its own waveform. Colors are theme vars resolved from the
 * system night mode via [applyTheme].
 */
object Ui {
    // Type scale — Display 30 / Title 22 / Headline 18 / Body 16 / Sub 15 /
    // Label 14 / Caption 13 / Micro 12.
    const val TYPE_DISPLAY = 30f
    const val TYPE_TITLE = 22f
    const val TYPE_HEADLINE = 18f
    const val TYPE_BODY = 16f
    const val TYPE_SUB = 15f
    const val TYPE_LABEL = 14f
    const val TYPE_CAPTION = 13f
    const val TYPE_MICRO = 12f

    // Corner radii — Card 20 / Tile 12 / Pill 999. Nothing else.
    const val RADIUS_CARD = 20
    const val RADIUS_TILE = 12
    const val RADIUS_PILL = 999

    var BG = 0
    var SURFACE = 0 // cards, chips, the selected version
    var SURFACE_STRONG = 0 // a button sitting on SURFACE; the selected segment (dark)
    var SEGMENT = 0 // the selected segment
    var TEXT = 0 // text, and the fill of every primary control
    var ON_TEXT = 0 // text and icons on a TEXT fill
    var MUTED = 0 // 4.5:1 or better on BG and on SURFACE
    var LIVE = 0 // sounding right now; never decoration, never "delete"
    var WAVE = 0 // the part of a waveform not played yet (3:1 on SURFACE)
    var HAIRLINE = 0
    var GRABBER = 0

    private var dark = false

    init {
        palette()
    }

    fun applyTheme(c: Context) {
        dark = (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        palette()
    }

    private fun palette() {
        fun pick(light: Long, night: Long): Int = (if (dark) night else light).toInt()
        BG = pick(0xFFFFFFFF, 0xFF000000)
        SURFACE = pick(0xFFF2F2F7, 0xFF1C1C1E)
        SURFACE_STRONG = pick(0xFFE5E5EA, 0xFF3A3A3C)
        SEGMENT = pick(0xFFFFFFFF, 0xFF48484A)
        TEXT = pick(0xFF000000, 0xFFFFFFFF)
        ON_TEXT = pick(0xFFFFFFFF, 0xFF000000)
        MUTED = pick(0xFF636368, 0xFFA0A0A6)
        LIVE = pick(0xFFD70015, 0xFFFF4A5E)
        WAVE = pick(0xFF8A8A8F, 0xFF8E8E93)
        HAIRLINE = pick(0xFFE5E5EA, 0xFF38383A)
        GRABBER = pick(0xFFC7C7CC, 0xFF48484A)
    }

    fun isDark(): Boolean = dark

    fun dp(c: Context, v: Int): Int = (v * c.resources.displayMetrics.density).toInt()

    fun card(c: Context, radiusDp: Int, color: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(c, radiusDp).toFloat()
        }

    fun text(c: Context, s: String, size: Float, color: Int = TEXT, bold: Boolean = false): TextView =
        TextView(c).apply {
            text = s
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setLineSpacing(0f, 1.25f)
        }

    /** One line, cut with "…" when it does not fit. */
    fun line(c: Context, s: String, size: Float, color: Int = TEXT, bold: Boolean = false): TextView =
        text(c, s, size, color, bold).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

    /** One of the app's icons (res/drawable/ic_*, a single 24-grid set). */
    fun icon(c: Context, res: Int, color: Int = TEXT): Drawable =
        c.getDrawable(res)!!.mutate().apply { setTint(color) }

    /** An icon that is a button: 48dp to touch, the icon itself [iconDp]. */
    fun iconButton(
        c: Context, res: Int, label: String, color: Int = TEXT, iconDp: Int = 24, onClick: () -> Unit,
    ): ImageView = ImageView(c).apply {
        setImageDrawable(icon(c, res, color))
        contentDescription = label
        val pad = dp(c, (48 - iconDp) / 2)
        setPadding(pad, pad, pad, pad)
        layoutParams = LinearLayout.LayoutParams(dp(c, 48), dp(c, 48))
        Motion.pressable(this, -1)
        setOnClickListener { onClick() }
    }

    /** The round play button (TEXT fill). [showPlaying] flips its icon. */
    fun playButton(c: Context, playing: Boolean, sizeDp: Int, onClick: () -> Unit): ImageView =
        ImageView(c).apply {
            background = card(c, RADIUS_PILL, TEXT)
            showPlaying(this, playing, ON_TEXT)
            val pad = dp(c, sizeDp / 4)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp))
            Motion.pressable(this, RADIUS_PILL, onFill = true)
            setOnClickListener { onClick() }
        }

    fun showPlaying(v: ImageView, playing: Boolean, color: Int) {
        v.setImageDrawable(icon(v.context, if (playing) R.drawable.ic_pause else R.drawable.ic_play, color))
        v.contentDescription = if (playing) "一時停止" else "再生"
    }

    /** Pill chip: selected = TEXT fill, unselected = SURFACE. */
    fun chip(c: Context, label: String, selected: Boolean, onClick: () -> Unit): TextView =
        text(c, label, TYPE_LABEL, if (selected) ON_TEXT else TEXT, bold = true).apply {
            background = card(c, RADIUS_PILL, if (selected) TEXT else SURFACE)
            setPadding(dp(c, 18), dp(c, 8), dp(c, 18), dp(c, 8))
            minimumHeight = dp(c, 48) // touch target
            gravity = Gravity.CENTER
            isSelected = selected
            Motion.pressable(this, RADIUS_PILL, onFill = selected)
            setOnClickListener { v ->
                Motion.haptic(v, Motion.Haptic.TICK)
                onClick()
            }
        }

    /** Song tile colors: calm, and dark enough that the white waveform on
     *  them has 4.5:1 (UiColorTest). */
    val SONG_COLORS = intArrayOf(
        0xFF85571F.toInt(), // ochre
        0xFF5B5573.toInt(), // lavender gray
        0xFF8E3F49.toInt(), // rose
        0xFF3C5F87.toInt(), // slate blue
        0xFF3F6B55.toInt(), // sage
        0xFF2F6A6B.toInt(), // teal
        0xFF8A4A30.toInt(), // terracotta
        0xFF6B4A7A.toInt(), // plum
    )

    fun artworkBaseColor(seed: String): Int {
        // Murmur3 32-bit finalizer: mixes low bits so sequential IDs
        // ("song-1", "song-2", ...) distribute across the full palette
        // instead of clustering on the same color.
        var h = seed.hashCode()
        h = h xor (h ushr 16)
        h *= 0x85ebca6b.toInt()
        h = h xor (h ushr 13)
        h *= 0xc2b2ae35.toInt()
        h = h xor (h ushr 16)
        return SONG_COLORS[(h and Int.MAX_VALUE) % SONG_COLORS.size]
    }

    /** The file's own jacket, in the tile shape. */
    fun jacket(c: Context, bitmap: Bitmap, sizeDp: Int): ImageView = ImageView(c).apply {
        setImageBitmap(bitmap)
        scaleType = ImageView.ScaleType.CENTER_CROP
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, dp(c, RADIUS_TILE).toFloat())
            }
        }
        layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp))
    }

    /** Filled pill: the one main action of its place. */
    fun primaryButton(c: Context, label: String, onClick: () -> Unit): Button =
        pill(c, label, TEXT, ON_TEXT, onFill = true, onClick)

    /** Quieter pill beside a primary one. */
    fun secondaryButton(c: Context, label: String, onClick: () -> Unit): Button =
        pill(c, label, SURFACE_STRONG, TEXT, onFill = false, onClick)

    /** Text-only button. */
    fun textButton(c: Context, label: String, onClick: () -> Unit): Button =
        pill(c, label, Color.TRANSPARENT, TEXT, onFill = false, onClick)

    private fun pill(
        c: Context, label: String, fill: Int, color: Int, onFill: Boolean, onClick: () -> Unit,
    ): Button = Button(c).apply {
        text = label
        textSize = TYPE_SUB
        isAllCaps = false
        setTextColor(color)
        setTypeface(typeface, Typeface.BOLD)
        background = card(c, RADIUS_PILL, fill)
        stateListAnimator = null // no shadow
        setPadding(dp(c, 20), dp(c, 6), dp(c, 20), dp(c, 6))
        minimumHeight = dp(c, 48) // touch target
        Motion.pressable(this, RADIUS_PILL, onFill = onFill)
        setOnClickListener { onClick() }
    }

    fun row(c: Context): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun hairline(c: Context): View = View(c).apply {
        setBackgroundColor(HAIRLINE)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (c.resources.displayMetrics.density * 0.5f).toInt().coerceAtLeast(1),
        )
    }

    fun column(c: Context): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }

    fun formatDuration(ms: Long): String {
        val s = (ms / 1000).toInt()
        return "%d:%02d".format(s / 60, s % 60)
    }

    /** Playback speed label: "1.0" / "0.75" / "1.25" — whole speeds
     *  keep their ".0" so the cycle reads as one family of values. */
    fun formatSpeed(speed: Float): String =
        if (speed == speed.toInt().toFloat()) "${speed.toInt()}.0" else speed.toString()

    fun formatDate(ms: Long): String =
        SimpleDateFormat("yyyy/MM/dd", Locale.JAPAN).format(Date(ms))

    /** "Now" for [shortDate]; tests pin it. */
    @Volatile
    var clock: () -> Long = { System.currentTimeMillis() }

    /** 12/18 this year, 2025/12/18 for any other. */
    fun shortDate(ms: Long): String {
        val year = SimpleDateFormat("yyyy", Locale.JAPAN)
        return if (year.format(Date(ms)) == year.format(Date(clock()))) {
            SimpleDateFormat("M/d", Locale.JAPAN).format(Date(ms))
        } else {
            formatDate(ms)
        }
    }
}
