package com.taigashinohara.amateurmusic.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.taigashinohara.amateurmusic.R
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.data.SongWithVersions
import com.taigashinohara.amateurmusic.data.Waveform
import com.taigashinohara.amateurmusic.playback.LrcLine
import com.taigashinohara.amateurmusic.playback.SleepTimer

/** Everything the expanded player sheet is drawn from. */
data class SheetState(
    val song: Song,
    val swv: SongWithVersions,
    val current: SongVersion,
    val isPlaying: Boolean,
    val positionMs: Long,
    /** 0 歌詞 / 1 つぎ (queue + history) / 2 作った時. */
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
    /** The file's embedded jacket when one was extracted. */
    val artworkBitmap: Bitmap?,
    /** Parsed LRC lines when the lyrics carry timestamps; null renders the
     *  lyrics as static text. */
    val lrcLines: List<LrcLine>?,
    val lrcIndex: Int,
    val waves: WaveSource = WaveSource.None,
)

/** One row of the sheet's single scrolling list. */
sealed interface SheetItem {
    val key: String

    /** One version of the song, as a waveform to switch to. */
    data class Lane(val version: SongVersion, val wave: Waveform?)

    /** Everything above the tab body: grabber, title, the versions'
     *  waveforms (the selected one is the seek bar), transport, utility row,
     *  segments. */
    data class TopData(
        val song: Song,
        val lanes: List<Lane>,
        /** Versions folded away behind 「ほか」 (0 = none). */
        val hiddenLanes: Int,
        val current: SongVersion,
        val isPlaying: Boolean,
        val sheetTab: Int,
        val sleepLabel: String,
        val shuffleOn: Boolean,
        val repeatMode: Int,
        val speed: Float,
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
        /** The player is sounding (the current row is marked with it). */
        val isPlaying: Boolean,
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

    /** One labelled fact about how the song was made. */
    data class Fact(val label: String, val text: String) : SheetItem {
        override val key = "fact:$label"
    }
}

object SheetItems {
    /** With more versions than this, only the selected one, the starred ones
     *  and then the newest ones (this many in all) are shown until 「ほか」 is tapped: the transport must stay on
     *  the first screen. */
    const val LANES_SHOWN = 3

