package com.taigashinohara.amateurmusic.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.PendingItem
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.data.SongWithVersions
import com.taigashinohara.amateurmusic.playback.LrcLine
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
    fun onToggleStar(songId: String)
    fun onSeekTo(positionMs: Long)
    fun onSleepTimerTap()
    fun onPermissionAllow()
    fun onPermissionLater()
    fun onPermissionSettings()
    fun onUnbundleVersion(version: SongVersion)
    fun onEditSongText(song: Song)
    fun onPastePending(item: PendingItem)
    fun onResolvePending(item: PendingItem, targetSongId: String?)

    // v0.9.0 (baseline check): queue, transport and library-exit actions.
    /** Shelf row long-press: the 次に再生／あとで再生 menu (#15). */
    fun onSongLongPress(songId: String)
    fun onToggleShuffle()
    fun onToggleRepeat()
    /** ±seconds seek buttons (#4). */
    fun onSeekBy(deltaMs: Long)
    /** Playback speed cycle button (#5). */
    fun onSpeedTap()
    /** In-sheet volume slider (#41): a STREAM_MUSIC level. */
    fun onVolumeChange(level: Int)
    /** Player sheet segment: 0 歌詞 / 1 つぎ / 2 生成情報. */
    fun onSheetTab(index: Int)
    /** Queue row ↑/↓ buttons (#14): move by [delta] (-1 / +1). */
    fun onQueueMove(index: Int, delta: Int)
    /** Queue row ✕ button (#14). */
    fun onQueueRemove(index: Int)
    /** Queue row body tap: jump & play that item immediately. */
    fun onQueueJump(index: Int)
    /** Delete the whole song from the app (#25; files stay on device). */
    fun onDeleteSong(song: Song)
    /** Discard an inbox item for good (#25; the file stays on device). */
    fun onDiscardPending(item: PendingItem)
    /** Crossfade on/off (#8); the service reads the pref live. */
    fun onCrossfadeToggle()
    /** Copy lyrics or prompt text to clipboard with brief toast. */
    fun onCopyText(label: String, text: String)
    /** Tap-to-preview play/pause on an inbox pending card. */
    fun onAuditionPending(item: PendingItem)
}

/** One queue row as the sheet renders it (#13). */
data class QueueEntryView(
    val versionId: String,
    val title: String,
    val sub: String,
    val isCurrent: Boolean,
    val queueIndex: Int = 0,
)

/** One play-history row as the sheet renders it (#23). */
data class HistoryEntryView(
    val songId: String,
    val title: String,
    val dateLabel: String,
)

enum class ShelfFilter { RECENT, STARRED, UNHEARD }

/**
 * Apple Music–style design language (v0.2.0 redesign):
 * - Accent is Apple Music red (#FA243C); no Apple logos/assets are used.
 * - Light = clean white surfaces, dark = true-black surfaces.
 * - Large bold titles, rounded-square artwork tiles, thin seek bar,
 *   big round play button, translucent tab bar with red selection.
 * Colors are theme vars resolved from the system night mode via [applyTheme].
 */
object Ui {
    // Apple Music red — the single accent for the whole app.
    const val ACCENT = 0xFFFA243C.toInt()

    // Design vocabulary (docs/UI_CATALOG.md is the canonical catalog):
    // type scale — Display 30 / Title 22 / Headline 18 / Body 16 / Sub 15 /
    // Label 14 / Caption 13 / Micro 12. Glyph icons (gear, star, transport)
    // are icon sizes, not type steps.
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

