package com.taigashinohara.amateurmusic.ui

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.taigashinohara.amateurmusic.R
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.SongWithVersions
import com.taigashinohara.amateurmusic.data.Waveform
import com.taigashinohara.amateurmusic.playback.versionToPlay

/** What the shelf's own controls ask of the host (song and permission
 *  actions go through [ScreenCallbacks]). */
interface ShelfActions {
    fun onSearchToggle()
    fun onSearchQuery(query: String)
    fun onSortTap()
    fun onFilter(filter: ShelfFilter)
}

/** Everything the shelf is drawn from. */
data class ShelfState(
    val snap: LibrarySnapshot,
    val filter: ShelfFilter,
    val permissionAsked: Boolean,
    val hasPermission: Boolean,
    val hideResumeCard: Boolean,
    val searchOpen: Boolean,
    val searchQuery: String,
    val sort: ShelfSort,
    /** The song sounding right now (not merely loaded), if any. */
    val playingSongId: String? = null,
    val waves: WaveSource = WaveSource.None,
)

/** One row of the shelf list. [key] is its identity for DiffUtil; the data
 *  class equality decides whether the row needs rebinding. */
sealed interface ShelfItem {
    val key: String

    /** The large title with search and settings beside it. */
    data object Header : ShelfItem { override val key = "header" }

    /** First-run permission card. */
    data object PermissionAsk : ShelfItem { override val key = "permission-ask" }

    /** The small re-allow row kept after 「あとで」 / a denial. */
    data object PermissionRetry : ShelfItem { override val key = "permission-retry" }

    /** 続きから: where the last session stopped. */
    data class Resume(
        val songId: String,
        val label: String,
        val title: String,
        val uri: String,
        val wave: Waveform?,
        val fraction: Float,
    ) : ShelfItem { override val key = "resume" }

    data class Chips(val filter: ShelfFilter) : ShelfItem { override val key = "chips" }

    data class SearchBar(val query: String) : ShelfItem { override val key = "search" }

    /** The list's heading, which is also the order picker. */
    data class SortRow(val sortLabel: String, val hits: String?) : ShelfItem {
        override val key = "sort"
    }

    data class Message(val text: String) : ShelfItem { override val key = "message" }

    data class Song(
        val songId: String,
        val starred: Boolean,
        val title: String,
        val sub: String,
        val snippet: String?,
        val playing: Boolean,
        val uri: String,
        val wave: Waveform?,
    ) : ShelfItem { override val key = "song:$songId" }
}

/** The shelf's content rules: filter → search → sort, the resume card, the
 *  empty states. Pure, so the list (and its size) is testable without views. */
object ShelfItems {
    fun build(state: ShelfState): List<ShelfItem> {
        val snap = state.snap
        val items = mutableListOf<ShelfItem>(ShelfItem.Header)
        if (!state.permissionAsked) items += ShelfItem.PermissionAsk
        if (state.permissionAsked && !state.hasPermission) items += ShelfItem.PermissionRetry

        // The host hides the card once something has been played: from then on
        // the mini player says the same thing, and the song stays in the list.
        val resume = if (state.hideResumeCard) null else snap.resume
        val resumeSong = resume?.let { snap.song(it.songId) }
        val resumeVersion = resumeSong?.let { snap.versionToPlay(it.song.id) }
        if (resume != null && resumeSong != null) {
            val total = resumeVersion?.durationMs ?: 0L
            val left = (total - resume.positionMs).coerceAtLeast(0L)
            items += ShelfItem.Resume(
                songId = resumeSong.song.id,
                label = if (resume.positionMs > 0 && left > 0) {
                    "続きから ・ 残り ${Ui.formatDuration(left)}"
                } else {
                    "続きから"
                },
                title = resumeSong.song.title,
                uri = resumeVersion?.uri.orEmpty(),
                wave = resumeVersion?.let { state.waves.get(it.uri) },
                fraction = if (total > 0) resume.positionMs.toFloat() / total else 0f,
            )
        }

        items += ShelfItem.Chips(state.filter)
        if (state.searchOpen) items += ShelfItem.SearchBar(state.searchQuery)

        // The visible list is ShelfQuery's one definition (filter → search →
        // sort); the play queue is built from the same list.
        val visible = ShelfQuery.visible(snap, state.filter, state.searchQuery, state.sort)
        val searching = state.searchQuery.isNotBlank()
        if (visible.isNotEmpty() || searching) {
            items += ShelfItem.SortRow(state.sort.label, if (searching) "${visible.size}件" else null)
        }

        // Under RECENT the resume song already headlines the screen in the
        // 続き card (and in the mini player while it plays), so it is not
        // listed again directly underneath. Display-only: the queue still
        // includes it.
        val listed = if (state.filter == ShelfFilter.RECENT && !searching && resumeSong != null) {
            visible.filter { it.song.id != resumeSong.song.id }
        } else {
            visible
        }
        if (listed.isEmpty()) {
            if (searching) {
                items += ShelfItem.Message("「${state.searchQuery.trim()}」は見つかりませんでした")
            } else if (resumeSong == null || state.filter != ShelfFilter.RECENT) {
                // With a resume card on screen the shelf is not empty.
                items += ShelfItem.Message("ここにはまだ何もありません")
            }
        } else {
            for (swv in listed) items += songItem(state, swv)
        }
        return items
    }

