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

    /** Rounded-square artwork tile: subtle top-left light gradient over the
     *  song's calm base color, so the tile reads as a surface, not a sticker. */
    fun artwork(c: Context, seed: String, sizeDp: Int, radiusDp: Int = RADIUS_TILE): TextView {
        val base = artworkBaseColor(seed)
        val grad = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(mix(base, Color.WHITE, 0.20f), base, mix(base, Color.BLACK, 0.13f)),
        ).apply { cornerRadius = dp(c, radiusDp).toFloat() }
        return text(c, "♪", (sizeDp * 0.45f), Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            background = grad
            layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp))
        }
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

object Screens {

    // ---------- 棚 ----------
    fun shelf(
        c: Context,
        snap: LibrarySnapshot,
        filter: ShelfFilter,
        permissionAsked: Boolean,
        hasPermission: Boolean,
        hideResumeCard: Boolean = false,
        // v0.9.0: search (#19) and sort (#20). The visible list — and the
        // play queue — both come from ShelfQuery with these values.
        searchOpen: Boolean = false,
        searchQuery: String = "",
        searchFocus: Boolean = false,
        /** OP-07: cursor position to restore in the rebuilt field
         *  (-1 = end of text, the pre-fix behavior). */
        searchSelection: Int = -1,
        sort: ShelfSort = ShelfSort.NEWEST,
        onSearchToggle: () -> Unit = {},
        onSearchQuery: (String) -> Unit = {},
        onSortTap: () -> Unit = {},
        onFilter: (ShelfFilter) -> Unit,
        cb: ScreenCallbacks,
    ): View {
        Ui.applyTheme(c)
        val col = Ui.column(c).apply {
            setBackgroundColor(Ui.BG)
            // Bottom clearance for the bars comes from the host's content
            // insets (v0.6.0); this padding is only breathing room.
            setPadding(Ui.dp(c, 20), Ui.dp(c, 20), Ui.dp(c, 20), Ui.dp(c, 24))
        }
        // Large title, Apple Music "Library" style, with the settings gear
        // MOCK_v1 promised (取り込み置き場の許可だけ) at the top right.
        // The gear gets its own right-aligned row ABOVE the title (the iOS
        // nav-row + large-title pattern): side by side, the gear's 48dp
        // target (DR-03) stole enough width that even 30sp wrapped.
        val gearRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        gearRow.addView(Ui.text(c, "⚙", 24f, Ui.MUTED).apply {
            gravity = Gravity.CENTER
            // DR-03: a full 48dp square touch target for the gear.
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 48), Ui.dp(c, 48))
            Motion.pressable(this, -1)
            setOnClickListener { cb.onPermissionSettings() }
        })
        col.addView(gearRow)
        // DR-01: 30sp (TYPE_DISPLAY) at full content width — at 34sp the
        // app name wrapped mid-word (「アマチュアミュー／ジック」); one
        // line is guaranteed here, and the collapse animation below is
        // designed around that single line.
        val titleTv = Ui.text(c, "アマチュアミュージック", Ui.TYPE_DISPLAY, Ui.TEXT, bold = true)
        col.addView(titleTv)
        // Minimal audit I14/R6: the subtitle 「自分の生成曲の棚」 only
        // restated the app name's definition under the title (the user
        // approved its removal together with the CONCEPT_v2 subtitle
        // mandate, v0.8.0). The title stands alone now.

        if (!permissionAsked) {
            val card = Ui.column(c).apply {
                background = Ui.card(c, Ui.RADIUS_CARD, Ui.SURFACE)
                setPadding(Ui.dp(c, 18), Ui.dp(c, 16), Ui.dp(c, 18), Ui.dp(c, 16))
            }
            // Minimal audit W1/W2/R8: the old description line only
            // restated the heading and the 「あとで」 button. The "1回だけ"
            // fact moves into the heading; the card is heading + 2 buttons.
            card.addView(Ui.text(c, "ダウンロードした曲を、自動で棚に入れます（許可は1回だけ）", 16f, Ui.TEXT, bold = true))
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, Ui.dp(c, 12), 0, 0)
            }
            row.addView(Ui.primaryButton(c, "許可する") { cb.onPermissionAllow() })
            row.addView(
                Ui.secondaryButton(c, "あとで") { cb.onPermissionLater() },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = Ui.dp(c, 8) },
            )
            card.addView(row)
            col.addView(card, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 18) })
        }

        if (permissionAsked && !hasPermission) {
            // R2-02: 「あとで」/拒否のあとも入口を閉じない。小さな再許可の行を
            // 棚に残し続ける（カード文言「あとからでもできます」を実態に合わせる）。
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = Ui.card(c, Ui.RADIUS_CARD, Ui.SURFACE)
                setPadding(Ui.dp(c, 18), Ui.dp(c, 12), Ui.dp(c, 18), Ui.dp(c, 12))
            }
            row.addView(Ui.text(c, "取り込みは止まっています", 15f, Ui.TEXT, bold = true).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(Ui.primaryButton(c, "許可する") { cb.onPermissionAllow() })
            col.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 18) })
        }

        // 続き (resume) — big grouped card; the whole card is the tap
        // target. Minimal audit R1: while the resume song is the one
        // loaded in the player (the mini player is showing it), the card
        // would say the same thing a second time on the same screen, so
        // the host hides it (hideResumeCard) and the song simply stays
        // in the list below.
        val resume = if (hideResumeCard) null else snap.resume
        val resumeSong = resume?.let { snap.song(it.songId) }
        if (resume != null && resumeSong != null) {
            val v = resumeSong.versions.firstOrNull { it.id == resume.versionId } ?: resumeSong.versions.firstOrNull()
            val card = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = Ui.card(c, Ui.RADIUS_CARD, Ui.SURFACE)
                setPadding(Ui.dp(c, 16), Ui.dp(c, 16), Ui.dp(c, 16), Ui.dp(c, 16))
                // OP-04: the whole card is a play button — it answers
                // the press like one.
                Motion.pressable(this, Ui.RADIUS_CARD)
                setOnClickListener { cb.onPlaySong(resumeSong.song.id) }
            }
            card.addView(Ui.artwork(c, resumeSong.song.id, 64, Ui.RADIUS_TILE))
            val texts = Ui.column(c).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setPadding(Ui.dp(c, 14), 0, Ui.dp(c, 10), 0)
            }
            texts.addView(Ui.text(c, if (resume.positionMs > 0) "続きから" else "続き", 13f, Ui.ACCENT_TEXT, bold = true))
            texts.addView(Ui.text(c, resumeSong.song.title, Ui.TYPE_HEADLINE, Ui.TEXT, bold = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            val meta = listOf(
                Ui.formatDate(resumeSong.song.createdAtMs),
                v?.let { Ui.formatDuration(it.durationMs) } ?: "",
                Ui.firstLyricLine(resumeSong.song),
            ).filter { it.isNotEmpty() }.joinToString(" ・ ")
            texts.addView(Ui.text(c, meta, 13f, Ui.MUTED).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            card.addView(texts)
            // Minimal audit O3/R7: the round ▶ button inside the card
            // duplicated the whole-card tap (and the shelf rows have no
            // such button). Removed — the card tap is the one action.
            col.addView(card, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 20) })
        }

        // Filters: exactly three (CONCEPT_v2 fixes the chip set). The
        // search toggle (#19) was first placed at this row's end, but
        // four chips do not fit one line at phone width — the golden
        // showed the search chip clipped at the screen edge. It lives
        // in the sort row below instead (left end), in that row's quiet
        // text-button style; the field itself only exists while open.
        val chips = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(c, 20), 0, Ui.dp(c, 10))
        }
        val chipGap = Ui.dp(c, 8)
        fun chipParams(withEndGap: Boolean) = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { if (withEndGap) marginEnd = chipGap }
        chips.addView(
            Ui.chip(c, "すべて", filter == ShelfFilter.RECENT) { onFilter(ShelfFilter.RECENT) },
            chipParams(true),
        )
        chips.addView(
            Ui.chip(c, "★だけ", filter == ShelfFilter.STARRED) { onFilter(ShelfFilter.STARRED) },
            chipParams(true),
        )
        chips.addView(
            Ui.chip(c, "まだ聞いてない", filter == ShelfFilter.UNHEARD) { onFilter(ShelfFilter.UNHEARD) },
            chipParams(false),
        )
        col.addView(HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            addView(chips)
        })

        if (searchOpen) {
            val searchBar = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = Ui.card(c, Ui.RADIUS_TILE, Ui.SURFACE)
                setPadding(Ui.dp(c, 12), Ui.dp(c, 2), Ui.dp(c, 4), Ui.dp(c, 2))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = Ui.dp(c, 4) }
            }
            searchBar.addView(ImageView(c).apply {
                setImageDrawable(SearchDrawable(Ui.MUTED))
                contentDescription = "検索"
                layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 20), Ui.dp(c, 20)).apply {
                    marginEnd = Ui.dp(c, 8)
                }
            })
            val field = EditText(c).apply {
                tag = "searchfield"
                hint = "曲名・歌詞・プロンプトで検索"
                // Set the text BEFORE the watcher: the initial value is
                // state, not typing, and must not re-enter the callback.
                setText(searchQuery)
                setSingleLine(true)
                textSize = Ui.TYPE_BODY
                setTextColor(Ui.TEXT)
                setHintTextColor(Ui.MUTED)
                background = null
                setPadding(0, Ui.dp(c, 10), 0, Ui.dp(c, 10))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, n: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, n: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        onSearchQuery(s?.toString() ?: "")
                    }
                })
                if (searchFocus) {
                    post {
                        requestFocus()
                        setSelection(
                            if (searchSelection >= 0) {
                                searchSelection.coerceIn(0, text.length)
                            } else {
                                text.length
                            }
                        )
                        val imm = c.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                        imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
                    }
                }
            }
            searchBar.addView(field)
            if (searchQuery.isNotEmpty()) {
                searchBar.addView(Ui.text(c, "×", 18f, Ui.MUTED, bold = true).apply {
                    gravity = Gravity.CENTER
                    contentDescription = "検索をクリア"
                    layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 40), Ui.dp(c, 40))
                    Motion.pressable(this, -1)
                    setOnClickListener {
                        field.setText("")
                        field.requestFocus()
                    }
                })
            }
            col.addView(searchBar)
        }

        // The visible list is ShelfQuery's one definition (filter ->
        // search -> sort); the play queue is built from the same list.
        val visible = ShelfQuery.visible(snap, filter, searchQuery, sort)

        // Sort row (#20 + the #19 search toggle + item count): one quiet
        // line under the chips — search at the left end, item count in the
        // middle, and the current order at the right.
        val sortRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        sortRow.addView(Ui.text(
            c, "検索", Ui.TYPE_CAPTION,
            if (searchOpen) Ui.ACCENT_TEXT else Ui.MUTED, bold = searchOpen,
        ).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dp(c, 40)
            setPadding(0, Ui.dp(c, 6), Ui.dp(c, 8), Ui.dp(c, 6))
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { onSearchToggle() }
        })
        val countLabel = if (searchQuery.isNotBlank()) "${visible.size}件ヒット" else "${visible.size}曲"
        sortRow.addView(Ui.text(c, countLabel, Ui.TYPE_CAPTION, Ui.MUTED).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(c, 8), 0, Ui.dp(c, 8), 0)
        })
        sortRow.addView(View(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        sortRow.addView(Ui.text(c, "並び替え：${sort.label} ▾", Ui.TYPE_CAPTION, Ui.MUTED).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dp(c, 40)
            setPadding(Ui.dp(c, 8), Ui.dp(c, 6), 0, Ui.dp(c, 6))
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { onSortTap() }
        })
        col.addView(sortRow)

        // DR-04: under RECENT the resume song already headlines the screen
        // in the 続き card (and in the mini player while it plays) — listing
        // it again directly underneath was the same song three times on one
        // screen. It stays listed under ★だけ / まだ聞いてない as usual.
        // (Display-only rule: the queue still includes the song — the
        // card is part of what the user sees.)
        val listed = if (filter == ShelfFilter.RECENT && searchQuery.isBlank() && resumeSong != null) {
            visible.filter { it.song.id != resumeSong.song.id }
        } else {
            visible
        }
        if (listed.isEmpty()) {
            if (searchQuery.isNotBlank()) {
                col.addView(Ui.text(c, "「${searchQuery.trim()}」は見つかりませんでした", 14f, Ui.MUTED))
            } else if (resumeSong == null || filter != ShelfFilter.RECENT) {
                // With a resume card on screen the shelf is not empty — the
                // card above is the whole content, so no "nothing here" line.
                col.addView(Ui.text(c, "ここにはまだ何もありません", 14f, Ui.MUTED))
            }
        } else {
            if (filter == ShelfFilter.RECENT && searchQuery.isBlank()) {
                col.addView(Ui.text(c, sort.label, Ui.TYPE_TITLE, Ui.TEXT, bold = true).apply {
                    setPadding(0, Ui.dp(c, 16), 0, Ui.dp(c, 2))
                })
            }
            val hairlinePx = (c.resources.displayMetrics.density * 0.5f).toInt().coerceAtLeast(1)
            listed.forEachIndexed { i, swv ->
                val snippet = if (searchQuery.isNotBlank()) {
                    ShelfQuery.matchSnippet(swv.song, searchQuery)
                } else {
                    null
                }
                col.addView(songRow(c, swv, cb, snippet))
                if (i < listed.lastIndex) {
                    col.addView(View(c).apply {
                        setBackgroundColor(Ui.HAIRLINE)
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, hairlinePx,
                        ).apply { marginStart = Ui.dp(c, 64) } // 52 artwork + 12 gap
                    })
                }
            }
        }
        val sv = Ui.scroll(c, col)
        // Large-title collapse: as the shelf scrolls, the big title
        // shrinks toward a compact size (Apple Music large-title
        // behavior). OP-13: through v0.9.0 this scaled the view only —
        // the layout kept the full height, so the shrunken title left
        // a growing blank under itself. The type itself now shrinks
        // (30sp -> 22sp), in half-sp steps: the layout follows, the
        // content below genuinely packs up against the title, and the
        // quantization keeps layout passes to a handful per collapse
        // instead of one per scroll frame.
        var titleSp = Ui.TYPE_DISPLAY
        sv.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            val f = (scrollY.toFloat() / Ui.dp(c, 90)).coerceIn(0f, 1f)
            val target = Ui.TYPE_DISPLAY - 8f * f
            val quantized = kotlin.math.round(target * 2f) / 2f
            if (quantized != titleSp) {
                titleSp = quantized
                titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, quantized)
            }
        }
        return sv
    }

    /** Apple Music track row: rounded artwork + bold title + gray sub line + menu trigger. */
    private fun songRow(
        c: Context,
        swv: SongWithVersions,
        cb: ScreenCallbacks,
        matchSnippet: String? = null,
    ): View {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(c, 2), Ui.dp(c, 10), Ui.dp(c, 2), Ui.dp(c, 10))
            // Press feedback: the platform ripple, like a Music list row.
            val ta = TypedValue()
            if (c.theme.resolveAttribute(android.R.attr.selectableItemBackground, ta, true)) {
                setBackgroundResource(ta.resourceId)
            }
            setOnClickListener { cb.onPlaySong(swv.song.id) }
            setOnLongClickListener { v ->
                Motion.haptic(v, Motion.Haptic.LONG_PRESS)
                cb.onSongLongPress(swv.song.id)
                true
            }
        }
        row.addView(Ui.artwork(c, swv.song.id, 52, Ui.RADIUS_TILE))
        val texts = Ui.column(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(Ui.dp(c, 12), 0, Ui.dp(c, 6), 0)
        }
        val titleRow = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        if (swv.song.starred) {
            titleRow.addView(Ui.text(c, "★ ", 16f, Ui.ACCENT, bold = true))
        }
        titleRow.addView(Ui.text(c, swv.song.title, 16f, Ui.TEXT, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        texts.addView(titleRow)
        val sub = listOf(
            Ui.formatDate(swv.song.createdAtMs),
            swv.versions.firstOrNull()?.let { Ui.formatDuration(it.durationMs) } ?: "",
            Ui.firstLyricLine(swv.song),
        ).filter { it.isNotEmpty() }.joinToString(" ・ ")
        texts.addView(Ui.text(c, sub, 13f, Ui.MUTED).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (!matchSnippet.isNullOrBlank()) {
            texts.addView(Ui.text(c, matchSnippet, Ui.TYPE_MICRO, Ui.ACCENT_TEXT).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        row.addView(texts)
        if (swv.versions.isNotEmpty()) {
            row.addView(Ui.text(c, "v×${swv.versions.size}", Ui.TYPE_MICRO, Ui.ACCENT_TEXT, bold = true).apply {
                background = Ui.card(c, Ui.RADIUS_PILL, Ui.ACCENT_BG)
                setPadding(Ui.dp(c, 7), Ui.dp(c, 3), Ui.dp(c, 7), Ui.dp(c, 3))
            })
        }
        row.addView(Ui.text(c, "…", 18f, Ui.MUTED, bold = true).apply {
            gravity = Gravity.CENTER
            contentDescription = "曲メニュー"
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 40), Ui.dp(c, 48))
            Motion.pressable(this, -1)
            setOnClickListener { cb.onSongLongPress(swv.song.id) }
        })
        return row
    }

    // ---------- 展開シート（旧「いま」） ----------
    /**
     * The player as the mini player's expanded sheet (minimal audit §5,
     * v0.8.0): the 「いま」 tab is abolished (S2, blocking noise — the
     * mini player owns playback now) and everything it held moves here.
     * A-face (always visible when open): artwork / title+star / the one
     * canonical service・model line / version chips / seek+times /
     * transport. B-face (below, reached by scrolling the sheet): sleep
     * timer under the transport, then lyrics・prompt segments, edit,
     * unbundle. The sheet only opens while a song is loaded, so the old
     * empty state (I21) is gone with the tab.
     */
    fun playerSheet(
        c: Context,
        snap: LibrarySnapshot,
        currentVersionId: String?,
        isPlaying: Boolean,
        positionMs: Long,
        // v0.9.0: three segments — 0 歌詞 / 1 つぎ (queue + history) /
        // 2 プロンプト・生成情報.
        sheetTab: Int,
        sleepLabel: String,
        queueEntries: List<QueueEntryView>,
        historyEntries: List<HistoryEntryView>,
        shuffleOn: Boolean,
        /** Queue ↑/↓ buttons are shown only when list order is play order
         *  (off while shuffling). */
        reorderEnabled: Boolean = true,
        /** Player.REPEAT_MODE_OFF / ONE / ALL (0 / 1 / 2). */
        repeatMode: Int,
        speed: Float,
        volumeMax: Int,
        volumeLevel: Int,
        crossfadeOn: Boolean,
        /** The file's embedded jacket (#35) when one was extracted. */
        artworkBitmap: Bitmap?,
        /** Parsed LRC lines when the lyrics carry timestamps (#36);
         *  null renders the lyrics as static text, as before. */
        lrcLines: List<LrcLine>?,
        lrcIndex: Int,
        cb: ScreenCallbacks,
    ): View {
        Ui.applyTheme(c)
        val col = Ui.column(c).apply {
            setBackgroundColor(Ui.BG)
            setPadding(Ui.dp(c, 24), Ui.dp(c, 12), Ui.dp(c, 24), Ui.dp(c, 24))
        }
        val current = currentVersionId?.let { snap.version(it) }
        val song = current?.let { snap.song(it.songId) }?.song ?: snap.resume?.let { snap.song(it.songId) }?.song
        if (song == null || current == null) {
            // Defensive only: the host opens the sheet solely when a song
            // is loaded, so there is nothing to say here (I21 removed).
            return Ui.scroll(c, col)
        }
        val swv = snap.song(song.id)!!

        // Grabber (N1/D3): on a tab screen this pill was a visual lie; on
        // the actual sheet it is the sheet's own handle — and its tap
        // target: tapping the grabber row closes the sheet.
        val grabberRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            tag = "grabber"
            minimumHeight = Ui.dp(c, 32)
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { cb.onClosePlayerSheet() }
        }
        grabberRow.addView(View(c).apply {
            background = Ui.card(c, Ui.RADIUS_PILL, Ui.GRABBER)
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 36), Ui.dp(c, 5))
        })
        col.addView(grabberRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = Ui.dp(c, 8) })

        // Big artwork, Now Playing style (slightly smaller than the old
        // tab's 264dp — audit N3). It sits slightly larger while playing
        // and settles smaller when paused (Apple Music behavior);
        // MainActivity animates the transition, this sets the resting state.
        // v0.9.0 (#35): when the file carries an embedded jacket, that
        // real picture replaces the generated color tile here (and in
        // the media notification, via the MediaItem metadata).
        val artScale = if (isPlaying) 1f else 0.86f
        val artParams = LinearLayout.LayoutParams(Ui.dp(c, 240), Ui.dp(c, 240)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = Ui.dp(c, 8)
            bottomMargin = Ui.dp(c, 24)
        }
        if (artworkBitmap != null) {
            col.addView(ImageView(c).apply {
                setImageBitmap(artworkBitmap)
                scaleType = ImageView.ScaleType.CENTER_CROP
                tag = "artwork"
                elevation = Ui.dp(c, 12).toFloat()
                scaleX = artScale
                scaleY = artScale
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(
                            0, 0, view.width, view.height,
                            Ui.dp(c, Ui.RADIUS_TILE).toFloat(),
                        )
                    }
                }
                layoutParams = artParams
            })
        } else {
            col.addView(Ui.artwork(c, song.id, 240, Ui.RADIUS_TILE).apply {
                tag = "artwork"
                elevation = Ui.dp(c, 12).toFloat()
                scaleX = artScale
                scaleY = artScale
                layoutParams = artParams
            })
        }

        // Title (bold) + star, artist-style gray sub line under it.
        val header = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(Ui.text(c, song.title, Ui.TYPE_TITLE, Ui.TEXT, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(Ui.text(c, if (song.starred) "★" else "☆", 28f, Ui.ACCENT).apply {
            gravity = Gravity.CENTER
            // DR-03: the star glyph stays 28sp, its touch target is 48dp.
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 48), Ui.dp(c, 48))
            Motion.pressable(this, -1)
            // OP-05: ★ is a decision ("keep this song") — it lands with
            // the confirm haptic, the sheet's one strong tactile beat.
            setOnClickListener { v ->
                Motion.haptic(v, Motion.Haptic.CONFIRM)
                cb.onToggleStar(song.id)
            }
        })
        col.addView(header)
        // "Artist" line: who/what made it (service ・ model), gray under the
        // bold title — the date lives in the info tab below.
        val subLine = listOf(
            song.service,
            song.model,
        ).filter { it.isNotEmpty() }.joinToString(" ・ ")
        col.addView(Ui.text(c, subLine, Ui.TYPE_HEADLINE, Ui.MUTED))

        // Version switch chips: 8dp horizontal spacing inside a horizontal
        // scroller so 5+ takes never clip, plus the active version's
        // filename as a subtle subtitle for DTMers (inst / Mix2 / etc.).
        val vrow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(c, 14), 0, 0)
        }
        val vGap = Ui.dp(c, 8)
        swv.versions.forEachIndexed { i, v ->
            vrow.addView(
                Ui.chip(c, v.label, v.id == current.id) { cb.onSelectVersion(v.id) },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { if (i < swv.versions.lastIndex) marginEnd = vGap },
            )
        }
        col.addView(HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            addView(vrow)
        })
        if (current.fileName.isNotBlank()) {
            col.addView(Ui.text(c, current.fileName, Ui.TYPE_MICRO, Ui.MUTED).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, Ui.dp(c, 6), 0, 0)
            })
        }
        // DR-10: the unbundle link used to sit here, between the version
        // chips and the scrubber, cutting the play flow in half. It now
        // lives with the other song-management action (edit) under the
        // info tabs — see below.

        // Thumbless thin scrubber, Apple Music style: strong-gray elapsed
        // fill on a mid-gray track, small gray time labels at both ends.
        // The labels are created BEFORE the bar: OP-11 — while dragging,
        // they follow the finger (the seek listener writes them), so the
        // target time is readable before the finger lifts. (Through
        // v0.9.0 they only caught up via the 500ms poll, after release.)
        val elapsedTv = Ui.text(c, Ui.formatDuration(positionMs), 12f, Ui.MUTED).apply {
            tag = "elapsed"
        }
        val remainTv = Ui.text(
            c, "-${Ui.formatDuration((current.durationMs - positionMs).coerceAtLeast(0))}",
            12f, Ui.MUTED,
        ).apply {
            tag = "remain"
            gravity = Gravity.END
        }
        val seek = SeekBar(c).apply {
            tag = "seek"
            max = (current.durationMs.coerceAtLeast(1)).toInt()
            progress = positionMs.toInt().coerceIn(0, max)
            progressTintList = ColorStateList.valueOf(Ui.SCRUB)
            // DR-07: track is SCRUB mixed toward BG (Ui.TRACK), not the
            // near-white HAIRLINE that vanished on the ambient gradient.
            progressBackgroundTintList = ColorStateList.valueOf(Ui.TRACK)
            thumb = null // no knob — the bar itself is the indicator
            splitTrack = false
            layoutParams = LinearLayout.LayoutParams(
                // DR-03: the drawn line stays thin and centered; the touch
                // area is the full 48dp height.
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 48),
            ).apply { topMargin = Ui.dp(c, 6) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        cb.onSeekTo(p.toLong())
                        elapsedTv.text = Ui.formatDuration(p.toLong())
                        val dur = sb?.max ?: 0
                        remainTv.text =
                            "-${Ui.formatDuration((dur - p).coerceAtLeast(0).toLong())}"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        col.addView(seek)
        val times = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 2) }
        }
        times.addView(elapsedTv)
        times.addView(View(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        times.addView(remainTv)
        col.addView(times)

        // Transport row, Apple Music spacing: shuffle / prev / big plain
        // play glyph / next / repeat, dark on the plain background (no
        // red circle). v0.9.0 (#6/#7): shuffle and repeat join the row —
        // the gap check's placement, in the sheet, so no screen or tab
        // is added. On = accent color, off = muted, like every mainstream
        // player; repeat-one additionally carries its "1".
        val transport = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 10); bottomMargin = Ui.dp(c, 4) }
        }
        fun skipButton(forward: Boolean, onClick: () -> Unit): ImageView =
            ImageView(c).apply {
                setImageDrawable(SkipDrawable(Ui.TEXT, forward))
                layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 52), Ui.dp(c, 52)).apply {
                    if (forward) marginStart = Ui.dp(c, 14) else marginEnd = Ui.dp(c, 14)
                }
                setPadding(Ui.dp(c, 9), Ui.dp(c, 9), Ui.dp(c, 9), Ui.dp(c, 9))
                // OP-04: transport buttons answer the press too — a
                // round ripple behind the glyph.
                Motion.pressable(this, -1)
                setOnClickListener { onClick() }
            }
        fun modeButton(drawable: Drawable, tag: String, onClick: () -> Unit): ImageView =
            ImageView(c).apply {
                setImageDrawable(drawable)
                this.tag = tag
                contentDescription = tag
                layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 48), Ui.dp(c, 48))
                setPadding(Ui.dp(c, 11), Ui.dp(c, 11), Ui.dp(c, 11), Ui.dp(c, 11))
                Motion.pressable(this, -1)
                setOnClickListener { onClick() }
            }
        transport.addView(modeButton(
            ShuffleDrawable(if (shuffleOn) Ui.ACCENT else Ui.MUTED), "shuffle",
        ) { cb.onToggleShuffle() })
        transport.addView(skipButton(false) { cb.onPreviousTrack() })
        transport.addView(ImageView(c).apply {
            setImageDrawable(PlayPauseDrawable(Ui.TEXT, isPlaying))
            contentDescription = if (isPlaying) "一時停止" else "再生"
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 76), Ui.dp(c, 76))
            setPadding(Ui.dp(c, 18), Ui.dp(c, 18), Ui.dp(c, 18), Ui.dp(c, 18))
            Motion.pressable(this, -1)
            setOnClickListener { cb.onTogglePlayPause() }
            tag = "playbtn"
        })
        transport.addView(skipButton(true) { cb.onNextTrack() })
        transport.addView(modeButton(
            RepeatDrawable(
                if (repeatMode != 0) Ui.ACCENT else Ui.MUTED,
                one = repeatMode == 1,
            ), "repeat",
        ) { cb.onToggleRepeat() })
        col.addView(transport)

        // Utility row (#4/#5): ±10-second seek and the speed cycle,
        // quiet text buttons under the transport — the gap check's
        // "シートの運送行の両脇" idea, given its own line so the
        // transport keeps its five-button symmetry.
        val utility = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        fun utilityButton(label: String, onClick: () -> Unit): TextView =
            Ui.text(c, label, Ui.TYPE_LABEL, Ui.MUTED, bold = true).apply {
                gravity = Gravity.CENTER
                minimumHeight = Ui.dp(c, 44)
                setPadding(Ui.dp(c, 14), 0, Ui.dp(c, 14), 0)
                Motion.pressable(this, Ui.RADIUS_TILE)
                setOnClickListener { onClick() }
            }
        utility.addView(utilityButton("-10秒") { cb.onSeekBy(-10_000L) })
        utility.addView(View(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        utility.addView(utilityButton("${Ui.formatSpeed(speed)}×") { cb.onSpeedTap() })
        utility.addView(View(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        utility.addView(utilityButton("+10秒") { cb.onSeekBy(10_000L) })
        col.addView(utility)

        // Volume (#41): the media stream's own slider, Apple Music's
        // Now Playing has one too. It drives STREAM_MUSIC directly, so
        // it always agrees with the hardware buttons.
        val volumeRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 2) }
        }
        volumeRow.addView(Ui.text(c, "音量", Ui.TYPE_CAPTION, Ui.MUTED).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 36), ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        volumeRow.addView(SeekBar(c).apply {
            tag = "volumebar"
            max = volumeMax.coerceAtLeast(1)
            progress = volumeLevel.coerceIn(0, max)
            progressTintList = ColorStateList.valueOf(Ui.SCRUB)
            progressBackgroundTintList = ColorStateList.valueOf(Ui.TRACK)
            thumb = null
            splitTrack = false
            layoutParams = LinearLayout.LayoutParams(0, Ui.dp(c, 40), 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) cb.onVolumeChange(p)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        col.addView(volumeRow)

        // Sleep timer (F7, B): minimal audit N15 moves it directly under
        // the transport — on the old tab screen it sat at the very bottom
        // of a long scroll, the deepest spot in the app.
        col.addView(Ui.text(c, sleepLabel, 15f, Ui.ACCENT_TEXT, bold = true).apply {
            tag = "sleeptimer"
            gravity = Gravity.CENTER
            minimumHeight = Ui.dp(c, 48) // DR-03 touch target
            setPadding(0, Ui.dp(c, 6), 0, 0)
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { cb.onSleepTimerTap() }
        })

        // Info tabs as an Apple-style segmented control (single-line,
        // uniform pill height across all 3 segments).
        val tabs = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.card(c, Ui.RADIUS_TILE, Ui.CHIP)
            setPadding(Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 18); bottomMargin = Ui.dp(c, 12) }
        }
        fun segment(label: String, selected: Boolean, onClick: () -> Unit): TextView =
            Ui.text(c, label, 14f, if (selected) Ui.TEXT else Ui.MUTED, bold = selected).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                if (selected) background = Ui.card(c, Ui.RADIUS_TILE, Ui.CARD)
                setPadding(Ui.dp(c, 6), 0, Ui.dp(c, 6), 0)
                layoutParams = LinearLayout.LayoutParams(0, Ui.dp(c, 44), 1f)
                Motion.pressable(this, Ui.RADIUS_TILE)
                setOnClickListener { v ->
                    Motion.haptic(v, Motion.Haptic.TICK)
                    onClick()
                }
            }
        tabs.addView(segment("歌詞", sheetTab == 0) { cb.onSheetTab(0) })
        tabs.addView(segment("つぎ", sheetTab == 1) { cb.onSheetTab(1) })
        tabs.addView(segment("生成情報", sheetTab == 2) { cb.onSheetTab(2) })
        col.addView(tabs)

        fun copyActionRow(label: String, textToCopy: String): LinearLayout =
            LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, 0, 0, Ui.dp(c, 4))
                addView(Ui.text(c, "コピー", Ui.TYPE_CAPTION, Ui.ACCENT_TEXT, bold = true).apply {
                    gravity = Gravity.CENTER
                    minimumHeight = Ui.dp(c, 36)
                    setPadding(Ui.dp(c, 12), Ui.dp(c, 4), Ui.dp(c, 12), Ui.dp(c, 4))
                    background = Ui.card(c, Ui.RADIUS_PILL, Ui.ACCENT_BG)
                    Motion.pressable(this, Ui.RADIUS_PILL)
                    setOnClickListener { cb.onCopyText(label, textToCopy) }
                })
            }

        when (sheetTab) {
            1 -> {
                // Queue (#13/#14): show current & upcoming tracks first so
                // 「最近聞いた」 is reachable without scrolling past played
                // tracks; played tracks collapse into a toggleable block.
                if (queueEntries.isEmpty()) {
                    col.addView(Ui.text(c, "キューはまだありません", Ui.TYPE_SUB, Ui.MUTED))
                } else {
                    val curIdx = queueEntries.indexOfFirst { it.isCurrent }
                    val upcoming = if (curIdx > 0) queueEntries.subList(curIdx, queueEntries.size) else queueEntries
                    val played = if (curIdx > 0) queueEntries.subList(0, curIdx) else emptyList()
                    for (e in upcoming) {
                        col.addView(queueRow(c, e, cb, reorderEnabled))
                    }
                    if (played.isNotEmpty()) {
                        val playedBox = Ui.column(c).apply { visibility = View.GONE }
                        for (e in played) {
                            playedBox.addView(queueRow(c, e, cb, reorderEnabled))
                        }
                        val toggle = Ui.text(
                            c, "再生済み（${played.size}曲）を表示 ▾", Ui.TYPE_CAPTION, Ui.MUTED, bold = true,
                        ).apply {
                            gravity = Gravity.CENTER_VERTICAL
                            minimumHeight = Ui.dp(c, 40)
                            setPadding(0, Ui.dp(c, 6), 0, Ui.dp(c, 4))
                            Motion.pressable(this, Ui.RADIUS_TILE)
                            setOnClickListener {
                                val expanded = playedBox.visibility == View.VISIBLE
                                playedBox.visibility = if (expanded) View.GONE else View.VISIBLE
                                text = if (expanded) {
                                    "再生済み（${played.size}曲）を表示 ▾"
                                } else {
                                    "再生済み（${played.size}曲）を隠す ▴"
                                }
                            }
                        }
                        col.addView(toggle)
                        col.addView(playedBox)
                    }
                }
                if (historyEntries.isNotEmpty()) {
                    col.addView(Ui.text(c, "最近聞いた", Ui.TYPE_LABEL, Ui.TEXT, bold = true).apply {
                        setPadding(0, Ui.dp(c, 18), 0, Ui.dp(c, 4))
                    })
                    for (h in historyEntries) {
                        val row = LinearLayout(c).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, Ui.dp(c, 7), 0, Ui.dp(c, 7))
                            Motion.pressable(this, Ui.RADIUS_TILE)
                            setOnClickListener { cb.onPlaySong(h.songId) }
                        }
                        val texts = Ui.column(c).apply {
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        texts.addView(Ui.text(c, h.title, Ui.TYPE_BODY, Ui.TEXT, bold = true).apply {
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        })
                        texts.addView(Ui.text(c, h.dateLabel, Ui.TYPE_CAPTION, Ui.MUTED))
                        row.addView(texts)
                        col.addView(row)
                    }
                }
            }
            2 -> {
                if (song.prompt.isNotBlank()) {
                    col.addView(copyActionRow("プロンプト", song.prompt))
                }
                val body = buildString {
                    append("プロンプト：").append(song.prompt.ifEmpty { "—" }).append("\n")
                    append("作った日：").append(Ui.formatDate(song.createdAtMs))
                }
                col.addView(Ui.text(c, body, 15f, Ui.TEXT).apply {
                    setTextIsSelectable(true)
                })
            }
            else -> {
                if (song.lyrics.isNotBlank()) {
                    col.addView(copyActionRow("歌詞", song.lyrics))
                }
                if (lrcLines != null) {
                    val box = Ui.column(c).apply { tag = "lyricsbox" }
                    lrcLines.forEachIndexed { i, line ->
                        box.addView(Ui.text(
                            c, line.text, Ui.TYPE_SUB,
                            if (i == lrcIndex) Ui.TEXT else Ui.MUTED,
                            bold = i == lrcIndex,
                        ).apply {
                            setTextIsSelectable(true)
                            setPadding(0, Ui.dp(c, 3), 0, Ui.dp(c, 3))
                        })
                    }
                    col.addView(box)
                } else {
                    col.addView(Ui.text(
                        c, song.lyrics.ifEmpty { "歌詞はまだ付いていません。" },
                        15f, Ui.TEXT,
                    ).apply {
                        setTextIsSelectable(true)
                    })
                }
            }
        }

        // R2-03: 棚の曲にも歌詞・プロンプト（サービス／モデル）を後から
        // 付け直せる導線。setSongText を UI から呼べるようにする。
        val editRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(c, 14), 0, 0)
        }
        editRow.addView(Ui.secondaryButton(c, "曲名・歌詞・プロンプトを編集") { cb.onEditSongText(song) })
        col.addView(editRow)

        // Playback settings (#8): placed above destructive links so
        // crossfade is easy to discover without scrolling past delete.
        col.addView(Ui.text(c, "再生の設定", Ui.TYPE_LABEL, Ui.TEXT, bold = true).apply {
            setPadding(0, Ui.dp(c, 18), 0, 0)
        })
        val fadeRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(c, 6), 0, 0)
        }
        val fadeTexts = Ui.column(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        fadeTexts.addView(Ui.text(c, "クロスフェード", Ui.TYPE_SUB, Ui.TEXT))
        fadeTexts.addView(Ui.text(c, "曲の終わりと始まりで音量をフェードします", Ui.TYPE_CAPTION, Ui.MUTED))
        fadeRow.addView(fadeTexts)
        fadeRow.addView(Ui.text(
            c, if (crossfadeOn) "ON" else "OFF", Ui.TYPE_LABEL,
            if (crossfadeOn) Ui.ACCENT_TEXT else Ui.MUTED, bold = true,
        ).apply {
            gravity = Gravity.CENTER
            minimumHeight = Ui.dp(c, 48) // DR-03 touch target
            setPadding(Ui.dp(c, 16), 0, Ui.dp(c, 4), 0)
            Motion.pressable(this, -1)
            setOnClickListener { cb.onCrossfadeToggle() }
        })
        col.addView(fadeRow)

        // Destructive / management links sit cleanly at the bottom.
        col.addView(Ui.text(c, "バージョンを外す", 13f, Ui.ACCENT_TEXT).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dp(c, 48) // DR-03 touch target
            setPadding(0, Ui.dp(c, 10), 0, 0)
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { cb.onUnbundleVersion(current) }
        })

        col.addView(Ui.text(c, "この曲を削除", 13f, Ui.ACCENT_TEXT).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dp(c, 48) // DR-03 touch target
            setPadding(0, Ui.dp(c, 4), 0, 0)
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { cb.onDeleteSong(song) }
        })

        return Ui.scroll(c, col)
    }

    /** One queue row (#13/#14): clickable title block to jump & play + ↑/↓/✕. */
    private fun queueRow(
        c: Context,
        e: QueueEntryView,
        cb: ScreenCallbacks,
        reorderEnabled: Boolean = true,
    ): View {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(c, 4), 0, Ui.dp(c, 4))
        }
        val texts = Ui.column(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(Ui.dp(c, 4), Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6))
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { cb.onQueueJump(e.queueIndex) }
        }
        val titleRow = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        if (e.isCurrent) {
            titleRow.addView(Ui.text(c, "▶ ", Ui.TYPE_BODY, Ui.ACCENT, bold = true))
        }
        titleRow.addView(Ui.text(
            c, e.title, Ui.TYPE_BODY,
            if (e.isCurrent) Ui.ACCENT_TEXT else Ui.TEXT, bold = true,
        ).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        texts.addView(titleRow)
        if (e.sub.isNotEmpty()) {
            texts.addView(Ui.text(c, e.sub, Ui.TYPE_CAPTION, Ui.MUTED).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        row.addView(texts)
        fun queueButton(label: String, onClick: () -> Unit): TextView =
            Ui.text(c, label, Ui.TYPE_BODY, Ui.MUTED, bold = true).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 44), Ui.dp(c, 48))
                Motion.pressable(this, -1)
                setOnClickListener { onClick() }
            }
        if (reorderEnabled) {
            row.addView(queueButton("↑") { cb.onQueueMove(e.queueIndex, -1) })
            row.addView(queueButton("↓") { cb.onQueueMove(e.queueIndex, +1) })
        }
        row.addView(queueButton("✕") { cb.onQueueRemove(e.queueIndex) })
        return row
    }

    // ---------- 入れる ----------
    fun inbox(
        c: Context,
        snap: LibrarySnapshot,
        cb: ScreenCallbacks,
        auditioningPendingId: String? = null,
        isAuditionPlaying: Boolean = false,
    ): View {
        Ui.applyTheme(c)
        val col = Ui.column(c).apply {
            setBackgroundColor(Ui.BG)
            // Bar clearance comes from the host's content insets (v0.6.0).
            setPadding(Ui.dp(c, 20), Ui.dp(c, 20), Ui.dp(c, 20), Ui.dp(c, 24))
        }
        col.addView(Ui.text(c, "入れる", Ui.TYPE_DISPLAY, Ui.TEXT, bold = true))
        if (snap.pending.isEmpty()) {
            col.addView(Ui.text(c, "全部棚に入ってます", Ui.TYPE_HEADLINE, Ui.TEXT, bold = true).apply {
                setPadding(0, Ui.dp(c, 14), 0, 0)
            })
            return Ui.scroll(c, col)
        }
        col.addView(Ui.text(c, "未確定 ${snap.pending.size}件", 15f, Ui.MUTED))
        for (item in snap.pending) {
            val playingThis = isAuditionPlaying && auditioningPendingId == item.id
            col.addView(pendingCard(c, item, snap, cb, playingThis), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 14) })
        }
        return Ui.scroll(c, col)
    }

    private fun pendingCard(
        c: Context,
        item: PendingItem,
        snap: LibrarySnapshot,
        cb: ScreenCallbacks,
        isAuditionPlaying: Boolean,
    ): View {
        val card = Ui.column(c).apply {
            background = Ui.card(c, Ui.RADIUS_CARD, Ui.SURFACE)
            setPadding(Ui.dp(c, 18), Ui.dp(c, 16), Ui.dp(c, 18), Ui.dp(c, 16))
        }
        val head = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(Ui.artwork(c, item.fileName, 44, Ui.RADIUS_TILE))
        val headTexts = Ui.column(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(Ui.dp(c, 12), 0, Ui.dp(c, 8), 0)
        }
        val displayTitle = item.title.ifBlank { item.fileName }
        headTexts.addView(Ui.text(c, displayTitle, 16f, Ui.TEXT, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        val subParts = mutableListOf(
            Ui.formatDate(item.dateMs),
            Ui.formatDuration(item.durationMs),
        )
        if (item.title.isNotBlank()) subParts.add(item.fileName)
        if (item.service.isNotBlank()) subParts.add(item.service)
        headTexts.addView(Ui.text(
            c,
            subParts.filter { it.isNotEmpty() }.joinToString(" ・ "),
            12f, Ui.MUTED,
        ).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        head.addView(headTexts)
        // Tap-to-preview play/pause button so users can listen before deciding.
        head.addView(ImageView(c).apply {
            val fill = if (isAuditionPlaying) Ui.ACCENT else if (Ui.isDark()) 0xFF2C2C2E.toInt() else 0xFFE5E5EA.toInt()
            val iconColor = if (isAuditionPlaying) Color.WHITE else Ui.TEXT
            background = Ui.card(c, Ui.RADIUS_PILL, fill)
            setImageDrawable(PlayPauseDrawable(iconColor, isAuditionPlaying))
            contentDescription = if (isAuditionPlaying) "試聴を一時停止" else "試聴"
            tag = "audition-${item.id}"
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 44), Ui.dp(c, 44))
            setPadding(Ui.dp(c, 12), Ui.dp(c, 12), Ui.dp(c, 12), Ui.dp(c, 12))
            Motion.pressable(this, Ui.RADIUS_PILL, onAccent = isAuditionPlaying)
            setOnClickListener { cb.onAuditionPending(item) }
        })
        card.addView(head)
        card.addView(Ui.text(c, "束ね先", 13f, Ui.MUTED, bold = true).apply {
            setPadding(0, Ui.dp(c, 12), 0, Ui.dp(c, 4))
        })
        val labels = listOf("新しい曲として棚へ") + snap.songs.map { it.song.title }
        // DR-09: the platform Spinner keeps its chrome (documented exception
        // in UI_CATALOG), but its text joins the app's world — same size,
        // color and padding rhythm as the rest of the card.
        val spinnerAdapter = object : ArrayAdapter<String>(
            c, android.R.layout.simple_spinner_item, labels,
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(Ui.TEXT)
                v.textSize = Ui.TYPE_SUB
                v.setPadding(Ui.dp(c, 4), Ui.dp(c, 10), Ui.dp(c, 4), Ui.dp(c, 10))
                return v
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getDropDownView(position, convertView, parent) as TextView
                v.setTextColor(Ui.TEXT)
                v.textSize = Ui.TYPE_SUB
                v.setPadding(Ui.dp(c, 12), Ui.dp(c, 12), Ui.dp(c, 12), Ui.dp(c, 12))
                return v
            }
        }
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        val spinner = Spinner(c).apply {
            adapter = spinnerAdapter
            minimumHeight = Ui.dp(c, 48) // DR-03 touch target
        }
        card.addView(spinner)
        // DR-05: the two buttons side by side overflowed the card (the long
        // secondary label pushed its pill past the edge, under the primary).
        // Stacked instead: secondary on top, primary full-width at the bottom.
        val actions = Ui.column(c).apply {
            setPadding(0, Ui.dp(c, 12), 0, 0)
        }
        actions.addView(Ui.secondaryButton(c, "歌詞・プロンプトを貼る") { cb.onPastePending(item) })
        actions.addView(Ui.primaryButton(c, "棚へ送る") {
            val idx = spinner.selectedItemPosition
            val target = if (idx <= 0) null else snap.songs.getOrNull(idx - 1)?.song?.id
            cb.onResolvePending(item, target)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = Ui.dp(c, 10) })
        card.addView(actions)
        // The inbox's exit door (#25, v0.9.0): discard this file for
        // good. Same pattern as the sheet's management links — a quiet
        // text action under the card's real actions, with the terms in
        // the host's confirmation dialog.
        card.addView(Ui.text(c, "破棄する", Ui.TYPE_CAPTION, Ui.ACCENT_TEXT).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dp(c, 48) // DR-03 touch target
            setPadding(0, Ui.dp(c, 4), 0, 0)
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { cb.onDiscardPending(item) }
        })
        return card
    }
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
