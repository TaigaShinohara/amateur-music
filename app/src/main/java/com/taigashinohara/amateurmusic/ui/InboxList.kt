package com.taigashinohara.amateurmusic.ui

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.taigashinohara.amateurmusic.R
import com.taigashinohara.amateurmusic.data.Library
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.PendingItem
import com.taigashinohara.amateurmusic.data.Waveform

/** Everything the inbox is drawn from. */
data class InboxState(
    val snap: LibrarySnapshot,
    /** The pending file currently being previewed, and whether it plays. */
    val auditioningPendingId: String? = null,
    val isAuditionPlaying: Boolean = false,
    val waves: WaveSource = WaveSource.None,
)

/** A shelf song a pending file can join, and the label it would get. */
data class JoinTarget(val songId: String, val title: String, val versionLabel: String)

sealed interface InboxItem {
    val key: String

    data object Title : InboxItem { override val key = "title" }

    data object AllDone : InboxItem { override val key = "all-done" }

    /** [joins] are the songs offered by name: the importer's guess, and the
     *  one picked from the list. [target] is the chosen one (null = a new
     *  song). */
    data class Card(
        val item: PendingItem,
        val joins: List<JoinTarget>,
        val canPickOther: Boolean,
        val target: String?,
        val auditionPlaying: Boolean,
        val wave: Waveform?,
        val first: Boolean,
    ) : InboxItem { override val key = "pending:${item.id}" }
}

object InboxItems {
    fun build(state: InboxState, chosen: Map<String, String?> = emptyMap()): List<InboxItem> {
        val snap = state.snap
        val items = mutableListOf<InboxItem>(InboxItem.Title)
        if (snap.pending.isEmpty()) {
            items += InboxItem.AllDone
            return items
        }
        snap.pending.forEachIndexed { i, item ->
            // A choice can outlive its song (deleted meanwhile): then it is
            // a new song again.
            val target = chosen[item.id]?.takeIf { snap.song(it) != null }
            val joins = listOfNotNull(item.suggestedSongId, target).distinct().mapNotNull { id ->
                snap.song(id)?.let {
                    JoinTarget(id, it.song.title, Library.nextVersionLabel(it.versions))
                }
            }
            items += InboxItem.Card(
                item = item,
                joins = joins,
                canPickOther = snap.songs.any { s -> joins.none { it.songId == s.song.id } },
                target = target,
                auditionPlaying = state.isAuditionPlaying && state.auditioningPendingId == item.id,
                wave = state.waves.get(item.uri),
                first = i == 0,
            )
        }
        return items
    }
}

/**
 * The inbox tab ("入れる"): a RecyclerView of pending files, updated by
 * diff — a preview starting or stopping repaints that one entry, and its
 * chosen 束ね先 survives every other change.
 */