    fun build(
        state: SheetState,
        playedExpanded: Boolean,
        lanesExpanded: Boolean = false,
    ): List<SheetItem> {
        val items = mutableListOf<SheetItem>()
        val newestFirst = state.swv.versions.asReversed()
        val shown = if (lanesExpanded || newestFirst.size <= LANES_SHOWN + 1) {
            newestFirst
        } else {
            val keep = newestFirst
                .sortedByDescending { if (it.id == state.current.id) 2 else if (it.starred) 1 else 0 }
                .take(LANES_SHOWN)
                .mapTo(HashSet()) { it.id }
            newestFirst.filter { it.id in keep }
        }
        items += SheetItem.Top(
            SheetItem.TopData(
                song = state.song,
                lanes = shown.map { SheetItem.Lane(it, state.waves.get(it.uri)) },
                hiddenLanes = newestFirst.size - shown.size,
                current = state.current,
                isPlaying = state.isPlaying, sheetTab = state.sheetTab,
                sleepLabel = state.sleepLabel, shuffleOn = state.shuffleOn,
                repeatMode = state.repeatMode, speed = state.speed,
                artworkBitmap = state.artworkBitmap,
            ),
            state.positionMs,
        )
        when (state.sheetTab) {
            1 -> queueItems(state, playedExpanded, items)
            2 -> {
                if (state.song.prompt.isNotBlank()) {
                    items += SheetItem.CopyRow("プロンプト", state.song.prompt)
                    items += SheetItem.Fact("プロンプト", state.song.prompt)
                }
                items += SheetItem.Fact("作った日", Ui.formatDate(state.song.createdAtMs))
                if (state.current.fileName.isNotBlank()) {
                    items += SheetItem.Fact("ファイル", state.current.fileName)
                }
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
                        state.song.lyrics.ifEmpty { "歌詞はまだありません" },
                    )
                }
            }
        }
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
                return SheetItem.QueueRow(e, state.reorderEnabled, state.isPlaying, n)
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
 * controls are the first row, the tab body (lyrics lines / queue / how it
 * was made) follows as individual rows. Queue edits, a changed sung
 * lyrics line or a toggled 再生済み block touch only their own rows; the
 * sheet's scroll position survives every update.
 */
class SheetList(
    private val c: Context,
    private val cb: ScreenCallbacks,
) {
    private val adapter = SheetAdapter()
    private val layoutManager = LinearLayoutManager(c)

    val view: RecyclerView = newListView(c, 20, 8, 20, 24).apply {
        layoutManager = this@SheetList.layoutManager
        adapter = this@SheetList.adapter
    }

    private var lastState: SheetState? = null

    /** 再生済み block open? Collapsed again whenever the sheet is closed. */
    private var playedExpanded = false

    /** 「ほか」 versions shown? Folded again whenever the sheet is closed. */
    private var lanesExpanded = false

    /** Where the list was scrolled when the sheet last closed: the first
     *  visible row and its offset from the top. Re-applied when the next
     *  opening's rows land. */
    private var savedScroll: Pair<Int, Int>? = null

    fun update(state: SheetState, onCommitted: () -> Unit = {}) {
        Ui.applyTheme(c)
        view.setBackgroundColor(Ui.BG)
        lastState = state
        val restore = savedScroll
        adapter.submitList(SheetItems.build(state, playedExpanded, lanesExpanded)) {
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
        lanesExpanded = false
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
                TYPE_LRC -> LrcHolder(Ui.text(c, "", Ui.TYPE_TITLE, Ui.MUTED, bold = true).apply {
                    setTextIsSelectable(true)
                    setPadding(0, Ui.dp(c, 6), 0, Ui.dp(c, 6))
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
            is SheetItem.LyricsText -> holder.show(
                if (lastState?.song?.lyrics.isNullOrBlank()) {
                    Ui.text(c, item.text, Ui.TYPE_SUB, Ui.MUTED)
                } else {
                    Ui.text(c, item.text, Ui.TYPE_TITLE, Ui.TEXT, bold = true).apply {
                        setTextIsSelectable(true)
                        setLineSpacing(0f, 1.5f)
                    }
                },
            )
            is SheetItem.Fact -> holder.show(factRow(item))
            is SheetItem.QueueEmpty ->
                holder.show(Ui.text(c, "つぎの曲はまだありません", Ui.TYPE_SUB, Ui.MUTED))
            is SheetItem.PlayedToggle -> holder.show(playedToggle(item))
            is SheetItem.HistoryTitle ->
                holder.show(Ui.text(c, "最近聞いた", Ui.TYPE_HEADLINE, Ui.TEXT, bold = true).apply {
                    setPadding(0, Ui.dp(c, 18), 0, Ui.dp(c, 4))
                })
            else -> Unit
        }
    }

    // ---------- lyrics ----------

    private class LrcHolder(val text: TextView) : RecyclerView.ViewHolder(text) {
        fun bind(item: SheetItem.LrcRow) {
            text.text = item.text
            text.setTextColor(if (item.active) Ui.TEXT else Ui.MUTED)
        }
    }

    // ---------- queue ----------

    private inner class QueueHolder(
        root: LinearLayout,
        val texts: LinearLayout,
        val title: TextView,
        val sub: TextView,
        val up: View,
        val down: View,
    ) : RecyclerView.ViewHolder(root) {
        var queueIndex = 0

        fun bind(item: SheetItem.QueueRow) {
            val e = item.entry
            queueIndex = e.queueIndex
            title.text = e.title
            title.setTextColor(if (e.isCurrent && item.isPlaying) Ui.LIVE else Ui.TEXT)
            ViewCompat.setStateDescription(texts, if (e.isCurrent) "いまの曲" else null)
            sub.text = e.sub
            sub.visibility = if (e.sub.isNotEmpty()) View.VISIBLE else View.GONE
            val show = if (item.reorderEnabled) View.VISIBLE else View.GONE
            up.visibility = show
            down.visibility = show
        }
    }

    /** One queue row: clickable title block to jump & play + move / remove. */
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
            setPadding(0, Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6))
            Motion.pressable(this, Ui.RADIUS_TILE)
        }
        val title = Ui.line(c, "", Ui.TYPE_BODY, Ui.TEXT, bold = true)
        texts.addView(title)
        val sub = Ui.text(c, "", Ui.TYPE_CAPTION, Ui.MUTED).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        texts.addView(sub)
        row.addView(texts)
        fun queueButton(res: Int, label: String): View =
            Ui.iconButton(c, res, label, Ui.MUTED, iconDp = 20) {}.apply {
                layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 44), Ui.dp(c, 48))
            }
        val up = queueButton(R.drawable.ic_arrow_up, "上へ")
        val down = queueButton(R.drawable.ic_arrow_down, "下へ")
        val remove = queueButton(R.drawable.ic_close, "つぎから外す")
        row.addView(up)
        row.addView(down)
        row.addView(remove)
        val holder = QueueHolder(row, texts, title, sub, up, down)
        texts.setOnClickListener { cb.onQueueJump(holder.queueIndex) }
        up.setOnClickListener { cb.onQueueMove(holder.queueIndex, -1) }
        down.setOnClickListener { cb.onQueueMove(holder.queueIndex, +1) }
        remove.setOnClickListener { cb.onQueueRemove(holder.queueIndex) }
        return holder
    }

    private fun playedToggle(item: SheetItem.PlayedToggle): View = foldRow(
        if (item.expanded) "再生済みを隠す" else "再生済み ${item.count}曲",
        item.expanded,
    ) { togglePlayed() }

    /** A quiet row that opens or closes what follows it. */
    private fun foldRow(label: String, expanded: Boolean, onClick: () -> Unit): View =
        Ui.row(c).apply {
            minimumHeight = Ui.dp(c, 48)
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { onClick() }
            addView(Ui.text(c, label, Ui.TYPE_CAPTION, Ui.MUTED, bold = true))
            addView(ImageView(c).apply {
                setImageDrawable(Ui.icon(
                    c, if (expanded) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down, Ui.MUTED,
                ))
            }, LinearLayout.LayoutParams(Ui.dp(c, 20), Ui.dp(c, 20)))
        }

    private fun factRow(item: SheetItem.Fact): View = Ui.column(c).apply {
        setPadding(0, 0, 0, Ui.dp(c, 16))
        addView(Ui.text(c, item.label, Ui.TYPE_CAPTION, Ui.MUTED))
        addView(Ui.text(c, item.text, Ui.TYPE_BODY, Ui.TEXT).apply { setTextIsSelectable(true) })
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

    private fun copyActionRow(label: String, textToCopy: String): View = Ui.row(c).apply {
        gravity = Gravity.END
        addView(Ui.row(c).apply {
            minimumHeight = Ui.dp(c, 48)
            setPadding(Ui.dp(c, 12), 0, 0, 0)
            contentDescription = "${label}をコピー"
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { cb.onCopyText(label, textToCopy) }
            addView(ImageView(c).apply {
                setImageDrawable(Ui.icon(c, R.drawable.ic_copy, Ui.MUTED))
            }, LinearLayout.LayoutParams(Ui.dp(c, 18), Ui.dp(c, 18)))
            addView(Ui.text(c, "コピー", Ui.TYPE_CAPTION, Ui.MUTED, bold = true).apply {
                setPadding(Ui.dp(c, 4), 0, 0, 0)
            })
        })
    }

    private fun spacer(): View =
        View(c).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }

    private fun fullWidth(topDp: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = Ui.dp(c, topDp) }

    private fun buildTop(t: SheetItem.Top): View {
        val d = t.data
        val col = Ui.column(c).apply { clipChildren = false }

        // Grabber: the sheet's own handle, and a tap target — tapping the
        // grabber row closes the sheet.
        col.addView(LinearLayout(c).apply {
            gravity = Gravity.CENTER
            tag = "grabber"
            contentDescription = "閉じる"
            minimumHeight = Ui.dp(c, 48)
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { cb.onClosePlayerSheet() }
            addView(View(c).apply {
                background = Ui.card(c, Ui.RADIUS_PILL, Ui.GRABBER)
                layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 36), Ui.dp(c, 5))
            })
        }, fullWidth())
        col.addView(header(d), fullWidth())

        d.lanes.forEachIndexed { i, lane ->
            col.addView(
                if (lane.version.id == d.current.id) selectedLane(d, lane, t.positionMs)
                else otherLane(lane, compact = d.lanes.size > 2, hint = d.lanes.size == 2),
                fullWidth(if (i == 0) 16 else 4),
            )
        }
        if (d.hiddenLanes > 0) {
            col.addView(foldRow("ほか ${d.hiddenLanes}バージョン", expanded = false) {
                lanesExpanded = true
                lastState?.let { update(it) }
            }, fullWidth())
        }

        col.addView(transport(d), fullWidth(20))
        col.addView(utility(d), fullWidth(12))
        col.addView(segments(d.sheetTab), fullWidth(12).apply { bottomMargin = Ui.dp(c, 16) })
        return col
    }

    /** Jacket (only when the file has one), title, when and with what it was
     *  made, and the 「…」. */
    private fun header(d: SheetItem.TopData): View {
        val song = d.song
        val header = Ui.row(c).apply { clipChildren = false }
        if (d.artworkBitmap != null) {
            header.addView(Ui.jacket(c, d.artworkBitmap, 52).apply {
                tag = "artwork"
                (layoutParams as LinearLayout.LayoutParams).marginEnd = Ui.dp(c, 12)
            })
        }
        val texts = Ui.column(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(Ui.text(c, song.title, Ui.TYPE_TITLE, Ui.TEXT, bold = true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.1f)
            ViewCompat.setAccessibilityHeading(this, true)
        })
        val made = listOf(song.service, song.model).filter { it.isNotBlank() }.joinToString(" ")
        texts.addView(Ui.line(
            c, listOf(Ui.shortDate(song.createdAtMs), made).filter { it.isNotEmpty() }.joinToString(" ・ "),
            Ui.TYPE_LABEL, Ui.MUTED,
        ))
        header.addView(texts)
        header.addView(Ui.iconButton(c, R.drawable.ic_more, "その他の操作") {
            cb.onSheetMenu(song, d.current)
        }.apply {
            tag = "sheetmenu"
            (layoutParams as LinearLayout.LayoutParams).marginEnd = -Ui.dp(c, 12)
        })
        return header
    }

    /** The version being played: its waveform is the seek bar, and the star
     *  is for this version. Red only while it is really sounding. */
    private fun selectedLane(d: SheetItem.TopData, lane: SheetItem.Lane, positionMs: Long): View {
        val v = lane.version
        requestWave(lane)
        val total = v.durationMs.coerceAtLeast(1L)
        val time = Ui.text(c, timeLabel(positionMs, total), Ui.TYPE_CAPTION, Ui.MUTED).apply {
            tag = "elapsed"
        }
        return Ui.column(c).apply {
            background = Ui.card(c, Ui.RADIUS_CARD, Ui.SURFACE)
            setPadding(Ui.dp(c, 16), 0, Ui.dp(c, 16), Ui.dp(c, 12))
            addView(Ui.row(c).apply {
                addView(Ui.text(c, v.label, Ui.TYPE_CAPTION, Ui.TEXT, bold = true))
                addView(Ui.iconButton(
                    c, if (v.starred) R.drawable.ic_star_filled else R.drawable.ic_star,
                    if (v.starred) "${v.label}を残す曲から外す" else "${v.label}を残す曲にする",
                    iconDp = 20,
                ) {}.apply {
                    tag = "star"
                    // The star is a decision ("keep this version"): it lands
                    // with the confirm haptic, the sheet's one strong beat.
                    setOnClickListener { view ->
                        Motion.haptic(view, Motion.Haptic.CONFIRM)
                        cb.onToggleStar(v.id)
                    }
                })
                addView(spacer())
                addView(time)
            })
            // The label follows the finger, so the target time is readable
            // before the finger lifts.
            addView(WaveSeekBar(c) { ms ->
                cb.onSeekTo(ms)
                time.text = timeLabel(ms, total)
            }.apply {
                tag = "seek"
                contentDescription = "再生位置"
                max = total.toInt()
                progress = positionMs.toInt().coerceIn(0, max)
                wave = lane.wave
                colors(if (d.isPlaying) Ui.LIVE else Ui.TEXT)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 64)).apply {
                topMargin = Ui.dp(c, 4)
            })
        }
    }

    /** Another version: tap to hear it from the same place. [compact] puts
     *  label and waveform on one line when there are several. */
    private fun otherLane(lane: SheetItem.Lane, compact: Boolean, hint: Boolean): View {
        val v = lane.version
        requestWave(lane)
        val label = Ui.text(c, v.label, Ui.TYPE_CAPTION, Ui.TEXT, bold = true)
        val right = Ui.text(
            c, if (hint) "タップで聞き比べ" else Ui.formatDuration(v.durationMs), Ui.TYPE_CAPTION, Ui.MUTED,
        )
        val wave = WaveView(c).apply {
            this.wave = lane.wave
            alpha = 0.55f
        }
        // Only a mark: the star is given to the version being heard.
        val star = ImageView(c).apply {
            setImageDrawable(Ui.icon(c, R.drawable.ic_star_filled))
            visibility = if (v.starred) View.VISIBLE else View.INVISIBLE
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 16), Ui.dp(c, 16)).apply {
                marginStart = Ui.dp(c, if (compact) 0 else 6)
                marginEnd = Ui.dp(c, 8)
            }
        }
        val box = if (compact) Ui.row(c) else Ui.column(c)
        box.apply {
            minimumHeight = Ui.dp(c, 48)
            setPadding(Ui.dp(c, 16), if (compact) 0 else Ui.dp(c, 12), Ui.dp(c, 16), if (compact) 0 else Ui.dp(c, 12))
            tag = "lane-${v.id}"
            contentDescription = "${v.label}に切り替える" + if (v.starred) "、残す曲" else ""
            Motion.pressable(this, Ui.RADIUS_CARD)
            setOnClickListener { view ->
                Motion.haptic(view, Motion.Haptic.TICK)
                cb.onSelectVersion(v.id)
            }
        }
        if (compact) {
            label.minWidth = Ui.dp(c, 36)
            box.addView(label)
            box.addView(star)
            box.addView(wave, LinearLayout.LayoutParams(0, Ui.dp(c, 28), 1f))
            right.setPadding(Ui.dp(c, 12), 0, 0, 0)
            box.addView(right)
        } else {
            box.addView(Ui.row(c).apply {
                addView(label)
                addView(star)
                addView(spacer())
                addView(right)
            })
            box.addView(wave, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 56),
            ).apply { topMargin = Ui.dp(c, 4) })
        }
        return box
    }

    private fun requestWave(lane: SheetItem.Lane) {
        if (lane.wave == null) lastState?.waves?.request(lane.version.uri)
    }

    private fun transport(d: SheetItem.TopData): View {
        val row = Ui.row(c).apply { clipChildren = false }
        // A mode that is on: full-strength icon with a dot under it. Color
        // alone would not tell the two states apart.
        fun mode(res: Int, tag: String, label: String, on: Boolean, onClick: () -> Unit): View =
            Ui.iconButton(c, res, label, if (on) Ui.TEXT else Ui.MUTED) { onClick() }.apply {
                this.tag = tag
                isSelected = on
                if (on) background = DotBelow(c)
            }
        fun skip(res: Int, label: String, onClick: () -> Unit): View =
            Ui.iconButton(c, res, label, iconDp = 28) { onClick() }
        row.addView(mode(
            R.drawable.ic_shuffle, "shuffle",
            if (d.shuffleOn) "シャッフル オン" else "シャッフル オフ", d.shuffleOn,
        ) { cb.onToggleShuffle() })
        row.addView(spacer())
        row.addView(skip(R.drawable.ic_previous, "前の曲") { cb.onPreviousTrack() })
        row.addView(spacer())
        row.addView(Ui.playButton(c, d.isPlaying, 72) { cb.onTogglePlayPause() }.apply { tag = "playbtn" })
        row.addView(spacer())
        row.addView(skip(R.drawable.ic_next, "次の曲") { cb.onNextTrack() })
        row.addView(spacer())
        row.addView(mode(
            if (d.repeatMode == 1) R.drawable.ic_repeat_one else R.drawable.ic_repeat, "repeat",
            when (d.repeatMode) {
                1 -> "リピート 1曲"
                2 -> "リピート 全曲"
                else -> "リピート オフ"
            },
            d.repeatMode != 0,
        ) { cb.onToggleRepeat() })
        return row
    }

    /** ±10 seconds, speed and the sleep timer: quiet text under the
     *  transport. */
    private fun utility(d: SheetItem.TopData): View {
        val row = Ui.row(c)
        fun button(label: String, color: Int = Ui.MUTED, onClick: () -> Unit): TextView =
            Ui.text(c, label, Ui.TYPE_LABEL, color, bold = true).apply {
                gravity = Gravity.CENTER
                minimumHeight = Ui.dp(c, 48)
                minWidth = Ui.dp(c, 48)
                Motion.pressable(this, Ui.RADIUS_TILE)
                setOnClickListener { onClick() }
            }
        row.addView(button("−10秒") { cb.onSeekBy(-10_000L) }.apply {
            contentDescription = "10秒もどす"
        })
        row.addView(spacer())
        row.addView(button("${Ui.formatSpeed(d.speed)}×", if (d.speed == 1f) Ui.MUTED else Ui.TEXT) {
            cb.onSpeedTap()
        }.apply { contentDescription = "再生速度 ${Ui.formatSpeed(d.speed)}倍" })
        row.addView(spacer())
        val timerOn = d.sleepLabel != SleepTimer.OFF_LABEL
        row.addView(button(d.sleepLabel, if (timerOn) Ui.TEXT else Ui.MUTED) { cb.onSleepTimerTap() }.apply {
            tag = "sleeptimer"
            val moon = Ui.icon(c, R.drawable.ic_moon, if (timerOn) Ui.TEXT else Ui.MUTED)
            moon.setBounds(0, 0, Ui.dp(c, 18), Ui.dp(c, 18))
            setCompoundDrawables(moon, null, null, null)
            compoundDrawablePadding = Ui.dp(c, 6)
        })
        row.addView(spacer())
        row.addView(button("+10秒") { cb.onSeekBy(10_000L) }.apply { contentDescription = "10秒すすめる" })
        return row
    }

    private fun segments(selected: Int): View {
        val tabs = Ui.row(c).apply {
            background = Ui.card(c, Ui.RADIUS_TILE, Ui.SURFACE)
            setPadding(Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3))
        }
        listOf("歌詞", "つぎ", "作った時").forEachIndexed { i, label ->
            val on = i == selected
            tabs.addView(Ui.line(c, label, Ui.TYPE_LABEL, if (on) Ui.TEXT else Ui.MUTED, bold = true).apply {
                gravity = Gravity.CENTER
                isSelected = on
                if (on) background = Ui.card(c, Ui.RADIUS_TILE, Ui.SEGMENT)
                layoutParams = LinearLayout.LayoutParams(0, Ui.dp(c, 44), 1f)
                Motion.pressable(this, Ui.RADIUS_TILE)
                setOnClickListener { v ->
                    Motion.haptic(v, Motion.Haptic.TICK)
                    cb.onSheetTab(i)
                }
            })
        }
        return tabs
    }

    companion object {
        /** 「1:18 / 3:12」 */
        fun timeLabel(positionMs: Long, totalMs: Long): String =
            "${Ui.formatDuration(positionMs)} / ${Ui.formatDuration(totalMs)}"

        private const val TYPE_FRAME = 0
        private const val TYPE_LRC = 1
        private const val TYPE_QUEUE = 2
        private const val TYPE_HISTORY = 3
    }
}

/** The small dot under an icon whose mode is on. */
private class DotBelow(private val c: Context) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.TEXT }

    override fun draw(canvas: Canvas) {
        canvas.drawCircle(
            bounds.exactCenterX(), bounds.bottom - Ui.dp(c, 5).toFloat(), Ui.dp(c, 2).toFloat(), paint,
        )
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