    var BG = 0xFFFFFFFF.toInt()
    var CARD = 0xFFFFFFFF.toInt()
    var SURFACE = 0xFFF2F2F7.toInt() // grouped card / chip track
    var TEXT = 0xFF000000.toInt()
    // DR-02: light MUTED darkened one step so small gray text meets the
    // 4.5:1 readability bar (#76767C on white ≈ 4.5:1; was #8A8A8E ≈ 3.4:1).
    var MUTED = 0xFF76767C.toInt()
    // Small red *text* (labels, badges, links): a deeper shade of the same
    // red so 12-13sp text also clears 4.5:1. Filled surfaces and glyph
    // icons keep the brighter ACCENT.
    var ACCENT_TEXT = 0xFFD70015.toInt()
    var ACCENT_BG = 0xFFFDECEF.toInt() // pale red tint
    var CHIP = 0xFFF2F2F7.toInt()
    var HAIRLINE = 0xFFE5E5EA.toInt()
    // DR-06: raised from 90% to ~97% opacity — text scrolling under the bar
    // no longer shows through as a ghost (dark side raised the same way).
    var TAB_BAR_BG = 0xF7FFFFFF.toInt() // near-opaque white (blur-like)
    var SCRUB = 0xFF636366.toInt() // seek fill: strong gray, Apple Music scrubber
    // DR-07: seek *track* color, derived from SCRUB mixed toward BG so it
    // stays visible on the tinted ambient background (HAIRLINE washes out).
    var TRACK = 0xFFC2C2C6.toInt()
    var GRABBER = 0xFFC7C7CC.toInt() // Now Playing sheet grabber pill
    var MINI_BG = 0xF7F2F2F7.toInt() // mini player surface (near-opaque, blur-like)

    private var dark = false

    fun applyTheme(c: Context) {
        dark = (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        if (dark) {
            BG = 0xFF000000.toInt()
            CARD = 0xFF000000.toInt()
            SURFACE = 0xFF1C1C1E.toInt()
            TEXT = 0xFFFFFFFF.toInt()
            MUTED = 0xFF98989F.toInt() // ≈7.4:1 on black — already compliant
            ACCENT_TEXT = ACCENT // ≈5.8:1 on black — compliant as-is
            ACCENT_BG = 0xFF3D1A1E.toInt()
            CHIP = 0xFF1C1C1E.toInt()
            HAIRLINE = 0xFF38383A.toInt()
            TAB_BAR_BG = 0xF7000000.toInt()
            SCRUB = 0xFFAEAEB2.toInt()
            GRABBER = 0xFF48484A.toInt()
            MINI_BG = 0xF71C1C1E.toInt()
        } else {
            BG = 0xFFFFFFFF.toInt()
            CARD = 0xFFFFFFFF.toInt()
            SURFACE = 0xFFF2F2F7.toInt()
            TEXT = 0xFF000000.toInt()
            MUTED = 0xFF76767C.toInt()
            ACCENT_TEXT = 0xFFD70015.toInt()
            ACCENT_BG = 0xFFFDECEF.toInt()
            CHIP = 0xFFF2F2F7.toInt()
            HAIRLINE = 0xFFE5E5EA.toInt()
            TAB_BAR_BG = 0xF7FFFFFF.toInt()
            SCRUB = 0xFF636366.toInt()
            GRABBER = 0xFFC7C7CC.toInt()
            MINI_BG = 0xF7F2F2F7.toInt()
        }
        // DR-07: track = SCRUB at ~35% strength over BG, visible on both
        // plain BG and the tinted ambient gradient.
        // v0.6.0: in dark mode mixing toward the (black) BG crushed the
        // track to #3D3D3F — on the dark ambient gradient of the field
        // screenshot the scrubber was a lone white dash with no visible
        // track. Dark mixes toward black only slightly, keeping a clear
        // mid-gray line on the tint.
        TRACK = if (dark) mix(SCRUB, Color.BLACK, 0.30f) else mix(SCRUB, BG, 0.65f)
    }

    fun isDark(): Boolean = dark

    fun dp(c: Context, v: Int): Int = (v * c.resources.displayMetrics.density).toInt()

    fun card(c: Context, radiusDp: Int = 16, color: Int = CARD): GradientDrawable =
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

    /** Pill chip: selected = filled Apple red, unselected = light gray track. */
    fun chip(c: Context, label: String, selected: Boolean, onClick: () -> Unit): TextView =
        text(c, label, 14f, if (selected) Color.WHITE else TEXT, bold = true).apply {
            background = card(c, RADIUS_PILL, if (selected) ACCENT else CHIP)
            setPadding(dp(c, 16), dp(c, 8), dp(c, 16), dp(c, 8))
            // DR-03: visual height stays compact, the touch target is 48dp.
            minimumHeight = dp(c, 48)
            gravity = Gravity.CENTER
            // OP-04/OP-05: a chip answers its press (ripple in its own
            // pill silhouette) and its selection lands with a tick.
            Motion.pressable(this, RADIUS_PILL, onAccent = selected)
            setOnClickListener { v ->
                Motion.haptic(v, Motion.Haptic.TICK)
                onClick()
            }
        }

    /**
     * Artwork palette (v0.4.0): the app has no jacket photos, so tiles stay
     * color fields — but desaturated, calm tones (UX review R2 note: the old
     * 8-color rainbow palette was noisy). The screen stays quiet; the red
     * accent remains the only loud color.
     */
    private val ARTWORK_PALETTE = intArrayOf(
        0xFFB45A63.toInt(), // dusty rose
        0xFF7D6396.toInt(), // muted plum
        0xFF5B7DA3.toInt(), // slate blue
        0xFF63917A.toInt(), // sage
        0xFFB07E46.toInt(), // ochre
        0xFF5E8C8A.toInt(), // steel teal
        0xFFAE6248.toInt(), // terracotta
        0xFF76708C.toInt(), // lavender gray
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
        return ARTWORK_PALETTE[(h and Int.MAX_VALUE) % ARTWORK_PALETTE.size]
    }

    /** Blend [color] toward [target] by [t] (0 = color, 1 = target). */
    fun mix(color: Int, target: Int, t: Float): Int {
        fun ch(shift: Int): Int {
            val a = (color shr shift) and 0xFF
            val b = (target shr shift) and 0xFF
            return (a + (b - a) * t).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** The artwork tile's surface: subtle top-left light gradient over the
     *  song's calm base color, so the tile reads as a surface, not a sticker. */
    fun artworkBackground(c: Context, seed: String, radiusDp: Int = RADIUS_TILE): GradientDrawable {
        val base = artworkBaseColor(seed)
        return GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(mix(base, Color.WHITE, 0.20f), base, mix(base, Color.BLACK, 0.13f)),
        ).apply { cornerRadius = dp(c, radiusDp).toFloat() }
    }

    /** Rounded-square artwork tile (see [artworkBackground]). */
    fun artwork(c: Context, seed: String, sizeDp: Int, radiusDp: Int = RADIUS_TILE): TextView =
        text(c, "♪", (sizeDp * 0.45f), Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            background = artworkBackground(c, seed, radiusDp)
            layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp))
        }

