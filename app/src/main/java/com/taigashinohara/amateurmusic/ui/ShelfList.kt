package com.taigashinohara.amateurmusic.ui

import android.content.Context
import android.text.Editable
import android.text.TextUtils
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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.SongWithVersions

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
)

/** One row of the shelf list. [key] is its identity for DiffUtil; the data
 *  class equality decides whether the row needs rebinding. */
sealed interface ShelfItem {
    val key: String

    /** Settings gear row + the large title. */
    data object Header : ShelfItem { override val key = "header" }

    /** First-run permission card. */
    data object PermissionAsk : ShelfItem { override val key = "permission-ask" }

    /** The small re-allow row kept after 「あとで」 / a denial. */
    data object PermissionRetry : ShelfItem { override val key = "permission-retry" }

    data class Resume(
        val songId: String,
        val label: String,
        val title: String,
        val meta: String,
    ) : ShelfItem { override val key = "resume" }

    data class Chips(val filter: ShelfFilter) : ShelfItem { override val key = "chips" }

    data class SearchBar(val query: String) : ShelfItem { override val key = "search" }

    data class SortRow(
        val searchOpen: Boolean,
        val countLabel: String,
        val sortLabel: String,
    ) : ShelfItem { override val key = "sort" }

    data class SectionTitle(val text: String) : ShelfItem { override val key = "section" }

    data class Message(val text: String) : ShelfItem { override val key = "message" }

