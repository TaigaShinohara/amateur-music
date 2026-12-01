package com.taigashinohara.amateurmusic.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.PendingItem
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.data.SongWithVersions
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Callbacks from the three screens back to the host activity. */
interface ScreenCallbacks {
    fun onPlaySong(songId: String)
    fun onOpenNow()
    fun onTogglePlayPause()
    fun onSelectVersion(versionId: String)
    fun onToggleStar(songId: String)
    fun onSeekTo(positionMs: Long)
    fun onSleepTimerTap()
    fun onPermissionAllow()
    fun onPermissionLater()
    fun onPastePending(item: PendingItem)
    fun onResolvePending(item: PendingItem, targetSongId: String?)
}

enum class ShelfFilter { RECENT, STARRED, UNHEARD }

object Ui {
    const val BG = 0xFFFAF7F2.toInt()
    const val CARD = 0xFFFFFFFF.toInt()
    const val TEXT = 0xFF212121.toInt()
    const val MUTED = 0xFF757575.toInt()
    const val ACCENT = 0xFFC2185B.toInt()
    const val ACCENT_BG = 0xFFFCE7F1.toInt()
    const val CHIP = 0xFFEFEBE9.toInt()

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

    fun chip(c: Context, label: String, selected: Boolean, onClick: () -> Unit): TextView =
        text(c, label, 14f, if (selected) Color.WHITE else TEXT, bold = selected).apply {
            background = card(c, 999, if (selected) ACCENT else CHIP)
            setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8))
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
        onFilter: (ShelfFilter) -> Unit,
        cb: ScreenCallbacks,
    ): View {
        val col = Ui.column(c).apply {
            setPadding(Ui.dp(c, 20), Ui.dp(c, 16), Ui.dp(c, 20), Ui.dp(c, 96))
        }
        col.addView(Ui.text(c, "アマチュアミュージック", 22f, Ui.TEXT, bold = true))
        col.addView(Ui.text(c, "自分の生成曲の棚", 13f, Ui.MUTED))

        if (!permissionAsked) {
            val card = Ui.column(c).apply {
                background = Ui.card(c, 16, Ui.ACCENT_BG)
                setPadding(Ui.dp(c, 16), Ui.dp(c, 14), Ui.dp(c, 16), Ui.dp(c, 14))
            }
            card.addView(Ui.text(c, "ダウンロードした曲を、自動で棚に入れます", 15f, Ui.TEXT, bold = true))
            card.addView(Ui.text(c, "置き場へのアクセスを1回だけ許可してください。あとからでもできます。", 13f, Ui.MUTED))
            val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(Button(c).apply {
                text = "許可する"
                setOnClickListener { cb.onPermissionAllow() }
            })
            row.addView(Button(c).apply {
                text = "あとで"
                setOnClickListener { cb.onPermissionLater() }
            })
            card.addView(row)
            col.addView(card, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 14) })
        }

        // 続き (resume) — the hero of the shelf.
        val resume = snap.resume
        val resumeSong = resume?.let { snap.song(it.songId) }
        if (resume != null && resumeSong != null) {
            val v = resumeSong.versions.firstOrNull { it.id == resume.versionId } ?: resumeSong.versions.firstOrNull()
            val card = Ui.column(c).apply {
                background = Ui.card(c, 20, Ui.ACCENT_BG)
                setPadding(Ui.dp(c, 18), Ui.dp(c, 16), Ui.dp(c, 18), Ui.dp(c, 16))
                setOnClickListener { cb.onPlaySong(resumeSong.song.id) }
            }
            card.addView(Ui.text(c, if (resume.positionMs > 0) "続きから" else "続き", 13f, Ui.ACCENT, bold = true))
            card.addView(Ui.text(c, resumeSong.song.title, 19f, Ui.TEXT, bold = true))
            val meta = listOf(
                Ui.formatDate(resumeSong.song.createdAtMs),
                v?.let { Ui.formatDuration(it.durationMs) } ?: "",
                Ui.firstLyricLine(resumeSong.song),
            ).filter { it.isNotEmpty() }.joinToString(" ・ ")
            card.addView(Ui.text(c, meta, 13f, Ui.MUTED))
            card.addView(Ui.text(c, "▶ 聞く", 16f, Ui.ACCENT, bold = true))
            col.addView(card, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 16) })
        }

        // Filters: exactly three.
        val chips = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(c, 16), 0, Ui.dp(c, 8))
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
        if (filtered.isEmpty()) {
            col.addView(Ui.text(c, "ここにはまだ何もありません", 14f, Ui.MUTED))
        }
        for (swv in filtered) {
            col.addView(songRow(c, swv, cb), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 8) })
        }
        return Ui.scroll(c, col)
    }

    private fun songRow(c: Context, swv: SongWithVersions, cb: ScreenCallbacks): View {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.card(c, 14, Ui.CARD)
            setPadding(Ui.dp(c, 14), Ui.dp(c, 12), Ui.dp(c, 14), Ui.dp(c, 12))
            setOnClickListener { cb.onPlaySong(swv.song.id) }
        }
        val swatch = View(c).apply {
            background = Ui.card(c, 8, Ui.ACCENT_BG)
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 40), Ui.dp(c, 40))
        }
        row.addView(swatch)
        val texts = Ui.column(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(Ui.dp(c, 12), 0, 0, 0)
        }
        val title = if (swv.song.starred) "★ ${swv.song.title}" else swv.song.title
        texts.addView(Ui.text(c, title, 16f, Ui.TEXT, bold = true))
        val sub = listOf(
            Ui.formatDate(swv.song.createdAtMs),
            swv.versions.firstOrNull()?.let { Ui.formatDuration(it.durationMs) } ?: "",
            Ui.firstLyricLine(swv.song),
        ).filter { it.isNotEmpty() }.joinToString(" ・ ")
        texts.addView(Ui.text(c, sub, 12f, Ui.MUTED))
        row.addView(texts)
        val badges = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        for (v in swv.versions) {
            badges.addView(Ui.text(c, v.label, 11f, Ui.ACCENT, bold = true).apply {
                background = Ui.card(c, 999, Ui.ACCENT_BG)
                setPadding(Ui.dp(c, 7), Ui.dp(c, 3), Ui.dp(c, 7), Ui.dp(c, 3))
            })
        }
        row.addView(badges)
        return row
    }

    // ---------- いま ----------
    fun now(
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
        val col = Ui.column(c).apply {
            setPadding(Ui.dp(c, 20), Ui.dp(c, 16), Ui.dp(c, 20), Ui.dp(c, 96))
        }
        val current = currentVersionId?.let { snap.version(it) }
        val song = current?.let { snap.song(it.songId) }?.song ?: snap.resume?.let { snap.song(it.songId) }?.song
        if (song == null || current == null) {
            col.addView(Ui.text(c, "まだ何も聞いていません", 18f, Ui.TEXT, bold = true))
            col.addView(Ui.text(c, "棚から曲を選ぶと、ここで聞けます。", 14f, Ui.MUTED))
            return Ui.scroll(c, col)
        }
        val swv = snap.song(song.id)!!
        val header = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(Ui.text(c, song.title, 21f, Ui.TEXT, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(Ui.text(c, if (song.starred) "★" else "☆", 28f, Ui.ACCENT).apply {
            setOnClickListener { cb.onToggleStar(song.id) }
        })
        col.addView(header)
        col.addView(Ui.text(c, Ui.formatDate(song.createdAtMs), 13f, Ui.MUTED))

        // Version switch chips.
        val vrow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(c, 12), 0, 0)
        }
        for (v in swv.versions) {
            vrow.addView(Ui.chip(c, v.label, v.id == current.id) { cb.onSelectVersion(v.id) })
        }
        col.addView(vrow)

        // The one big play button.
        val play = Ui.text(c, if (isPlaying) "❚❚" else "▶", 44f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Ui.ACCENT)
            }
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 104), Ui.dp(c, 104)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = Ui.dp(c, 24)
                bottomMargin = Ui.dp(c, 16)
            }
            setOnClickListener { cb.onTogglePlayPause() }
            tag = "playbtn"
        }
        col.addView(play)

        val seek = SeekBar(c).apply {
            tag = "seek"
            max = (current.durationMs.coerceAtLeast(1)).toInt()
            progress = positionMs.toInt().coerceIn(0, max)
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
        col.addView(Ui.text(c, "残り ${Ui.formatDuration(remain.coerceAtLeast(0))}", 13f, Ui.MUTED).apply {
            tag = "remain"
        })

        // Info tabs: 歌詞 / プロンプト・生成情報
        val tabs = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(c, 16), 0, Ui.dp(c, 8))
        }
        tabs.addView(Ui.chip(c, "歌詞", showLyrics) { onToggleInfoTab(true) })
        tabs.addView(Ui.chip(c, "プロンプト・生成情報", !showLyrics) { onToggleInfoTab(false) })
        col.addView(tabs)
        val body = if (showLyrics) {
            song.lyrics.ifEmpty { "歌詞はまだ付いていません。「入れる」で貼れます。" }
        } else {
            buildString {
                append("プロンプト：").append(song.prompt.ifEmpty { "—" }).append("\n")
                append("サービス：").append(song.service.ifEmpty { "—" }).append("\n")
                append("モデル：").append(song.model.ifEmpty { "—" }).append("\n")
                append("作った日：").append(Ui.formatDate(song.createdAtMs))
            }
        }
        col.addView(Ui.text(c, body, 15f, Ui.TEXT))

        col.addView(Ui.text(c, sleepLabel, 14f, Ui.ACCENT).apply {
            setPadding(0, Ui.dp(c, 20), 0, 0)
            setOnClickListener { cb.onSleepTimerTap() }
        })
        return Ui.scroll(c, col)
    }

    // ---------- 入れる ----------
    fun inbox(c: Context, snap: LibrarySnapshot, cb: ScreenCallbacks): View {
        val col = Ui.column(c).apply {
            setPadding(Ui.dp(c, 20), Ui.dp(c, 16), Ui.dp(c, 20), Ui.dp(c, 96))
        }
        if (snap.pending.isEmpty()) {
            col.addView(Ui.text(c, "全部棚に入ってます", 19f, Ui.TEXT, bold = true))
            col.addView(Ui.text(c, "迷子の曲はありません。", 14f, Ui.MUTED))
            return Ui.scroll(c, col)
        }
        col.addView(Ui.text(c, "未確定 ${snap.pending.size}件", 19f, Ui.TEXT, bold = true))
        for (item in snap.pending) {
            col.addView(pendingCard(c, item, snap, cb), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 12) })
        }
        return Ui.scroll(c, col)
    }

    private fun pendingCard(c: Context, item: PendingItem, snap: LibrarySnapshot, cb: ScreenCallbacks): View {
        val card = Ui.column(c).apply {
            background = Ui.card(c, 16, Ui.CARD)
            setPadding(Ui.dp(c, 16), Ui.dp(c, 14), Ui.dp(c, 16), Ui.dp(c, 14))
        }
        card.addView(Ui.text(c, item.fileName, 16f, Ui.TEXT, bold = true))
        card.addView(Ui.text(
            c,
            "${Ui.formatDate(item.dateMs)} ・ ${Ui.formatDuration(item.durationMs)}",
            12f, Ui.MUTED,
        ))
        card.addView(Ui.text(c, "束ね先", 13f, Ui.MUTED).apply {
            setPadding(0, Ui.dp(c, 10), 0, Ui.dp(c, 4))
        })
        val labels = listOf("新しい曲として棚へ") + snap.songs.map { it.song.title }
        val spinner = Spinner(c).apply {
            adapter = ArrayAdapter(c, android.R.layout.simple_spinner_dropdown_item, labels)
        }
        card.addView(spinner)
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Button(c).apply {
            text = "歌詞・プロンプトを貼る"
            setOnClickListener { cb.onPastePending(item) }
        })
        row.addView(Button(c).apply {
            text = "棚へ送る"
            setOnClickListener {
                val idx = spinner.selectedItemPosition
                val target = if (idx <= 0) null else snap.songs.getOrNull(idx - 1)?.song?.id
                cb.onResolvePending(item, target)
            }
        })
        card.addView(row)
        return card
    }
}
