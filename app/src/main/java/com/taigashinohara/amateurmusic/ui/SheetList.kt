package com.taigashinohara.amateurmusic.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.data.SongWithVersions
import com.taigashinohara.amateurmusic.playback.LrcLine
import com.taigashinohara.amateurmusic.playback.SleepTimer

/** Everything the expanded player sheet is drawn from. */
data class SheetState(
    val song: Song,
    val swv: SongWithVersions,
    val current: SongVersion,
    val isPlaying: Boolean,
    val positionMs: Long,
    /** 0 歌詞 / 1 つぎ (queue + history) / 2 生成情報. */
    val sheetTab: Int,
    val sleepLabel: String,
    val queueEntries: List<QueueEntryView>,
    val historyEntries: List<HistoryEntryView>,
    val shuffleOn: Boolean,
    /** Queue ↑/↓ are shown only while list order is play order (not shuffling). */
    val reorderEnabled: Boolean,
    /** Player.REPEAT_MODE_OFF / ONE / ALL (0 / 1 / 2). */
    val repeatMode: Int,
    val speed: Float,
    val volumeMax: Int,
    val volumeLevel: Int,
    val crossfadeOn: Boolean,
    /** The file's embedded jacket when one was extracted. */
    val artworkBitmap: Bitmap?,
    /** Parsed LRC lines when the lyrics carry timestamps; null renders the
     *  lyrics as static text. */
    val lrcLines: List<LrcLine>?,
    val lrcIndex: Int,
)

/** One row of the sheet's single scrolling list. */
sealed interface SheetItem {
    val key: String

    /** Everything above the tab body: grabber, artwork, title, version chips,
     *  scrubber, transport, utility row, volume, sleep timer, segments. */
    data class TopData(
        val song: Song,
        val swv: SongWithVersions,
        val current: SongVersion,
        val isPlaying: Boolean,
        val sheetTab: Int,
        val sleepLabel: String,
        val shuffleOn: Boolean,
        val repeatMode: Int,
        val speed: Float,
        val volumeMax: Int,
        val volumeLevel: Int,
        val artworkBitmap: Bitmap?,
    )

    /** The playback position is NOT part of the row's identity: the host
     *  moves the scrubber in place every poll, so a position that merely
     *  advanced must not rebuild the header (and drop a drag in progress). */
    class Top(val data: TopData, val positionMs: Long) : SheetItem {
        override val key = "top"
        override fun equals(other: Any?): Boolean = other is Top && other.data == data
        override fun hashCode(): Int = data.hashCode()
    }

    data class CopyRow(val label: String, val text: String) : SheetItem { override val key = "copy" }

    data class LrcRow(val index: Int, val text: String, val active: Boolean) : SheetItem {
        override val key = "lrc:$index"
    }

    data class LyricsText(val text: String) : SheetItem { override val key = "lyrics-text" }

    data object QueueEmpty : SheetItem { override val key = "queue-empty" }

    data class QueueRow(
        val entry: QueueEntryView,
        val reorderEnabled: Boolean,
        /** Distinguishes the same version queued more than once. */
        val occurrence: Int,
    ) : SheetItem { override val key = "queue:${entry.versionId}#$occurrence" }

    data class PlayedToggle(val count: Int, val expanded: Boolean) : SheetItem {
        override val key = "played-toggle"
    }

    data object HistoryTitle : SheetItem { override val key = "history-title" }

    data class HistoryRow(val position: Int, val entry: HistoryEntryView) : SheetItem {
        override val key = "history:$position"
    }

    data class PromptBody(val text: String) : SheetItem { override val key = "prompt-body" }

    /** Edit, playback settings and the management links. */
    data class Footer(
        val song: Song,
        val current: SongVersion,
        val crossfadeOn: Boolean,
    ) : SheetItem { override val key = "footer" }
}