    data class Song(
        val songId: String,
        val starred: Boolean,
        val title: String,
        val sub: String,
        val snippet: String?,
        val versionCount: Int,
        /** A hairline follows every row but the last. */
        val divider: Boolean,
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

        // 続き (resume) — while the resume song is the one loaded in the
        // player (the mini player shows it) the card would say the same
        // thing twice, so the host hides it and the song stays in the list.
        val resume = if (state.hideResumeCard) null else snap.resume
        val resumeSong = resume?.let { snap.song(it.songId) }
        if (resume != null && resumeSong != null) {
            val v = resumeSong.versions.firstOrNull { it.id == resume.versionId }
                ?: resumeSong.versions.firstOrNull()
            val meta = listOf(
                Ui.formatDate(resumeSong.song.createdAtMs),
                v?.let { Ui.formatDuration(it.durationMs) } ?: "",
                Ui.firstLyricLine(resumeSong.song),
            ).filter { it.isNotEmpty() }.joinToString(" ・ ")
            items += ShelfItem.Resume(
                songId = resumeSong.song.id,
                label = if (resume.positionMs > 0) "続きから" else "続き",
                title = resumeSong.song.title,
                meta = meta,
            )
        }

        items += ShelfItem.Chips(state.filter)
        if (state.searchOpen) items += ShelfItem.SearchBar(state.searchQuery)

        // The visible list is ShelfQuery's one definition (filter → search →
        // sort); the play queue is built from the same list.
        val visible = ShelfQuery.visible(snap, state.filter, state.searchQuery, state.sort)
        val searching = state.searchQuery.isNotBlank()
        items += ShelfItem.SortRow(
            searchOpen = state.searchOpen,
            countLabel = if (searching) "${visible.size}件ヒット" else "${visible.size}曲",
            sortLabel = state.sort.label,
        )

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
            if (state.filter == ShelfFilter.RECENT && !searching) {
                items += ShelfItem.SectionTitle(state.sort.label)
            }
            listed.forEachIndexed { i, swv ->
                items += songItem(swv, state.searchQuery, divider = i < listed.lastIndex)
            }
        }
        return items
    }

    private fun songItem(swv: SongWithVersions, query: String, divider: Boolean): ShelfItem.Song {
        val sub = listOf(
            Ui.formatDate(swv.song.createdAtMs),
            swv.versions.firstOrNull()?.let { Ui.formatDuration(it.durationMs) } ?: "",
            Ui.firstLyricLine(swv.song),
        ).filter { it.isNotEmpty() }.joinToString(" ・ ")
        val snippet = if (query.isNotBlank()) ShelfQuery.matchSnippet(swv.song, query) else null
        return ShelfItem.Song(
            songId = swv.song.id,
            starred = swv.song.starred,
            title = swv.song.title,
            sub = sub,
            snippet = snippet?.takeIf { it.isNotBlank() },
            versionCount = swv.versions.size,
            divider = divider,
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

    /** The large title's current size (30sp → 22sp over the first 90dp of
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
        val f = (scrollY.toFloat() / Ui.dp(c, 90)).coerceIn(0f, 1f)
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
        val clear: TextView,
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
        val artwork: TextView,
        val star: TextView,
        val title: TextView,
        val sub: TextView,
        val snippet: TextView,
        val badge: TextView,
        val divider: View,
    ) : RecyclerView.ViewHolder(root) {
        var songId: String = ""

        fun bind(item: ShelfItem.Song) {
            songId = item.songId
            artwork.background = Ui.artworkBackground(c, item.songId)
            star.visibility = if (item.starred) View.VISIBLE else View.GONE
            title.text = item.title
            sub.text = item.sub
            snippet.visibility = if (item.snippet != null) View.VISIBLE else View.GONE
            snippet.text = item.snippet ?: ""
            badge.visibility = if (item.versionCount > 0) View.VISIBLE else View.GONE
            badge.text = "v×${item.versionCount}"
            divider.visibility = if (item.divider) View.VISIBLE else View.GONE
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
        // The gear gets its own right-aligned row ABOVE the title (the iOS
        // nav-row + large-title pattern): side by side, the gear's 48dp
        // target stole enough width that even 30sp wrapped.
        val gearRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        gearRow.addView(Ui.text(c, "⚙", 24f, Ui.MUTED).apply {
            gravity = Gravity.CENTER
            contentDescription = "設定"
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 48), Ui.dp(c, 48))
            Motion.pressable(this, -1)
            setOnClickListener { cb.onPermissionSettings() }
        })
        col.addView(gearRow)
        // 30sp at full content width: one line is guaranteed, and the
        // collapse is designed around that single line.
        val title = Ui.text(c, "アマチュアミュージック", Ui.TYPE_DISPLAY, Ui.TEXT, bold = true)
        col.addView(title)
        return HeaderHolder(col, title)
    }

    private fun createSearch(): SearchHolder {
        val bar = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.card(c, Ui.RADIUS_TILE, Ui.SURFACE)
            setPadding(Ui.dp(c, 12), Ui.dp(c, 2), Ui.dp(c, 4), Ui.dp(c, 2))
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = Ui.dp(c, 4) }
        }
        bar.addView(ImageView(c).apply {
            setImageDrawable(SearchDrawable(Ui.MUTED))
            contentDescription = "検索"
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
        val clear = Ui.text(c, "×", 18f, Ui.MUTED, bold = true).apply {
            gravity = Gravity.CENTER
            contentDescription = "検索をクリア"
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 40), Ui.dp(c, 40))
            Motion.pressable(this, -1)
            visibility = View.GONE
            setOnClickListener {
                field.setText("")
                field.requestFocus()
            }
        }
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

    /** Apple Music track row: rounded artwork + bold title + gray sub line +
     *  menu trigger. Created once per holder, then only re-bound. */
    private fun createSong(): SongHolder {
        createdSongRows++
        val root = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(c, 2), Ui.dp(c, 10), Ui.dp(c, 2), Ui.dp(c, 10))
            // Press feedback: the platform ripple, like a Music list row.
            val ta = TypedValue()
            if (c.theme.resolveAttribute(android.R.attr.selectableItemBackground, ta, true)) {
                setBackgroundResource(ta.resourceId)
            }
        }
        root.addView(row)
        val artwork = Ui.artwork(c, "", 52, Ui.RADIUS_TILE)
        row.addView(artwork)
        val texts = Ui.column(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(Ui.dp(c, 12), 0, Ui.dp(c, 6), 0)
        }
        val titleRow = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        val star = Ui.text(c, "★ ", 16f, Ui.ACCENT, bold = true)
        titleRow.addView(star)
        val title = Ui.text(c, "", 16f, Ui.TEXT, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleRow.addView(title)
        texts.addView(titleRow)
        val sub = Ui.text(c, "", 13f, Ui.MUTED).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        texts.addView(sub)
        val snippet = Ui.text(c, "", Ui.TYPE_MICRO, Ui.ACCENT_TEXT).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        texts.addView(snippet)
        row.addView(texts)
        val badge = Ui.text(c, "", Ui.TYPE_MICRO, Ui.TEXT, bold = true).apply {
            // A count, not a choice. Red stays with the selected filter and stars.
            background = Ui.card(c, Ui.RADIUS_PILL, Ui.SURFACE)
            setPadding(Ui.dp(c, 7), Ui.dp(c, 3), Ui.dp(c, 7), Ui.dp(c, 3))
        }
        row.addView(badge)
        val menu = Ui.text(c, "…", 18f, Ui.MUTED, bold = true).apply {
            gravity = Gravity.CENTER
            contentDescription = "曲メニュー"
            layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 48), Ui.dp(c, 48))
            Motion.pressable(this, -1)
        }
        row.addView(menu)
        val hairlinePx = (c.resources.displayMetrics.density * 0.5f).toInt().coerceAtLeast(1)
        val divider = View(c).apply {
            setBackgroundColor(Ui.HAIRLINE)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, hairlinePx,
            ).apply { marginStart = Ui.dp(c, 64) } // 52 artwork + 12 gap
        }
        root.addView(divider)
        val holder = SongHolder(root, artwork, star, title, sub, snippet, badge, divider)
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
            is ShelfItem.Resume -> holder.show(resumeCard(item), Ui.dp(c, 20))
            is ShelfItem.Chips -> holder.show(chipRow(item.filter))
            is ShelfItem.SortRow -> holder.show(sortRow(item))
            is ShelfItem.SectionTitle -> holder.show(
                Ui.text(c, item.text, Ui.TYPE_TITLE, Ui.TEXT, bold = true).apply {
                    setPadding(0, Ui.dp(c, 16), 0, Ui.dp(c, 2))
                },
            )
            is ShelfItem.Message -> holder.show(Ui.text(c, item.text, 14f, Ui.MUTED))
            else -> Unit
        }
    }

    private fun permissionCard(): View {
        val card = Ui.column(c).apply {
            background = Ui.card(c, Ui.RADIUS_CARD, Ui.SURFACE)
            setPadding(Ui.dp(c, 18), Ui.dp(c, 16), Ui.dp(c, 18), Ui.dp(c, 16))
        }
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
        row.addView(Ui.text(c, "取り込みは止まっています", 15f, Ui.TEXT, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(Ui.primaryButton(c, "許可する") { cb.onPermissionAllow() })
        return row
    }

    /** 続き — big grouped card; the whole card is the tap target and answers
     *  the press like a play button. */
    private fun resumeCard(item: ShelfItem.Resume): View {
        val card = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.card(c, Ui.RADIUS_CARD, Ui.SURFACE)
            setPadding(Ui.dp(c, 16), Ui.dp(c, 16), Ui.dp(c, 16), Ui.dp(c, 16))
            Motion.pressable(this, Ui.RADIUS_CARD)
            setOnClickListener { cb.onPlaySong(item.songId) }
        }
        card.addView(Ui.artwork(c, item.songId, 64, Ui.RADIUS_TILE))
        val texts = Ui.column(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(Ui.dp(c, 14), 0, Ui.dp(c, 10), 0)
        }
        texts.addView(Ui.text(c, item.label, 13f, Ui.ACCENT_TEXT, bold = true))
        texts.addView(Ui.text(c, item.title, Ui.TYPE_HEADLINE, Ui.TEXT, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        texts.addView(Ui.text(c, item.meta, 13f, Ui.MUTED).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        card.addView(texts)
        return card
    }

    /** Filters: exactly three (the chip set is fixed by the concept). The
     *  search toggle lives in the sort row — four chips do not fit one line
     *  at phone width. */
    private fun chipRow(filter: ShelfFilter): View {
        val chips = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(c, 20), 0, Ui.dp(c, 10))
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
            Ui.chip(c, "★だけ", filter == ShelfFilter.STARRED) { actions.onFilter(ShelfFilter.STARRED) },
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

    /** One quiet line under the chips: search at the left end, the item
     *  count in the middle, and the current order at the right. */
    private fun sortRow(item: ShelfItem.SortRow): View {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(Ui.text(
            c, "検索", Ui.TYPE_CAPTION,
            if (item.searchOpen) Ui.ACCENT_TEXT else Ui.MUTED, bold = item.searchOpen,
        ).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dp(c, 48)
            setPadding(0, Ui.dp(c, 6), Ui.dp(c, 8), Ui.dp(c, 6))
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { actions.onSearchToggle() }
        })
        row.addView(Ui.text(c, item.countLabel, Ui.TYPE_CAPTION, Ui.MUTED).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(c, 8), 0, Ui.dp(c, 8), 0)
        })
        row.addView(View(c).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        row.addView(Ui.text(c, "並び替え：${item.sortLabel} ▾", Ui.TYPE_CAPTION, Ui.MUTED).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dp(c, 48)
            setPadding(Ui.dp(c, 8), Ui.dp(c, 6), 0, Ui.dp(c, 6))
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { actions.onSortTap() }
        })
        return row
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_SEARCH = 1
        const val TYPE_SONG = 2
        const val TYPE_FRAME = 3
    }
}
