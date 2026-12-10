package com.taigashinohara.amateurmusic.ui

import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.PendingItem

/** Everything the inbox is drawn from. */
data class InboxState(
    val snap: LibrarySnapshot,
    /** The pending file currently being previewed, and whether it plays. */
    val auditioningPendingId: String? = null,
    val isAuditionPlaying: Boolean = false,
)

sealed interface InboxItem {
    val key: String

    data object Title : InboxItem { override val key = "title" }

    data class Count(val pending: Int) : InboxItem { override val key = "count" }

    data object AllDone : InboxItem { override val key = "all-done" }

    /** [songs] are the 束ね先 choices: (song id, title). */
    data class Card(
        val item: PendingItem,
        val songs: List<Pair<String, String>>,
        val auditionPlaying: Boolean,
    ) : InboxItem { override val key = "pending:${item.id}" }
}

object InboxItems {
    fun build(state: InboxState): List<InboxItem> {
        val snap = state.snap
        val items = mutableListOf<InboxItem>(InboxItem.Title)
        if (snap.pending.isEmpty()) {
            items += InboxItem.AllDone
            return items
        }
        items += InboxItem.Count(snap.pending.size)
        val songs = snap.songs.map { it.song.id to it.song.title }
        for (item in snap.pending) {
            items += InboxItem.Card(
                item = item,
                songs = songs,
                auditionPlaying = state.isAuditionPlaying && state.auditioningPendingId == item.id,
            )
        }
        return items
    }
}

/**
 * The inbox tab ("入れる"): a RecyclerView of pending-file cards, updated by
 * diff — a preview starting or stopping repaints that one card, and a card's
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

    fun update(state: InboxState) {
        Ui.applyTheme(c)
        view.setBackgroundColor(Ui.BG)
        adapter.submitList(InboxItems.build(state))
    }

    val items: List<InboxItem> get() = adapter.currentList

    private inner class InboxAdapter :
        ListAdapter<InboxItem, FrameHolder>(listDiffConfig<InboxItem> { it.key }) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FrameHolder =
            newFrameHolder(c)

        override fun onBindViewHolder(holder: FrameHolder, position: Int) {
            when (val item = getItem(position)) {
                is InboxItem.Title ->
                    holder.show(Ui.text(c, "入れる", Ui.TYPE_DISPLAY, Ui.TEXT, bold = true))
                is InboxItem.Count ->
                    holder.show(Ui.text(c, "未確定 ${item.pending}件", 15f, Ui.MUTED))
                is InboxItem.AllDone -> holder.show(
                    Ui.text(c, "全部棚に入ってます", Ui.TYPE_HEADLINE, Ui.TEXT, bold = true).apply {
                        setPadding(0, Ui.dp(c, 14), 0, 0)
                    },
                )
                is InboxItem.Card -> holder.show(pendingCard(item), Ui.dp(c, 14))
            }
        }
    }

    private fun pendingCard(card: InboxItem.Card): View {
        val item = card.item
        val isAuditionPlaying = card.auditionPlaying
        val root = Ui.column(c).apply {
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
        root.addView(head)
        root.addView(Ui.text(c, "束ね先", 13f, Ui.MUTED, bold = true).apply {
            setPadding(0, Ui.dp(c, 12), 0, Ui.dp(c, 4))
        })
        val labels = listOf("新しい曲として棚へ") + card.songs.map { it.second }
        // The platform Spinner keeps its chrome (a documented exception in
        // UI_CATALOG), but its text joins the app's world — same size,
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
            minimumHeight = Ui.dp(c, 48) // touch target
        }
        // Restore the remembered choice BEFORE the listener goes on, so the
        // restore itself is not recorded as a user pick.
        val remembered = chosenTarget[item.id]
        val rememberedIndex = card.songs.indexOfFirst { it.first == remembered }
        if (rememberedIndex >= 0) spinner.setSelection(rememberedIndex + 1, false)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, position: Int, id: Long) {
                chosenTarget[item.id] = card.songs.getOrNull(position - 1)?.first
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        root.addView(spinner)
        // Stacked, not side by side: the long secondary label pushed its
        // pill past the card's edge when the two shared a row.
        val actions = Ui.column(c).apply {
            setPadding(0, Ui.dp(c, 12), 0, 0)
        }
        actions.addView(Ui.secondaryButton(c, "歌詞・プロンプトを貼る") { cb.onPastePending(item) })
        actions.addView(Ui.primaryButton(c, "棚へ送る") {
            val idx = spinner.selectedItemPosition
            val target = if (idx <= 0) null else card.songs.getOrNull(idx - 1)?.first
            chosenTarget.remove(item.id)
            cb.onResolvePending(item, target)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = Ui.dp(c, 10) })
        root.addView(actions)
        // The inbox's exit door: discard this file for good. A quiet text
        // action under the card's real actions, with the terms in the
        // host's confirmation dialog.
        root.addView(Ui.text(c, "破棄する", Ui.TYPE_CAPTION, Ui.ACCENT_TEXT).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dp(c, 48) // touch target
            setPadding(0, Ui.dp(c, 4), 0, 0)
            Motion.pressable(this, Ui.RADIUS_TILE)
            setOnClickListener { cb.onDiscardPending(item) }
        })
        return root
    }
}