object SheetItems {
    fun build(state: SheetState, playedExpanded: Boolean): List<SheetItem> {
        val items = mutableListOf<SheetItem>()
        items += SheetItem.Top(
            SheetItem.TopData(
                song = state.song, swv = state.swv, current = state.current,
                isPlaying = state.isPlaying, sheetTab = state.sheetTab,
                sleepLabel = state.sleepLabel, shuffleOn = state.shuffleOn,
                repeatMode = state.repeatMode, speed = state.speed,
                volumeMax = state.volumeMax, volumeLevel = state.volumeLevel,
                artworkBitmap = state.artworkBitmap,
            ),
            state.positionMs,
        )
        when (state.sheetTab) {
            1 -> queueItems(state, playedExpanded, items)
            2 -> {
                if (state.song.prompt.isNotBlank()) {
                    items += SheetItem.CopyRow("プロンプト", state.song.prompt)
                }
                val body = buildString {
                    append("プロンプト：").append(state.song.prompt.ifEmpty { "—" }).append("\n")
                    append("作った日：").append(Ui.formatDate(state.song.createdAtMs))
                }
                items += SheetItem.PromptBody(body)
            }
            else -> {
                if (state.song.lyrics.isNotBlank()) {
                    items += SheetItem.CopyRow("歌詞", state.song.lyrics)
                }
                if (state.lrcLines != null) {
                    state.lrcLines.forEachIndexed { i, line ->
                        items += SheetItem.LrcRow(i, line.text, active = i == state.lrcIndex)
                    }
                } else {
                    items += SheetItem.LyricsText(
                        state.song.lyrics.ifEmpty { "歌詞はまだ付いていません。" },
                    )
                }
            }
        }
        items += SheetItem.Footer(state.song, state.current, state.crossfadeOn)
        return items
    }

    /** Queue: the current and upcoming tracks first, so 「最近聞いた」
     *  is reachable without scrolling past played ones; played tracks fold
     *  into a toggleable block. */
    private fun queueItems(state: SheetState, playedExpanded: Boolean, out: MutableList<SheetItem>) {
        val entries = state.queueEntries
        if (entries.isEmpty()) {
            out += SheetItem.QueueEmpty
        } else {
            val seen = mutableMapOf<String, Int>()
            fun row(e: QueueEntryView): SheetItem.QueueRow {
                val n = seen.merge(e.versionId, 1, Int::plus)!! - 1
                return SheetItem.QueueRow(e, state.reorderEnabled, n)
            }
            val curIdx = entries.indexOfFirst { it.isCurrent }
            val upcoming = if (curIdx > 0) entries.subList(curIdx, entries.size) else entries
            val played = if (curIdx > 0) entries.subList(0, curIdx) else emptyList()
            // Occurrence numbers follow list order, played rows first.
            val playedRows = played.map { row(it) }
            val upcomingRows = upcoming.map { row(it) }
            out += upcomingRows
            if (played.isNotEmpty()) {
                out += SheetItem.PlayedToggle(played.size, playedExpanded)
                if (playedExpanded) out += playedRows
            }
        }
        if (state.historyEntries.isNotEmpty()) {
            out += SheetItem.HistoryTitle
            state.historyEntries.forEachIndexed { i, h -> out += SheetItem.HistoryRow(i, h) }
        }
    }
}

/**
 * The expanded player sheet as ONE scrolling RecyclerView: the player
 * controls are the first row, the tab body (lyrics lines / queue / prompt)
 * follows as individual rows, then the footer. Queue edits, a changed sung
 * lyrics line or a toggled 再生済み block touch only their own rows; the
 * sheet's scroll position survives every update.
 */
