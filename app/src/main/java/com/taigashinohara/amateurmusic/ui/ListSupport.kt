package com.taigashinohara.amateurmusic.ui

import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.AsyncDifferConfig
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Shared plumbing for the three lists (shelf, inbox, player sheet).
 *
 * Every list is a RecyclerView fed by a ListAdapter: the host builds the
 * complete item list from its state on each change and submits it; DiffUtil
 * (items matched by [key], contents by equals) turns that into the minimal
 * row inserts / removes / changes, so a state change touches only the rows
 * that differ and the view tree is never torn down.
 *
 * The diff runs on the calling (main) thread on purpose: a list of a few
 * thousand rows diffs in a few milliseconds, and a synchronous diff means a
 * burst of submits can never race each other.
 */
internal fun <T : Any> listDiffConfig(key: (T) -> Any): AsyncDifferConfig<T> =
    AsyncDifferConfig.Builder(object : DiffUtil.ItemCallback<T>() {
        override fun areItemsTheSame(oldItem: T, newItem: T): Boolean = key(oldItem) == key(newItem)

        override fun areContentsTheSame(oldItem: T, newItem: T): Boolean = oldItem == newItem
    }).setBackgroundThreadExecutor { it.run() }.build()

/** A vertical list on the app background. [padding] is the old content
 *  column's padding (dp): rows run edge to edge inside it, and content
 *  still scrolls through the bottom padding (the host's insets handle the
 *  tab bar and mini player). Item animations stay off — the screens never
 *  animated their rows, and a change animation would cross-fade two holders
 *  over the search field. */
internal fun newListView(
    c: Context,
    leftDp: Int, topDp: Int, rightDp: Int, bottomDp: Int,
): RecyclerView = RecyclerView(c).apply {
    layoutManager = LinearLayoutManager(c)
    itemAnimator = null
    clipToPadding = false
    setBackgroundColor(Ui.BG)
    setPadding(Ui.dp(c, leftDp), Ui.dp(c, topDp), Ui.dp(c, rightDp), Ui.dp(c, bottomDp))
    layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
    )
}

/** Holder whose content is rebuilt on every bind. Used for the few,
 *  low-volume rows (headers, cards, chips): DiffUtil only rebinds one when
 *  its data actually changed, and the rows that scale with the library
 *  (songs, queue entries, lyrics lines) have real create-once holders. */
internal class FrameHolder(val frame: FrameLayout) : RecyclerView.ViewHolder(frame) {
    fun show(content: android.view.View, topMarginPx: Int = 0) {
        frame.removeAllViews()
        frame.addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        (frame.layoutParams as RecyclerView.LayoutParams).topMargin = topMarginPx
    }
}

internal fun newFrameHolder(c: Context): FrameHolder = FrameHolder(FrameLayout(c).apply {
    layoutParams = RecyclerView.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
    )
})