    private fun songItem(state: ShelfState, swv: SongWithVersions): ShelfItem.Song {
        val version = state.snap.versionToPlay(swv.song.id)
        val sub = listOf(
            Ui.shortDate(swv.song.createdAtMs),
            version?.let { Ui.formatDuration(it.durationMs) } ?: "",
            if (swv.versions.size > 1) "${swv.versions.size}バージョン" else "",
        ).filter { it.isNotEmpty() }.joinToString(" ・ ")
        val query = state.searchQuery
        val snippet = if (query.isNotBlank()) ShelfQuery.matchSnippet(swv.song, query) else null
        return ShelfItem.Song(
            songId = swv.song.id,
            starred = swv.song.starred,
            title = swv.song.title,
            sub = sub,
            snippet = snippet?.takeIf { it.isNotBlank() },
            playing = state.playingSongId == swv.song.id,
            uri = version?.uri.orEmpty(),
            wave = version?.let { state.waves.get(it.uri) },
        )
    }
}

/**
 * The shelf tab: one RecyclerView that lives as long as the activity. State
 * changes submit a new item list and DiffUtil updates just the rows that
 * differ — scroll position, the search field (focus, cursor, IME) and the
 * large title's collapse all persist because nothing is rebuilt around them.
 */
class ShelfList(
    private val c: Context,
    private val cb: ScreenCallbacks,
    private val actions: ShelfActions,
) {
    private val adapter = ShelfAdapter()
    private val layoutManager = LinearLayoutManager(c)

    val view: RecyclerView = newListView(c, 20, 20, 20, 24).apply {
        layoutManager = this@ShelfList.layoutManager
        adapter = this@ShelfList.adapter
    }

    private var waves: WaveSource = WaveSource.None

    /** The large title's current size (30sp → 22sp over the first 48dp of
     *  scrolling, in half-sp steps). A holder bound later starts from it. */
    private var titleSp = Ui.TYPE_DISPLAY

    /** Set when the user just opened the search: the new field takes focus
     *  (and the keyboard) when its row is bound. */
    private var focusSearchOnBind = false

    init {
        view.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                syncTitleSize()
            }
        })
    }

    fun update(state: ShelfState, focusSearch: Boolean = false) {
        Ui.applyTheme(c)
        view.setBackgroundColor(Ui.BG)
        waves = state.waves
        if (focusSearch) focusSearchOnBind = true
        adapter.submitList(ShelfItems.build(state))
    }

    /** The items currently shown (after the last diff has landed). */
    val items: List<ShelfItem> get() = adapter.currentList

    /** How many song-row Views have ever been created (tests: a 1,000-song
     *  shelf must create about a screenful, not a thousand). */
    internal var createdSongRows = 0
        private set

    /**
     * Large-title collapse (Apple Music "Library" style): as the shelf
     * scrolls, the title shrinks toward a compact size. The type itself
     * shrinks (not a scale transform) so the layout follows and the content
     * packs up against it; half-sp quantization keeps layout passes to a
     * handful per collapse instead of one per scroll frame.
     */
    private fun syncTitleSize() {
        val header = layoutManager.findViewByPosition(0)
        val scrollY = if (header != null) {
            view.paddingTop - layoutManager.getDecoratedTop(header)
        } else {
            Int.MAX_VALUE // the header is scrolled out: fully collapsed
        }
        val f = (scrollY.toFloat() / Ui.dp(c, 48)).coerceIn(0f, 1f)
        val quantized = kotlin.math.round((Ui.TYPE_DISPLAY - 8f * f) * 2f) / 2f
        if (quantized != titleSp) {
            titleSp = quantized
            (view.findViewHolderForAdapterPosition(0) as? HeaderHolder)?.title
                ?.setTextSize(TypedValue.COMPLEX_UNIT_SP, quantized)
        }
    }

    private inner class HeaderHolder(root: LinearLayout, val title: TextView) :
        RecyclerView.ViewHolder(root)

    private inner class SearchHolder(
        root: LinearLayout,
        val field: EditText,
        val clear: View,
    ) : RecyclerView.ViewHolder(root) {
        /** True while the host's text is being written into the field, so
         *  that echo is not reported back as typing. */
        var echo = false

        fun bind(item: ShelfItem.SearchBar) {
            // Only write when it differs: while the user types, the field
            // already holds the query, so focus and cursor are untouched.
            if (field.text.toString() != item.query) {
                echo = true
                field.setText(item.query)
                field.setSelection(field.text.length)
                echo = false
            }
            clear.visibility = if (item.query.isNotEmpty()) View.VISIBLE else View.GONE
            if (focusSearchOnBind) {
                focusSearchOnBind = false
                field.post {
                    field.requestFocus()
                    field.setSelection(field.text.length)
                    val imm = c.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
                }
            }
        }
    }

    private inner class SongHolder(
        val root: LinearLayout,
        val tile: WaveTile,
        val title: TextView,
        val star: View,
        val sub: TextView,
        val snippet: TextView,
    ) : RecyclerView.ViewHolder(root) {
        var songId: String = ""

        fun bind(item: ShelfItem.Song) {
            songId = item.songId
            tile.bind(item.songId, item.wave)
            if (item.wave == null && item.uri.isNotEmpty()) waves.request(item.uri)
            title.text = item.title
            title.setTextColor(if (item.playing) Ui.LIVE else Ui.TEXT)
            ViewCompat.setStateDescription(root, if (item.playing) "再生中" else null)
            star.visibility = if (item.starred) View.VISIBLE else View.GONE
            sub.text = item.sub
            snippet.visibility = if (item.snippet != null) View.VISIBLE else View.GONE
            snippet.text = item.snippet ?: ""
        }
    }

    private inner class ShelfAdapter :
        ListAdapter<ShelfItem, RecyclerView.ViewHolder>(listDiffConfig<ShelfItem> { it.key }) {

        override fun getItemViewType(position: Int): Int = when (getItem(position)) {
            is ShelfItem.Header -> TYPE_HEADER
            is ShelfItem.SearchBar -> TYPE_SEARCH
            is ShelfItem.Song -> TYPE_SONG
            else -> TYPE_FRAME
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            when (viewType) {
                TYPE_HEADER -> createHeader()
                TYPE_SEARCH -> createSearch()
                TYPE_SONG -> createSong()
                else -> newFrameHolder(c)
            }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = getItem(position)) {
                is ShelfItem.Header -> (holder as HeaderHolder).title
                    .setTextSize(TypedValue.COMPLEX_UNIT_SP, titleSp)
                is ShelfItem.SearchBar -> (holder as SearchHolder).bind(item)
                is ShelfItem.Song -> (holder as SongHolder).bind(item)
                else -> bindFrame(holder as FrameHolder, item)
            }
        }
    }

    // ---------- holders ----------

    private fun createHeader(): HeaderHolder {
        val col = Ui.column(c).apply {
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        val bar = Ui.row(c)
        val title = Ui.line(c, "棚", Ui.TYPE_DISPLAY, Ui.TEXT, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            ViewCompat.setAccessibilityHeading(this, true)
        }
        bar.addView(title)
        bar.addView(Ui.iconButton(c, R.drawable.ic_search, "検索") { actions.onSearchToggle() })
        // Pulled right so the icon, not its touch area, meets the margin.
        bar.addView(
            Ui.iconButton(c, R.drawable.ic_settings, "設定") { cb.onPermissionSettings() },
            LinearLayout.LayoutParams(Ui.dp(c, 48), Ui.dp(c, 48)).apply { marginEnd = -Ui.dp(c, 12) },
        )
        bar.clipChildren = false
        col.clipChildren = false
        col.addView(bar)
        return HeaderHolder(col, title)
    }

    private fun createSearch(): SearchHolder {
        val bar = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.card(c, Ui.RADIUS_TILE, Ui.SURFACE)
            setPadding(Ui.dp(c, 12), 0, 0, 0)
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(c, 8) }
        }
        bar.addView(ImageView(c).apply {
            setImageDrawable(Ui.icon(c, R.drawable.ic_search, Ui.MUTED))
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 20), Ui.dp(c, 20)).apply {
                marginEnd = Ui.dp(c, 8)
            }
        })
        val field = EditText(c).apply {
            tag = "searchfield"
            hint = "曲名・歌詞・プロンプトで検索"
            setSingleLine(true)
            textSize = Ui.TYPE_BODY
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.MUTED)
            background = null
            setPadding(0, Ui.dp(c, 10), 0, Ui.dp(c, 10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        bar.addView(field)
        val clear = Ui.iconButton(c, R.drawable.ic_close, "検索をクリア", Ui.MUTED, iconDp = 20) {
            field.setText("")
            field.requestFocus()
        }.apply { visibility = View.GONE }
        bar.addView(clear)
        val holder = SearchHolder(bar, field, clear)
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, n: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, n: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!holder.echo) actions.onSearchQuery(s?.toString() ?: "")
            }
        })
        return holder
    }

    /** Song tile + title (with its star) + one quiet line + menu. Created
     *  once per holder, then only re-bound. */
    private fun createSong(): SongHolder {
        createdSongRows++
        val row = Ui.row(c).apply {
            minimumHeight = Ui.dp(c, 72)
            setPadding(0, Ui.dp(c, 8), 0, Ui.dp(c, 8))
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            clipChildren = false
            Motion.pressable(this, Ui.RADIUS_TILE)
        }
        val tile = WaveTile(c)
        row.addView(tile, LinearLayout.LayoutParams(Ui.dp(c, 52), Ui.dp(c, 52)))
        val texts = Ui.column(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(Ui.dp(c, 12), 0, Ui.dp(c, 4), 0)
        }
        // The row wraps its content, so the weighted title only ever shrinks:
        // the star sits right after a short title and stays visible next to a
        // long one.
        val titleRow = Ui.row(c)
        val title = Ui.line(c, "", Ui.TYPE_BODY, Ui.TEXT, bold = true)
        titleRow.addView(title, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
        ))
        val star = ImageView(c).apply {
            setImageDrawable(Ui.icon(c, R.drawable.ic_star_filled))
            contentDescription = "残す曲"
        }
        titleRow.addView(star, LinearLayout.LayoutParams(Ui.dp(c, 16), Ui.dp(c, 16)).apply {
            marginStart = Ui.dp(c, 6)
        })
        texts.addView(titleRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        val sub = Ui.line(c, "", Ui.TYPE_CAPTION, Ui.MUTED)
        texts.addView(sub)
        val snippet = Ui.line(c, "", Ui.TYPE_CAPTION, Ui.TEXT)
        texts.addView(snippet)
        row.addView(texts)
        val menu = Ui.iconButton(c, R.drawable.ic_more, "曲メニュー", Ui.MUTED) {}
        row.addView(menu, LinearLayout.LayoutParams(Ui.dp(c, 48), Ui.dp(c, 48)).apply {
            marginEnd = -Ui.dp(c, 12)
        })
        val holder = SongHolder(row, tile, title, star, sub, snippet)
        row.setOnClickListener { cb.onPlaySong(holder.songId) }
        row.setOnLongClickListener { v ->
            Motion.haptic(v, Motion.Haptic.LONG_PRESS)
            cb.onSongLongPress(holder.songId)
            true
        }
        menu.setOnClickListener { cb.onSongLongPress(holder.songId) }
        return holder
    }

    // ---------- low-volume rows (rebuilt when their data changes) ----------

    private fun bindFrame(holder: FrameHolder, item: ShelfItem) {
        when (item) {
            is ShelfItem.PermissionAsk -> holder.show(permissionCard(), Ui.dp(c, 18))
            is ShelfItem.PermissionRetry -> holder.show(permissionRetryRow(), Ui.dp(c, 18))
            is ShelfItem.Resume -> holder.show(resumeCard(item), Ui.dp(c, 16))
            is ShelfItem.Chips -> holder.show(chipRow(item.filter))
            is ShelfItem.SortRow -> holder.show(sortRow(item))
            is ShelfItem.Message -> holder.show(
                Ui.text(c, item.text, Ui.TYPE_LABEL, Ui.MUTED), Ui.dp(c, 8),
            )
            else -> Unit
        }
    }

    private fun permissionCard(): View {
        val card = Ui.column(c).apply {
            background = Ui.card(c, Ui.RADIUS_CARD, Ui.SURFACE)
            setPadding(Ui.dp(c, 18), Ui.dp(c, 16), Ui.dp(c, 18), Ui.dp(c, 16))
        }
        card.addView(Ui.text(c, "ダウンロードした曲を、自動で棚に入れます（許可は1回だけ）", Ui.TYPE_BODY, Ui.TEXT, bold = true))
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
        return card
    }

    /** After 「あとで」 / a denial the way back in stays on the shelf as a
     *  small re-allow row. */
    private fun permissionRetryRow(): View {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.card(c, Ui.RADIUS_CARD, Ui.SURFACE)
            setPadding(Ui.dp(c, 18), Ui.dp(c, 12), Ui.dp(c, 18), Ui.dp(c, 12))
        }
        row.addView(Ui.text(c, "取り込みは止まっています", Ui.TYPE_SUB, Ui.TEXT, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(Ui.primaryButton(c, "許可する") { cb.onPermissionAllow() })
        return row
    }

    /** 続きから: the shelf's one lead. The play button plays; the rest of the
     *  card opens the player sheet. */
    private fun resumeCard(item: ShelfItem.Resume): View {
        if (item.wave == null && item.uri.isNotEmpty()) waves.request(item.uri)
        val card = Ui.column(c).apply {
            background = Ui.card(c, Ui.RADIUS_CARD, Ui.SURFACE)
            setPadding(Ui.dp(c, 16), Ui.dp(c, 16), Ui.dp(c, 16), Ui.dp(c, 16))
            tag = "resumecard"
            Motion.pressable(this, Ui.RADIUS_CARD)
            setOnClickListener { cb.onOpenNow() }
        }
        val top = Ui.row(c)
        val texts = Ui.column(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(0, 0, Ui.dp(c, 12), 0)
        }
        texts.addView(Ui.line(c, item.label, Ui.TYPE_CAPTION, Ui.MUTED))
        texts.addView(Ui.line(c, item.title, Ui.TYPE_HEADLINE, Ui.TEXT, bold = true))
        top.addView(texts)
        top.addView(Ui.playButton(c, playing = false, sizeDp = 48) { cb.onPlaySong(item.songId) }.apply {
            contentDescription = "続きから再生"
            tag = "resumeplay"
        })
        card.addView(top)
        card.addView(
            WaveView(c).apply {
                wave = item.wave
                fraction = item.fraction
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 48)).apply {
                topMargin = Ui.dp(c, 12)
            },
        )
        return card
    }

    /** Filters: exactly three (the chip set is fixed by the concept). */
    private fun chipRow(filter: ShelfFilter): View {
        val chips = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(c, 16), 0, Ui.dp(c, 8))
        }
        val gap = Ui.dp(c, 8)
        fun params(withEndGap: Boolean) = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { if (withEndGap) marginEnd = gap }
        chips.addView(
            Ui.chip(c, "すべて", filter == ShelfFilter.RECENT) { actions.onFilter(ShelfFilter.RECENT) },
            params(true),
        )
        chips.addView(
            Ui.chip(c, "残す曲", filter == ShelfFilter.STARRED) { actions.onFilter(ShelfFilter.STARRED) },
            params(true),
        )
        chips.addView(
            Ui.chip(c, "まだ聞いてない", filter == ShelfFilter.UNHEARD) { actions.onFilter(ShelfFilter.UNHEARD) },
            params(false),
        )
        return HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        }
    }

    /** 「新しい順 ⌄」: the heading says the order, tapping it changes it. */
    private fun sortRow(item: ShelfItem.SortRow): View {
        val row = Ui.row(c)
        val picker = Ui.row(c).apply {
            minimumHeight = Ui.dp(c, 48)
            contentDescription = "並び替え：${item.sortLabel}"
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { actions.onSortTap() }
        }
        picker.addView(Ui.text(c, item.sortLabel, Ui.TYPE_HEADLINE, Ui.TEXT, bold = true))
        picker.addView(ImageView(c).apply {
            setImageDrawable(Ui.icon(c, R.drawable.ic_chevron_down))
        }, LinearLayout.LayoutParams(Ui.dp(c, 20), Ui.dp(c, 20)).apply { marginStart = Ui.dp(c, 4) })
        row.addView(picker)
        if (item.hits != null) {
            row.addView(Ui.text(c, item.hits, Ui.TYPE_LABEL, Ui.MUTED).apply {
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
        }
        return row
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_SEARCH = 1
        const val TYPE_SONG = 2
        const val TYPE_FRAME = 3
    }
}