    // The v0.4.0 ambient gradient (artwork color washed over the player
    // background) was removed in v0.8.0: minimal audit D2 judged it pure
    // decoration, and the expanded player sheet uses the plain BG.

    /** Filled red pill button (primary action). */
    fun primaryButton(c: Context, label: String, onClick: () -> Unit): Button =
        Button(c).apply {
            text = label
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            background = card(c, RADIUS_PILL, ACCENT)
            setPadding(dp(c, 18), dp(c, 6), dp(c, 18), dp(c, 6))
            minimumHeight = dp(c, 48) // DR-03 touch target
            // OP-04: the custom background had cost the button its
            // platform press state; the shared foreground ripple
            // restores the answer (light ripple on the red fill).
            Motion.pressable(this, RADIUS_PILL, onAccent = true)
            setOnClickListener { onClick() }
        }

    /** Pill button (secondary action) with distinct surface & subtle border
     *  so it reads clearly on both plain BG and grouped SURFACE cards. */
    fun secondaryButton(c: Context, label: String, onClick: () -> Unit): Button =
        Button(c).apply {
            text = label
            textSize = 15f
            setTextColor(TEXT)
            setTypeface(typeface, Typeface.BOLD)
            val fill = if (dark) 0xFF2C2C2E.toInt() else 0xFFE5E5EA.toInt()
            val stroke = if (dark) 0xFF48484A.toInt() else 0xFFD1D1D6.toInt()
            background = GradientDrawable().apply {
                setColor(fill)
                setStroke(dp(c, 1).coerceAtLeast(1), stroke)
                cornerRadius = dp(c, RADIUS_PILL).toFloat()
            }
            setPadding(dp(c, 18), dp(c, 6), dp(c, 18), dp(c, 6))
            minimumHeight = dp(c, 48) // DR-03 touch target
            Motion.pressable(this, RADIUS_PILL)
            setOnClickListener { onClick() }
        }

