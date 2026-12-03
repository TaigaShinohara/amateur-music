package com.taigashinohara.amateurmusic.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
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
}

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
            setOnClickListener { onClick() }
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

    fun artworkBaseColor(seed: String): Int =
        ARTWORK_PALETTE[(seed.hashCode() and Int.MAX_VALUE) % ARTWORK_PALETTE.size]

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
            setOnClickListener { onClick() }
        }

    /** Light gray pill button (secondary action). */
    fun secondaryButton(c: Context, label: String, onClick: () -> Unit): Button =
        Button(c).apply {
            text = label
            textSize = 15f
            setTextColor(TEXT)
            setTypeface(typeface, Typeface.BOLD)
            background = card(c, RADIUS_PILL, CHIP)
            setPadding(dp(c, 18), dp(c, 6), dp(c, 18), dp(c, 6))
            minimumHeight = dp(c, 48) // DR-03 touch target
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
            row.addView(Ui.secondaryButton(c, "あとで") { cb.onPermissionLater() })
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
                setOnClickListener { cb.onPlaySong(resumeSong.song.id) }
            }
            card.addView(Ui.artwork(c, resumeSong.song.id, 64, Ui.RADIUS_TILE))
            val texts = Ui.column(c).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setPadding(Ui.dp(c, 14), 0, Ui.dp(c, 10), 0)
            }
            texts.addView(Ui.text(c, if (resume.positionMs > 0) "続きから" else "続き", 13f, Ui.ACCENT_TEXT, bold = true))
            texts.addView(Ui.text(c, resumeSong.song.title, Ui.TYPE_HEADLINE, Ui.TEXT, bold = true))
            val meta = listOf(
                Ui.formatDate(resumeSong.song.createdAtMs),
                v?.let { Ui.formatDuration(it.durationMs) } ?: "",
                Ui.firstLyricLine(resumeSong.song),
            ).filter { it.isNotEmpty() }.joinToString(" ・ ")
            texts.addView(Ui.text(c, meta, 13f, Ui.MUTED))
            card.addView(texts)
            // Minimal audit O3/R7: the round ▶ button inside the card
            // duplicated the whole-card tap (and the shelf rows have no
            // such button). Removed — the card tap is the one action.
            col.addView(card, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 20) })
        }

        // Filters: exactly three.
        val chips = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(c, 20), 0, Ui.dp(c, 10))
        }
        chips.addView(Ui.chip(c, "最近作った", filter == ShelfFilter.RECENT) { onFilter(ShelfFilter.RECENT) })
        chips.addView(Ui.chip(c, "★だけ", filter == ShelfFilter.STARRED) { onFilter(ShelfFilter.STARRED) })
        chips.addView(Ui.chip(c, "まだ聞いてない", filter == ShelfFilter.UNHEARD) { onFilter(ShelfFilter.UNHEARD) })
        col.addView(chips)

        val filtered = when (filter) {
            ShelfFilter.RECENT -> snap.songs.sortedByDescending { it.song.createdAtMs }
            ShelfFilter.STARRED -> snap.songs.filter { it.song.starred }
            ShelfFilter.UNHEARD -> snap.songs.filter { !it.song.heard }
        }
        // DR-04: under RECENT the resume song already headlines the screen
        // in the 続き card (and in the mini player while it plays) — listing
        // it again directly underneath was the same song three times on one
        // screen. It stays listed under ★だけ / まだ聞いてない as usual.
        val listed = if (filter == ShelfFilter.RECENT && resumeSong != null) {
            filtered.filter { it.song.id != resumeSong.song.id }
        } else {
            filtered
        }
        if (listed.isEmpty()) {
            // With a resume card on screen the shelf is not empty — the card
            // above is the whole content, so no "nothing here" line.
            if (resumeSong == null || filter != ShelfFilter.RECENT) {
                col.addView(Ui.text(c, "ここにはまだ何もありません", 14f, Ui.MUTED))
            }
        } else {
            // Section heading, Apple Music "Library" rhythm: bold header,
            // then rows separated by hairlines that start at the artwork's
            // right edge (text column), never under the artwork itself.
            // DR-04 renamed the RECENT heading to 「新着」 (information the
            // chip does not carry). Minimal audit I15/R5: the STARRED and
            // UNHEARD headings only repeated the selected chip's wording,
            // so they are gone entirely — only 「新着」 remains.
            if (filter == ShelfFilter.RECENT) {
                col.addView(Ui.text(c, "新着", Ui.TYPE_TITLE, Ui.TEXT, bold = true).apply {
                    setPadding(0, Ui.dp(c, 16), 0, Ui.dp(c, 2))
                })
            }
            val hairlinePx = (c.resources.displayMetrics.density * 0.5f).toInt().coerceAtLeast(1)
            listed.forEachIndexed { i, swv ->
                col.addView(songRow(c, swv, cb))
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
        // Large-title collapse: as the shelf scrolls, the big title shrinks
        // toward a compact size (Apple Music large-title behavior,
        // approximated on a plain ScrollView).
        titleTv.pivotX = 0f
        sv.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            if (titleTv.height > 0) titleTv.pivotY = titleTv.height.toFloat()
            val f = (scrollY.toFloat() / Ui.dp(c, 90)).coerceIn(0f, 1f)
            val s = 1f - 0.26f * f
            titleTv.scaleX = s
            titleTv.scaleY = s
        }
        return sv
    }

    /** Apple Music track row: rounded artwork + bold title + gray sub line. */
    private fun songRow(c: Context, swv: SongWithVersions, cb: ScreenCallbacks): View {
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
        }
        row.addView(Ui.artwork(c, swv.song.id, 52, Ui.RADIUS_TILE))
        val texts = Ui.column(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(Ui.dp(c, 12), 0, 0, 0)
        }
        val titleRow = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        if (swv.song.starred) {
            titleRow.addView(Ui.text(c, "★ ", 16f, Ui.ACCENT, bold = true))
        }
        titleRow.addView(Ui.text(c, swv.song.title, 16f, Ui.TEXT, bold = true))
        texts.addView(titleRow)
        val sub = listOf(
            Ui.formatDate(swv.song.createdAtMs),
            swv.versions.firstOrNull()?.let { Ui.formatDuration(it.durationMs) } ?: "",
            Ui.firstLyricLine(swv.song),
        ).filter { it.isNotEmpty() }.joinToString(" ・ ")
        texts.addView(Ui.text(c, sub, 13f, Ui.MUTED))
        row.addView(texts)
        // Minimal audit I5/R9: the row used to carry one badge per version
        // label — on the row, only "there are N versions" is read; the
        // individual labels live on the player sheet's chips (the one
        // canonical place). Compressed to a single count badge. DR-02
        // sizing/color is unchanged (12sp text-red on the pale tint).
        if (swv.versions.isNotEmpty()) {
            row.addView(Ui.text(c, "v×${swv.versions.size}", Ui.TYPE_MICRO, Ui.ACCENT_TEXT, bold = true).apply {
                background = Ui.card(c, Ui.RADIUS_PILL, Ui.ACCENT_BG)
                setPadding(Ui.dp(c, 7), Ui.dp(c, 3), Ui.dp(c, 7), Ui.dp(c, 3))
            })
        }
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
        showLyrics: Boolean,
        sleepLabel: String,
        onToggleInfoTab: (Boolean) -> Unit,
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
        val art = Ui.artwork(c, song.id, 240, Ui.RADIUS_TILE).apply {
            tag = "artwork"
            elevation = Ui.dp(c, 12).toFloat()
            val s = if (isPlaying) 1f else 0.86f
            scaleX = s
            scaleY = s
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 240), Ui.dp(c, 240)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = Ui.dp(c, 8)
                bottomMargin = Ui.dp(c, 24)
            }
        }
        col.addView(art)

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
            setOnClickListener { cb.onToggleStar(song.id) }
        })
        col.addView(header)
        // "Artist" line: who/what made it (service ・ model), gray under the
        // bold title — the date lives in the info tab below.
        val subLine = listOf(
            song.service,
            song.model,
        ).filter { it.isNotEmpty() }.joinToString(" ・ ")
        col.addView(Ui.text(c, subLine, Ui.TYPE_HEADLINE, Ui.MUTED))

        // Version switch chips.
        val vrow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(c, 14), 0, 0)
        }
        for (v in swv.versions) {
            vrow.addView(Ui.chip(c, v.label, v.id == current.id) { cb.onSelectVersion(v.id) })
        }
        col.addView(vrow)
        // DR-10: the unbundle link used to sit here, between the version
        // chips and the scrubber, cutting the play flow in half. It now
        // lives with the other song-management action (edit) under the
        // info tabs — see below.

        // Thumbless thin scrubber, Apple Music style: strong-gray elapsed
        // fill on a mid-gray track, small gray time labels at both ends.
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
                    if (fromUser) cb.onSeekTo(p.toLong())
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        col.addView(seek)
        val remain = current.durationMs - positionMs
        val times = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 2) }
        }
        times.addView(Ui.text(c, Ui.formatDuration(positionMs), 12f, Ui.MUTED).apply {
            tag = "elapsed"
        })
        times.addView(View(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        times.addView(Ui.text(c, "-${Ui.formatDuration(remain.coerceAtLeast(0))}", 12f, Ui.MUTED).apply {
            tag = "remain"
            gravity = Gravity.END
        })
        col.addView(times)

        // Transport row, Apple Music spacing: prev / big plain play glyph /
        // next, dark on the plain background (no red circle).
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
                    if (forward) marginStart = Ui.dp(c, 26) else marginEnd = Ui.dp(c, 26)
                }
                setPadding(Ui.dp(c, 9), Ui.dp(c, 9), Ui.dp(c, 9), Ui.dp(c, 9))
                setOnClickListener { onClick() }
            }
        transport.addView(skipButton(false) { cb.onPreviousTrack() })
        transport.addView(Ui.text(c, if (isPlaying) "❚❚" else "▶", 46f, Ui.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 84), Ui.dp(c, 84))
            setOnClickListener { cb.onTogglePlayPause() }
            tag = "playbtn"
        })
        transport.addView(skipButton(true) { cb.onNextTrack() })
        col.addView(transport)

        // Sleep timer (F7, B): minimal audit N15 moves it directly under
        // the transport — on the old tab screen it sat at the very bottom
        // of a long scroll, the deepest spot in the app.
        col.addView(Ui.text(c, sleepLabel, 15f, Ui.ACCENT_TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            minimumHeight = Ui.dp(c, 48) // DR-03 touch target
            setPadding(0, Ui.dp(c, 6), 0, 0)
            setOnClickListener { cb.onSleepTimerTap() }
        })

        // Info tabs as an Apple-style segmented control.
        val tabs = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            background = Ui.card(c, Ui.RADIUS_TILE, Ui.CHIP)
            setPadding(Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 18); bottomMargin = Ui.dp(c, 12) }
        }
        fun segment(label: String, selected: Boolean, onClick: () -> Unit): TextView =
            Ui.text(c, label, 14f, if (selected) Ui.TEXT else Ui.MUTED, bold = selected).apply {
                gravity = Gravity.CENTER
                if (selected) background = Ui.card(c, Ui.RADIUS_TILE, Ui.CARD)
                setPadding(0, Ui.dp(c, 8), 0, Ui.dp(c, 8))
                // DR-03: 44dp minimum touch height inside the track.
                minimumHeight = Ui.dp(c, 44)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { onClick() }
            }
        tabs.addView(segment("歌詞", showLyrics) { onToggleInfoTab(true) })
        tabs.addView(segment("プロンプト・生成情報", !showLyrics) { onToggleInfoTab(false) })
        col.addView(tabs)
        val body = if (showLyrics) {
            // Minimal audit W5/R11: the second half re-explained the edit
            // button sitting directly below. The state alone remains.
            song.lyrics.ifEmpty { "歌詞はまだ付いていません。" }
        } else {
            // Minimal audit R2: service/model used to appear twice in this
            // one sheet (under the title AND in this tab). The line under
            // the title is the canonical one (N6); this tab keeps only
            // what is unique to it — the prompt and the date made.
            buildString {
                append("プロンプト：").append(song.prompt.ifEmpty { "—" }).append("\n")
                append("作った日：").append(Ui.formatDate(song.createdAtMs))
            }
        }
        col.addView(Ui.text(c, body, 15f, Ui.TEXT))

        // R2-03: 棚の曲にも歌詞・プロンプト（サービス／モデル）を後から
        // 付け直せる導線。setSongText を UI から呼べるようにする。
        val editRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(c, 14), 0, 0)
        }
        editRow.addView(Ui.secondaryButton(c, "歌詞・プロンプトを編集") { cb.onEditSongText(song) })
        col.addView(editRow)

        // R2-01 の導線はここ（DR-10 で移設）：管理操作は再生フローの外、
        // 編集ボタンと同じ並びに置く。Minimal audit W6: the destination
        // （入れるへ戻す） is explained by the confirmation dialog, so the
        // link itself shortens to the action alone.
        col.addView(Ui.text(c, "バージョンを外す", 13f, Ui.ACCENT_TEXT).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dp(c, 48) // DR-03 touch target
            setPadding(0, Ui.dp(c, 4), 0, 0)
            setOnClickListener { cb.onUnbundleVersion(current) }
        })

        // Minimal audit D2/N2: the ambient gradient background (v0.4.0)
        // was pure decoration with no judgment sentence — it does not
        // move into the sheet. The sheet is a plain BG surface.
        return Ui.scroll(c, col)
    }

    // ---------- 入れる ----------
    fun inbox(c: Context, snap: LibrarySnapshot, cb: ScreenCallbacks): View {
        Ui.applyTheme(c)
        val col = Ui.column(c).apply {
            setBackgroundColor(Ui.BG)
            // Bar clearance comes from the host's content insets (v0.6.0).
            setPadding(Ui.dp(c, 20), Ui.dp(c, 20), Ui.dp(c, 20), Ui.dp(c, 24))
        }
        col.addView(Ui.text(c, "入れる", Ui.TYPE_DISPLAY, Ui.TEXT, bold = true))
        if (snap.pending.isEmpty()) {
            // Minimal audit W7: the second line （迷子の曲はありません)
            // only restated the first. One line is the whole message.
            col.addView(Ui.text(c, "全部棚に入ってます", Ui.TYPE_HEADLINE, Ui.TEXT, bold = true).apply {
                setPadding(0, Ui.dp(c, 14), 0, 0)
            })
            return Ui.scroll(c, col)
        }
        col.addView(Ui.text(c, "未確定 ${snap.pending.size}件", 15f, Ui.MUTED))
        for (item in snap.pending) {
            col.addView(pendingCard(c, item, snap, cb), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 14) })
        }
        return Ui.scroll(c, col)
    }

    private fun pendingCard(c: Context, item: PendingItem, snap: LibrarySnapshot, cb: ScreenCallbacks): View {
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
            setPadding(Ui.dp(c, 12), 0, 0, 0)
        }
        headTexts.addView(Ui.text(c, item.fileName, 16f, Ui.TEXT, bold = true))
        headTexts.addView(Ui.text(
            c,
            "${Ui.formatDate(item.dateMs)} ・ ${Ui.formatDuration(item.durationMs)}",
            12f, Ui.MUTED,
        ))
        head.addView(headTexts)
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
        return card
    }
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