class InboxList(
    private val c: Context,
    private val cb: ScreenCallbacks,
) {
    private val adapter = InboxAdapter()

    val view: RecyclerView = newListView(c, 20, 20, 20, 24).apply {
        layoutManager = LinearLayoutManager(c)
        adapter = this@InboxList.adapter
    }

    /** Pending id → the song it is set to join (null = a new song). Kept
     *  here, not in the card's views, so recycling and rebinding never lose
     *  a choice the user made. */
    private val chosenTarget = mutableMapOf<String, String?>()

    private var lastState: InboxState? = null

    fun update(state: InboxState) {
        Ui.applyTheme(c)
        lastState = state
        view.setBackgroundColor(Ui.BG)
        adapter.submitList(InboxItems.build(state, chosenTarget))
    }

    /** Between renders: the previewed file's waveform follows the sound. */
    fun syncAudition(pendingId: String, fraction: Float) {
        view.findViewWithTag<WaveView>("wave-$pendingId")?.fraction = fraction
    }

    private fun choose(pendingId: String, songId: String?) {
        chosenTarget[pendingId] = songId
        lastState?.let { update(it) }
    }

    val items: List<InboxItem> get() = adapter.currentList

    private inner class InboxAdapter :
        ListAdapter<InboxItem, FrameHolder>(listDiffConfig<InboxItem> { it.key }) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FrameHolder =
            newFrameHolder(c)

        override fun onBindViewHolder(holder: FrameHolder, position: Int) {
            when (val item = getItem(position)) {
                is InboxItem.Title -> holder.show(
                    Ui.text(c, "入れる", Ui.TYPE_DISPLAY, Ui.TEXT, bold = true).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = Ui.dp(c, 48)
                        ViewCompat.setAccessibilityHeading(this, true)
                    },
                )
                is InboxItem.AllDone -> holder.show(
                    Ui.text(c, "全部棚に入ってます", Ui.TYPE_HEADLINE, Ui.TEXT, bold = true), Ui.dp(c, 16),
                )
                is InboxItem.Card -> holder.show(pendingCard(item), Ui.dp(c, if (item.first) 16 else 32))
            }
        }
    }

    /** One file: hear it, say where it belongs, send it. Straight on the
     *  background; a line separates it from the file above. */
    private fun pendingCard(card: InboxItem.Card): View {
        val item = card.item
        if (card.wave == null) lastState?.waves?.request(item.uri)
        val root = Ui.column(c).apply { clipChildren = false }
        if (!card.first) {
            root.addView(Ui.hairline(c).apply {
                (layoutParams as LinearLayout.LayoutParams).bottomMargin = Ui.dp(c, 32)
            })
        }
        val head = Ui.row(c).apply { clipChildren = false }
        head.addView(Ui.playButton(c, card.auditionPlaying, 48) { cb.onAuditionPending(item) }.apply {
            contentDescription = if (card.auditionPlaying) "試聴を一時停止" else "試聴"
            tag = "audition-${item.id}"
        })
        val texts = Ui.column(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(Ui.dp(c, 12), 0, Ui.dp(c, 4), 0)
        }
        val fileTitle = item.fileName.substringBeforeLast('.', item.fileName)
        texts.addView(Ui.line(c, item.title.ifBlank { fileTitle }, Ui.TYPE_BODY, Ui.TEXT, bold = true))
        texts.addView(Ui.line(
            c,
            listOf(
                Ui.shortDate(item.dateMs), Ui.formatDuration(item.durationMs),
                if (item.title.isNotBlank()) fileTitle else "", item.service,
            ).filter { it.isNotBlank() }.joinToString(" ・ "),
            Ui.TYPE_CAPTION, Ui.MUTED,
        ))
        head.addView(texts)
        head.addView(Ui.iconButton(c, R.drawable.ic_more, "その他の操作", Ui.MUTED) {
            cb.onPendingMenu(item)
        }.apply {
            tag = "pendingmenu-${item.id}"
            (layoutParams as LinearLayout.LayoutParams).marginEnd = -Ui.dp(c, 12)
        })
        root.addView(head)
        root.addView(
            WaveView(c).apply {
                tag = "wave-${item.id}"
                wave = card.wave
                colors(if (card.auditionPlaying) Ui.LIVE else Ui.TEXT)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 64)).apply {
                topMargin = Ui.dp(c, 16)
                bottomMargin = Ui.dp(c, 8)
            },
        )
        root.addView(choice("新しい曲にする", "", selected = card.target == null) { choose(item.id, null) })
        for (join in card.joins) {
            root.addView(choice(
                "${join.title}に足す", "${join.versionLabel}になる", selected = card.target == join.songId,
            ) { choose(item.id, join.songId) })
        }
        if (card.canPickOther) {
            root.addView(choice(
                if (card.joins.isEmpty()) "棚の曲に足す" else "ほかの曲を選ぶ", "", selected = null,
            ) { cb.onPickSong { choose(item.id, it) } })
        }
        fun wide(topDp: Int) = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 52),
        ).apply { topMargin = Ui.dp(c, topDp) }
        root.addView(Ui.primaryButton(c, "棚へ送る") {
            chosenTarget.remove(item.id)
            cb.onResolvePending(item, card.target)
        }, wide(24))
        root.addView(Ui.textButton(c, "歌詞・プロンプトを貼る") { cb.onPastePending(item) }, wide(4))
        return root
    }

    /** One destination. [selected] null = not a destination itself but the
     *  way to more of them. */
    private fun choice(label: String, note: String, selected: Boolean?, onClick: () -> Unit): View {
        val row = Ui.row(c).apply {
            minimumHeight = Ui.dp(c, 56)
            isSelected = selected == true
            if (selected != null) {
                ViewCompat.setStateDescription(this, if (selected) "選択中" else "未選択")
            }
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { v ->
                Motion.haptic(v, Motion.Haptic.TICK)
                onClick()
            }
        }
        row.addView(ImageView(c).apply {
            when (selected) {
                true -> {
                    background = Ui.card(c, Ui.RADIUS_PILL, Ui.TEXT)
                    setImageDrawable(Ui.icon(c, R.drawable.ic_check, Ui.ON_TEXT))
                    setPadding(Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 4))
                }
                false -> background = Ui.card(c, Ui.RADIUS_PILL, Color.TRANSPARENT).apply {
                    setStroke(Ui.dp(c, 2), Ui.WAVE)
                }
                null -> setImageDrawable(Ui.icon(c, R.drawable.ic_chevron_right, Ui.MUTED))
            }
        }, LinearLayout.LayoutParams(Ui.dp(c, 24), Ui.dp(c, 24)))
        row.addView(Ui.line(c, label, Ui.TYPE_BODY, Ui.TEXT, bold = selected == true).apply {
            setPadding(Ui.dp(c, 12), 0, Ui.dp(c, 8), 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (note.isNotEmpty()) row.addView(Ui.text(c, note, Ui.TYPE_CAPTION, Ui.MUTED))
        val box = Ui.column(c)
        box.addView(row)
        box.addView(Ui.hairline(c))
        return box
    }
}