class SheetList(
    private val c: Context,
    private val cb: ScreenCallbacks,
) {
    private val adapter = SheetAdapter()
    private val layoutManager = LinearLayoutManager(c)

    val view: RecyclerView = newListView(c, 24, 12, 24, 24).apply {
        layoutManager = this@SheetList.layoutManager
        adapter = this@SheetList.adapter
    }

    private var lastState: SheetState? = null

    /** 再生済み block open? Collapsed again whenever the sheet is closed. */
    private var playedExpanded = false

    /** Where the list was scrolled when the sheet last closed: the first
     *  visible row and its offset from the top. Re-applied when the next
     *  opening's rows land. */
    private var savedScroll: Pair<Int, Int>? = null

    fun update(state: SheetState, onCommitted: () -> Unit = {}) {
        Ui.applyTheme(c)
        view.setBackgroundColor(Ui.BG)
        lastState = state
        val restore = savedScroll
        adapter.submitList(SheetItems.build(state, playedExpanded)) {
            if (restore != null && savedScroll == restore) {
                savedScroll = null
                val last = adapter.itemCount - 1
                layoutManager.scrollToPositionWithOffset(restore.first.coerceIn(0, last), restore.second)
            }
            onCommitted()
        }
    }

    /** The sheet closed: drop the rows (a closed sheet holds no stale views)
     *  and remember where the list was scrolled, so that opening the sheet
     *  again continues from there. The 再生済み block starts collapsed again. */
    fun clear() {
        if (adapter.currentList.isNotEmpty()) {
            val first = layoutManager.findFirstVisibleItemPosition()
            val top = layoutManager.findViewByPosition(first)?.top
            if (first >= 0 && top != null) savedScroll = first to (top - view.paddingTop)
        }
        lastState = null
        playedExpanded = false
        adapter.submitList(emptyList())
    }

    /** The sung line moved: only the two affected rows are re-bound. */
    fun setLrcIndex(index: Int) {
        val s = lastState ?: return
        update(s.copy(lrcIndex = index))
    }

    private fun togglePlayed() {
        playedExpanded = !playedExpanded
        lastState?.let { update(it) }
    }

    /** Scrolls so lyrics line [index] sits [Ui.dp] 120dp below the top. */
    fun scrollToLrc(index: Int) {
        val pos = adapter.currentList.indexOfFirst { it is SheetItem.LrcRow && it.index == index }
        if (pos < 0) return
        val offset = Ui.dp(c, 120)
        val row = layoutManager.findViewByPosition(pos)
        if (row != null) {
            view.smoothScrollBy(0, row.top - offset)
        } else {
            layoutManager.scrollToPositionWithOffset(pos, offset)
        }
    }

    val items: List<SheetItem> get() = adapter.currentList

    // ---------- adapter ----------

    private inner class SheetAdapter :
        ListAdapter<SheetItem, RecyclerView.ViewHolder>(listDiffConfig<SheetItem> { it.key }) {

        override fun getItemViewType(position: Int): Int = when (getItem(position)) {
            is SheetItem.LrcRow -> TYPE_LRC
            is SheetItem.QueueRow -> TYPE_QUEUE
            is SheetItem.HistoryRow -> TYPE_HISTORY
            else -> TYPE_FRAME
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            when (viewType) {
                TYPE_LRC -> LrcHolder(Ui.text(c, "", Ui.TYPE_SUB, Ui.MUTED).apply {
                    setTextIsSelectable(true)
                    setPadding(0, Ui.dp(c, 3), 0, Ui.dp(c, 3))
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                })
                TYPE_QUEUE -> createQueueRow()
                TYPE_HISTORY -> createHistoryRow()
                else -> newFrameHolder(c)
            }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = getItem(position)) {
                is SheetItem.LrcRow -> (holder as LrcHolder).bind(item)
                is SheetItem.QueueRow -> (holder as QueueHolder).bind(item)
                is SheetItem.HistoryRow -> (holder as HistoryHolder).bind(item)
                else -> bindFrame(holder as FrameHolder, item)
            }
        }
    }

    private fun bindFrame(holder: FrameHolder, item: SheetItem) {
        when (item) {
            is SheetItem.Top -> holder.show(buildTop(item))
            is SheetItem.CopyRow -> holder.show(copyActionRow(item.label, item.text))
            is SheetItem.LyricsText -> holder.show(Ui.text(c, item.text, 15f, Ui.TEXT).apply {
                setTextIsSelectable(true)
            })
            is SheetItem.PromptBody -> holder.show(Ui.text(c, item.text, 15f, Ui.TEXT).apply {
                setTextIsSelectable(true)
            })
            is SheetItem.QueueEmpty ->
                holder.show(Ui.text(c, "キューはまだありません", Ui.TYPE_SUB, Ui.MUTED))
            is SheetItem.PlayedToggle -> holder.show(playedToggle(item))
            is SheetItem.HistoryTitle ->
                holder.show(Ui.text(c, "最近聞いた", Ui.TYPE_LABEL, Ui.TEXT, bold = true).apply {
                    setPadding(0, Ui.dp(c, 18), 0, Ui.dp(c, 4))
                })
            is SheetItem.Footer -> holder.show(buildFooter(item))
            else -> Unit
        }
    }

    // ---------- lyrics ----------

    private class LrcHolder(val text: TextView) : RecyclerView.ViewHolder(text) {
        fun bind(item: SheetItem.LrcRow) {
            text.text = item.text
            text.setTextColor(if (item.active) Ui.TEXT else Ui.MUTED)
            text.setTypeface(null, if (item.active) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    // ---------- queue ----------

    private inner class QueueHolder(
        root: LinearLayout,
        val texts: LinearLayout,
        val marker: TextView,
        val title: TextView,
        val sub: TextView,
        val up: TextView,
        val down: TextView,
    ) : RecyclerView.ViewHolder(root) {
        var queueIndex = 0

        fun bind(item: SheetItem.QueueRow) {
            val e = item.entry
            queueIndex = e.queueIndex
            marker.visibility = if (e.isCurrent) View.VISIBLE else View.GONE
            title.text = e.title
            title.setTextColor(if (e.isCurrent) Ui.ACCENT_TEXT else Ui.TEXT)
            sub.text = e.sub
            sub.visibility = if (e.sub.isNotEmpty()) View.VISIBLE else View.GONE
            val show = if (item.reorderEnabled) View.VISIBLE else View.GONE
            up.visibility = show
            down.visibility = show
        }
    }

    /** One queue row: clickable title block to jump & play + ↑/↓/✕. */
    private fun createQueueRow(): QueueHolder {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(c, 4), 0, Ui.dp(c, 4))
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        val texts = Ui.column(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(Ui.dp(c, 4), Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6))
            Motion.pressable(this, Ui.RADIUS_TILE)
        }
        val titleRow = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        val marker = Ui.text(c, "▶ ", Ui.TYPE_BODY, Ui.ACCENT, bold = true)
        titleRow.addView(marker)
        val title = Ui.text(c, "", Ui.TYPE_BODY, Ui.TEXT, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleRow.addView(title)
        texts.addView(titleRow)
        val sub = Ui.text(c, "", Ui.TYPE_CAPTION, Ui.MUTED).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        texts.addView(sub)
        row.addView(texts)
        fun queueButton(label: String, description: String): TextView =
            Ui.text(c, label, Ui.TYPE_BODY, Ui.MUTED, bold = true).apply {
                gravity = Gravity.CENTER
                contentDescription = description
                layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 48), Ui.dp(c, 48))
                Motion.pressable(this, -1)
            }
        val up = queueButton("↑", "上へ")
        val down = queueButton("↓", "下へ")
        val remove = queueButton("✕", "キューから外す")
        row.addView(up)
        row.addView(down)
        row.addView(remove)
        val holder = QueueHolder(row, texts, marker, title, sub, up, down)
        texts.setOnClickListener { cb.onQueueJump(holder.queueIndex) }
        up.setOnClickListener { cb.onQueueMove(holder.queueIndex, -1) }
        down.setOnClickListener { cb.onQueueMove(holder.queueIndex, +1) }
        remove.setOnClickListener { cb.onQueueRemove(holder.queueIndex) }
        return holder
    }

    private fun playedToggle(item: SheetItem.PlayedToggle): View =
        Ui.text(
            c,
            if (item.expanded) "再生済み（${item.count}曲）を隠す ▴" else "再生済み（${item.count}曲）を表示 ▾",
            Ui.TYPE_CAPTION, Ui.MUTED, bold = true,
        ).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dp(c, 48)
            setPadding(0, Ui.dp(c, 6), 0, Ui.dp(c, 4))
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { togglePlayed() }
        }

    // ---------- history ----------

    private class HistoryHolder(
        root: LinearLayout,
        val title: TextView,
        val date: TextView,
    ) : RecyclerView.ViewHolder(root) {
        var songId = ""

        fun bind(item: SheetItem.HistoryRow) {
            songId = item.entry.songId
            title.text = item.entry.title
            date.text = item.entry.dateLabel
        }
    }

    private fun createHistoryRow(): HistoryHolder {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(c, 7), 0, Ui.dp(c, 7))
            Motion.pressable(this, Ui.RADIUS_TILE)
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        val texts = Ui.column(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val title = Ui.text(c, "", Ui.TYPE_BODY, Ui.TEXT, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        texts.addView(title)
        val date = Ui.text(c, "", Ui.TYPE_CAPTION, Ui.MUTED)
        texts.addView(date)
        row.addView(texts)
        val holder = HistoryHolder(row, title, date)
        row.setOnClickListener { cb.onPlaySong(holder.songId) }
        return holder
    }

    // ---------- the player controls ----------

    private fun copyActionRow(label: String, textToCopy: String): LinearLayout =
        LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, 0, 0, Ui.dp(c, 4))
            addView(Ui.text(c, "コピー", Ui.TYPE_CAPTION, Ui.MUTED, bold = true).apply {
                gravity = Gravity.CENTER
                // Lyrics are the hero of this block. Copy is a tool, so it
                // stays in the quiet text color. The target is still 48dp.
                minimumHeight = Ui.dp(c, 48)
                setPadding(Ui.dp(c, 12), Ui.dp(c, 4), Ui.dp(c, 12), Ui.dp(c, 4))
                Motion.pressable(this, Ui.RADIUS_PILL)
                setOnClickListener { cb.onCopyText(label, textToCopy) }
            })
        }

    private fun buildTop(t: SheetItem.Top): View {
        val d = t.data
        val song = d.song
        val swv = d.swv
        val current = d.current
        val isPlaying = d.isPlaying
        val positionMs = t.positionMs
        val sheetTab = d.sheetTab
        val sleepLabel = d.sleepLabel
        val shuffleOn = d.shuffleOn
        val repeatMode = d.repeatMode
        val speed = d.speed
        val volumeMax = d.volumeMax
        val volumeLevel = d.volumeLevel
        val artworkBitmap = d.artworkBitmap
        val col = Ui.column(c)

        // Grabber: the sheet's own handle, and a tap target — tapping the
        // grabber row closes the sheet.
        val grabberRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            tag = "grabber"
            contentDescription = "再生画面を閉じる"
            minimumHeight = Ui.dp(c, 48)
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

        // Big artwork, Now Playing style. It sits slightly larger while
        // playing and settles smaller when paused (Apple Music behavior);
        // SheetController animates the transition, this sets the resting
        // state. When the file carries an embedded jacket, that picture
        // replaces the generated color tile here (and in the media
        // notification, via the MediaItem metadata).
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
        header.addView(Ui.text(
            c,
            if (song.starred) "★" else "☆",
            28f,
            if (song.starred) Ui.ACCENT else Ui.MUTED,
        ).apply {
            gravity = Gravity.CENTER
            contentDescription = if (song.starred) "お気に入りを外す" else "お気に入りにする"
            // The star glyph stays 28sp; its touch target is 48dp.
            // Red only once the song is kept. An empty star is a quiet option.
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 48), Ui.dp(c, 48))
            Motion.pressable(this, -1)
            // ★ is a decision ("keep this song"): it lands with the confirm
            // haptic, the sheet's one strong tactile beat.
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
        // (The unbundle link lives with the other song-management actions in
        // the footer, not here between the chips and the scrubber, where it
        // would cut the play flow in half.)

        // Thumbless thin scrubber, Apple Music style: strong-gray elapsed
        // fill on a mid-gray track, small gray time labels at both ends.
        // The labels are created BEFORE the bar: while dragging they follow
        // the finger (the seek listener writes them), so the target time is
        // readable before the finger lifts.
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
            // The track is SCRUB mixed toward BG (Ui.TRACK): the near-white
            // HAIRLINE would vanish against the background.
            progressBackgroundTintList = ColorStateList.valueOf(Ui.TRACK)
            thumb = null // no knob — the bar itself is the indicator
            splitTrack = false
            layoutParams = LinearLayout.LayoutParams(
                // The drawn line stays thin and centered; the touch area is
                // the full 48dp height.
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
        // play glyph / next / repeat, dark on the plain background (no red
        // circle). On = accent color, off = muted, like every mainstream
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
                contentDescription = if (forward) "次の曲" else "前の曲"
                layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 52), Ui.dp(c, 52)).apply {
                    if (forward) marginStart = Ui.dp(c, 14) else marginEnd = Ui.dp(c, 14)
                }
                setPadding(Ui.dp(c, 9), Ui.dp(c, 9), Ui.dp(c, 9), Ui.dp(c, 9))
                // Transport buttons answer the press: a round ripple behind
                // the glyph.
                Motion.pressable(this, -1)
                setOnClickListener { onClick() }
            }
        fun modeButton(drawable: Drawable, tag: String, onClick: () -> Unit): ImageView =
            ImageView(c).apply {
                setImageDrawable(drawable)
                this.tag = tag
                contentDescription = when (tag) {
                    "shuffle" -> if (shuffleOn) "シャッフル、オン" else "シャッフル、オフ"
                    "repeat" -> when (repeatMode) {
                        1 -> "リピート、1曲"
                        2 -> "リピート、すべて"
                        else -> "リピート、オフ"
                    }
                    else -> tag
                }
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

        // Utility row: ±10-second seek and the speed cycle, quiet text
        // buttons on their own line under the transport so the transport
        // keeps its five-button symmetry.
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
                minimumHeight = Ui.dp(c, 48)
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

        // Volume: the media stream's own slider (Apple Music's Now Playing
        // has one too). It drives STREAM_MUSIC directly, so it always
        // agrees with the hardware buttons.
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
            layoutParams = LinearLayout.LayoutParams(0, Ui.dp(c, 48), 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) cb.onVolumeChange(p)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        col.addView(volumeRow)

        // Sleep timer: directly under the transport, where it is reachable
        // without scrolling.
        val sleepArmed = sleepLabel != SleepTimer.label(null)
        col.addView(Ui.text(
            c,
            sleepLabel,
            Ui.TYPE_SUB,
            if (sleepArmed) Ui.ACCENT_TEXT else Ui.MUTED,
            bold = sleepArmed,
        ).apply {
            tag = "sleeptimer"
            gravity = Gravity.CENTER
            minimumHeight = Ui.dp(c, 48) // touch target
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
        return col
    }

    /** Playback settings sit above the destructive links so crossfade is easy
     *  to find without scrolling past delete. */
    private fun buildFooter(f: SheetItem.Footer): View {
        val song = f.song
        val current = f.current
        val crossfadeOn = f.crossfadeOn
        val col = Ui.column(c)

        // Any song on the shelf can get its title, lyrics and prompt
        // (service / model) added or corrected later: this is the way in.
        val editRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(c, 14), 0, 0)
        }
        editRow.addView(Ui.secondaryButton(c, "曲名・歌詞・プロンプトを編集") { cb.onEditSongText(song) })
        col.addView(editRow)

        // Playback settings sit above the destructive links so crossfade is
        // easy to find without scrolling past delete.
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
            minimumHeight = Ui.dp(c, 48) // touch target
            setPadding(Ui.dp(c, 16), 0, Ui.dp(c, 4), 0)
            Motion.pressable(this, -1)
            setOnClickListener { cb.onCrossfadeToggle() }
        })
        col.addView(fadeRow)

        // Destructive / management links sit cleanly at the bottom.
        col.addView(Ui.text(c, "バージョンを外す", Ui.TYPE_CAPTION, Ui.MUTED).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dp(c, 48) // touch target
            setPadding(0, Ui.dp(c, 10), 0, 0)
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { cb.onUnbundleVersion(current) }
        })

        col.addView(Ui.text(c, "この曲を削除", Ui.TYPE_CAPTION, Ui.MUTED).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dp(c, 48) // touch target
            setPadding(0, Ui.dp(c, 4), 0, 0)
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { cb.onDeleteSong(song) }
        })
        return col
    }

    private companion object {
        const val TYPE_FRAME = 0
        const val TYPE_LRC = 1
        const val TYPE_QUEUE = 2
        const val TYPE_HISTORY = 3
    }
}