    fun column(c: Context): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }

    fun scroll(c: Context, child: View): ScrollView = ScrollView(c).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
        )
        addView(child)
    }

    fun formatDuration(ms: Long): String {
        val s = (ms / 1000).toInt()
        return "%d:%02d".format(s / 60, s % 60)
    }

    /** Playback speed label (#5): "1.0" / "0.75" / "1.25" — whole speeds
     *  keep their ".0" so the cycle reads as one family of values. */
    fun formatSpeed(speed: Float): String =
        if (speed == speed.toInt().toFloat()) "${speed.toInt()}.0" else speed.toString()

    fun formatDate(ms: Long): String =
        SimpleDateFormat("yyyy/MM/dd", Locale.JAPAN).format(Date(ms))

    fun firstLyricLine(song: com.taigashinohara.amateurmusic.data.Song): String =
        song.lyrics.lineSequence().firstOrNull { it.isNotBlank() } ?: ""
}

/**
 * Shuffle icon (two crossing arrows), drawn with paths like the skip
 * icons so it renders identically everywhere (v0.9.0, #6).
 */
class ShuffleDrawable(private val color: Int) : Drawable() {
    override fun draw(canvas: Canvas) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = this@ShuffleDrawable.color
            style = Paint.Style.STROKE
            strokeWidth = bounds.width() * 0.085f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val left = b.left + w * 0.06f
        val right = b.right - w * 0.06f
        val topY = b.top + h * 0.30f
        val botY = b.bottom - h * 0.30f
        // Two strands crossing in the middle: low->high and high->low.
        val lowToHigh = Path().apply {
            moveTo(left, botY)
            cubicTo(
                b.left + w * 0.38f, botY,
                b.left + w * 0.62f, topY,
                right - w * 0.10f, topY,
            )
        }
        canvas.drawPath(lowToHigh, paint)
        val highToLow = Path().apply {
            moveTo(left, topY)
            cubicTo(
                b.left + w * 0.38f, topY,
                b.left + w * 0.62f, botY,
                right - w * 0.10f, botY,
            )
        }
        canvas.drawPath(highToLow, paint)
        // Arrowheads at both right ends, pointing right.
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = this@ShuffleDrawable.color
            style = Paint.Style.FILL
        }
        fun arrowhead(cx: Float, cy: Float) {
            val s = w * 0.13f
            val p = Path().apply {
                moveTo(cx - s * 0.4f, cy - s)
                lineTo(cx + s, cy)
                lineTo(cx - s * 0.4f, cy + s)
                close()
            }
            canvas.drawPath(p, fill)
        }
        arrowhead(right - w * 0.02f, topY)
        arrowhead(right - w * 0.02f, botY)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Repeat icon (two arcs chasing each other), drawn with paths like the
 * skip icons (v0.9.0, #7). Repeat-one adds a small "1" in the middle.
 */
class RepeatDrawable(private val color: Int, private val one: Boolean) : Drawable() {
    override fun draw(canvas: Canvas) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = this@RepeatDrawable.color
            style = Paint.Style.STROKE
            strokeWidth = bounds.width() * 0.085f
            strokeCap = Paint.Cap.ROUND
        }
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val oval = RectF(
            b.left + w * 0.10f, b.top + h * 0.16f,
            b.right - w * 0.10f, b.bottom - h * 0.16f,
        )
        // Top arc (left -> right over the top) and bottom arc (right ->
        // left under the bottom), each stopping short of a full half so
        // the arrowheads have somewhere to sit.
        canvas.drawArc(oval, 195f, 130f, false, paint)
        canvas.drawArc(oval, 15f, 130f, false, paint)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = this@RepeatDrawable.color
            style = Paint.Style.FILL
        }
        val s = w * 0.15f
        // Arrowhead at the top arc's right end, pointing right/down.
        val topEndX = oval.right - w * 0.02f
        val topEndY = oval.top + h * 0.10f
        canvas.drawPath(Path().apply {
            moveTo(topEndX - s, topEndY - s * 0.5f)
            lineTo(topEndX + s * 0.45f, topEndY + s * 0.28f)
            lineTo(topEndX - s * 0.28f, topEndY + s)
            close()
        }, fill)
        // Arrowhead at the bottom arc's left end, pointing left/up.
        val botEndX = oval.left + w * 0.02f
        val botEndY = oval.bottom - h * 0.10f
        canvas.drawPath(Path().apply {
            moveTo(botEndX + s, botEndY + s * 0.5f)
            lineTo(botEndX - s * 0.45f, botEndY - s * 0.28f)
            lineTo(botEndX + s * 0.28f, botEndY - s)
            close()
        }, fill)
        if (one) {
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = this@RepeatDrawable.color
                textSize = h * 0.36f
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
            }
            val cy = b.exactCenterY() - (text.descent() + text.ascent()) / 2f
            canvas.drawText("1", b.exactCenterX(), cy, text)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Skip next/previous icon (triangle + bar), drawn with paths so it renders
 * identically everywhere — the ⏮/⏭ glyphs are tofu on some fonts.
 */
class SkipDrawable(private val color: Int, private val forward: Boolean) : Drawable() {
    override fun draw(canvas: Canvas) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = this@SkipDrawable.color
            style = Paint.Style.FILL
        }
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val top = b.top + h * 0.20f
        val bottom = b.bottom - h * 0.20f
        val midY = (top + bottom) / 2f
        val barW = w * 0.13f
        val triW = w * 0.60f
        val path = Path()
        if (forward) {
            val triLeft = b.left + w * 0.06f
            path.moveTo(triLeft, top)
            path.lineTo(triLeft + triW, midY)
            path.lineTo(triLeft, bottom)
            path.close()
            canvas.drawPath(path, paint)
            val barRight = b.right - w * 0.06f
            canvas.drawRect(barRight - barW, top, barRight, bottom, paint)
        } else {
            val triRight = b.right - w * 0.06f
            path.moveTo(triRight, top)
            path.lineTo(triRight - triW, midY)
            path.lineTo(triRight, bottom)
            path.close()
            canvas.drawPath(path, paint)
            val barLeft = b.left + w * 0.06f
            canvas.drawRect(barLeft, top, barLeft + barW, bottom, paint)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Play / Pause vector icon matching [SkipDrawable]'s crisp geometric style,
 * replacing inconsistent Unicode ▶ / ❚❚ glyphs across the mini player,
 * expanded sheet, and inbox audition buttons.
 */
class PlayPauseDrawable(private val color: Int, private val playing: Boolean) : Drawable() {
    override fun draw(canvas: Canvas) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = this@PlayPauseDrawable.color
            style = Paint.Style.FILL
        }
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (playing) {
            val top = b.top + h * 0.14f
            val bottom = b.bottom - h * 0.14f
            val barW = w * 0.24f
            val r = barW * 0.25f
            val left1 = b.left + w * 0.18f
            val left2 = b.right - w * 0.18f - barW
            canvas.drawRoundRect(RectF(left1, top, left1 + barW, bottom), r, r, paint)
            canvas.drawRoundRect(RectF(left2, top, left2 + barW, bottom), r, r, paint)
        } else {
            val top = b.top + h * 0.12f
            val bottom = b.bottom - h * 0.12f
            val midY = (top + bottom) / 2f
            val left = b.left + w * 0.20f
            val right = b.right - w * 0.10f
            val path = Path().apply {
                moveTo(left, top)
                lineTo(right, midY)
                lineTo(left, bottom)
                close()
            }
            canvas.drawPath(path, paint)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Crisp magnifying glass icon for the shelf search bar. */
class SearchDrawable(private val color: Int) : Drawable() {
    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val stroke = w * 0.11f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = this@SearchDrawable.color
            style = Paint.Style.STROKE
            strokeWidth = stroke
            strokeCap = Paint.Cap.ROUND
        }
        val r = w * 0.30f
        val cx = b.left + w * 0.42f
        val cy = b.top + h * 0.42f
        canvas.drawCircle(cx, cy, r, paint)
        val offset = r * 0.72f
        canvas.drawLine(cx + offset, cy + offset, b.right - w * 0.12f, b.bottom - h * 0.12f, paint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
