package com.taigashinohara.amateurmusic

import android.os.Looper
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.data.SongWithVersions
import com.taigashinohara.amateurmusic.ui.HistoryEntryView
import com.taigashinohara.amateurmusic.ui.Motion
import com.taigashinohara.amateurmusic.ui.QueueEntryView
import com.taigashinohara.amateurmusic.ui.ScreenCallbacks
import com.taigashinohara.amateurmusic.ui.SheetItem
import com.taigashinohara.amateurmusic.ui.SheetItems
import com.taigashinohara.amateurmusic.ui.SheetState
import com.taigashinohara.amateurmusic.ui.ShelfActions
import com.taigashinohara.amateurmusic.ui.ShelfFilter
import com.taigashinohara.amateurmusic.ui.ShelfItem
import com.taigashinohara.amateurmusic.ui.ShelfList
import com.taigashinohara.amateurmusic.ui.ShelfSort
import com.taigashinohara.amateurmusic.ui.ShelfState
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The lists are virtualized and diffed: a large library must not create a
 * row View per song, and a state change must touch only the rows that
 * differ (v0.12.0).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h915dp")
class ListVirtualizationTest {

    private val ctx get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        Motion.testAnimationsDisabled = true
    }

    /** Every callback is a no-op: these tests look at the list, not the host. */
    private val cb: ScreenCallbacks = Proxy.newProxyInstance(
        ScreenCallbacks::class.java.classLoader, arrayOf(ScreenCallbacks::class.java),
    ) { _, _, _ -> null } as ScreenCallbacks

    private val actions = object : ShelfActions {
        override fun onSearchToggle() {}
        override fun onSearchQuery(query: String) {}
        override fun onSortTap() {}
        override fun onFilter(filter: ShelfFilter) {}
    }

    private fun library(count: Int, starred: Set<Int> = emptySet()): LibrarySnapshot {
        val songs = (0 until count).map { i ->
            SongWithVersions(
                Song(
                    id = "song-$i", title = "曲 $i", baseKey = "k$i",
                    createdAtMs = 1_700_000_000_000L + i * 1_000L,
                    starred = i in starred, lyrics = "歌詞 $i",
                ),
                listOf(SongVersion("ver-$i", "song-$i", "v1", "file:///$i.wav", "$i.wav", 60_000)),
            )
        }
        return LibrarySnapshot(songs, emptyList(), null)
    }

    private fun state(snap: LibrarySnapshot) = ShelfState(
        snap, ShelfFilter.RECENT,
        permissionAsked = true, hasPermission = true, hideResumeCard = true,
        searchOpen = false, searchQuery = "", sort = ShelfSort.NEWEST,
    )

    private fun layoutNow(v: View) {
        val d = ctx.resources.displayMetrics.density
        val w = (393 * d).toInt()
        val h = (915 * d).toInt()
        v.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        v.layout(0, 0, w, h)
    }

    @Test
    fun thousandSongShelfCreatesOnlyAScreenfulOfRows() {
        val list = ShelfList(ctx, cb, actions)
        list.update(state(library(1_000)))
        layoutNow(list.view)

        val songItems = list.items.count { it is ShelfItem.Song }
        assertEquals("every song is an item", 1_000, songItems)
        // 915dp tall, ~72dp rows: a screenful is about a dozen.
        assertTrue(
            "row Views created for the first screen: ${list.createdSongRows}",
            list.createdSongRows in 1..25,
        )
        assertTrue(
            "attached children are a screenful, not a library: ${list.view.childCount}",
            list.view.childCount in 1..30,
        )

        // Three long jumps (each lands on a screenful the pool cannot fully
        // serve): rows are recycled, so the total stays a few screenfuls —
        // nowhere near one View per song.
        for (pos in listOf(300, 600, 1_000)) {
            list.view.scrollToPosition(pos)
            layoutNow(list.view)
        }
        assertTrue(
            "after scrolling through 1,000 songs only ${list.createdSongRows} rows exist",
            list.createdSongRows <= 60,
        )
    }

    @Test
    fun changingOneSongRebindsOnlyThatRow() {
        val list = ShelfList(ctx, cb, actions)
        list.update(state(library(1_000)))
        layoutNow(list.view)

        var changed = 0
        var inserted = 0
        var removed = 0
        list.view.adapter!!.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(start: Int, count: Int, payload: Any?) { changed += count }
            override fun onItemRangeInserted(start: Int, count: Int) { inserted += count }
            override fun onItemRangeRemoved(start: Int, count: Int) { removed += count }
        })
        // Star one song in the middle of the shelf.
        list.update(state(library(1_000, starred = setOf(500))))
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("exactly one row changed", 1, changed)
        assertEquals("nothing inserted", 0, inserted)
        assertEquals("nothing removed", 0, removed)
        val row = list.items.filterIsInstance<ShelfItem.Song>().first { it.songId == "song-500" }
        assertTrue("and it is the starred one", row.starred)
    }

    @Test
    fun appendingASongInsertsOneRow() {
        val list = ShelfList(ctx, cb, actions)
        list.update(state(library(200)))
        layoutNow(list.view)
        var inserted = 0
        var changed = 0
        list.view.adapter!!.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeInserted(start: Int, count: Int) { inserted += count }
            override fun onItemRangeChanged(start: Int, count: Int, payload: Any?) { changed += count }
        })
        list.update(state(library(201)))
        shadowOf(Looper.getMainLooper()).idle()
        // The newest song lands at the top of the (newest-first) list; the row
        // above it, the section title, is unchanged — one insert, and the
        // list's old last row loses nothing but its (now different) divider
        // neighbour, so at most that row changes.
        assertEquals("one row inserted", 1, inserted)
        assertTrue("at most one neighbour re-bound (was $changed)", changed <= 1)
    }

    // ---------- the sheet's single list ----------

    private fun entry(i: Int, current: Boolean) = QueueEntryView(
        versionId = "ver-${i % 3}", title = "曲 $i", sub = "v1", isCurrent = current, queueIndex = i,
    )

    private fun sheetState(queue: List<QueueEntryView>, tab: Int = 1): SheetState {
        val song = Song("s", "S", "s", 1_000, lyrics = "歌詞")
        val ver = SongVersion("ver-0", "s", "v1", "file:///x.wav", "x.wav", 60_000)
        return SheetState(
            song = song, swv = SongWithVersions(song, listOf(ver)), current = ver,
            isPlaying = false, positionMs = 0, sheetTab = tab, sleepLabel = "スリープタイマー",
            queueEntries = queue,
            historyEntries = listOf(HistoryEntryView("s", "S", "2026/12/01")),
            shuffleOn = false, reorderEnabled = true, repeatMode = 0, speed = 1.0f,
            volumeMax = 15, volumeLevel = 5, crossfadeOn = false,
            artworkBitmap = null, lrcLines = null, lrcIndex = -1,
        )
    }

    @Test
    fun sheetQueueFoldsPlayedRowsAndKeepsDuplicateVersionsDistinct() {
        // 5 entries, the 3rd is playing: two played rows fold away.
        val queue = (0 until 5).map { entry(it, current = it == 2) }
        val collapsed = SheetItems.build(sheetState(queue), playedExpanded = false)
        val rows = collapsed.filterIsInstance<SheetItem.QueueRow>()
        assertEquals("current + upcoming only", listOf(2, 3, 4), rows.map { it.entry.queueIndex })
        val toggle = collapsed.filterIsInstance<SheetItem.PlayedToggle>().single()
        assertEquals(2, toggle.count)
        assertTrue(collapsed.any { it is SheetItem.HistoryTitle })

        val expanded = SheetItems.build(sheetState(queue), playedExpanded = true)
        assertEquals(5, expanded.count { it is SheetItem.QueueRow })

        // ver-0 appears at indexes 0 and 3: their keys must still differ.
        val keys = expanded.map { it.key }
        assertEquals("row keys are unique", keys.size, keys.toSet().size)
    }

    @Test
    fun sheetQueueChangeTouchesOnlyTheEditedRows() {
        val list = com.taigashinohara.amateurmusic.ui.SheetList(ctx, cb)
        val before = (0 until 300).map { entry(it, current = it == 0) }
        list.update(sheetState(before))
        layoutNow(list.view)
        assertTrue("queue rows are virtualized", list.view.childCount < 40)

        var changed = 0
        var removed = 0
        list.view.adapter!!.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(start: Int, count: Int, payload: Any?) { changed += count }
            override fun onItemRangeRemoved(start: Int, count: Int) { removed += count }
        })
        // Remove the last queue entry.
        list.update(sheetState(before.dropLast(1)))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("one row removed", 1, removed)
        assertEquals("nothing else re-bound", 0, changed)
    }

    @Test
    fun sheetLyricsAdvanceRebindsTwoRows() {
        val song = Song("s", "S", "s", 1_000, lyrics = "[00:01.00]a\n[00:02.00]b\n[00:03.00]c")
        val ver = SongVersion("ver-0", "s", "v1", "file:///x.wav", "x.wav", 60_000)
        val lines = com.taigashinohara.amateurmusic.playback.Lrc.parse(song.lyrics)!!
        val base = sheetState(emptyList(), tab = 0).copy(
            song = song, swv = SongWithVersions(song, listOf(ver)), lrcLines = lines, lrcIndex = 0,
        )
        val list = com.taigashinohara.amateurmusic.ui.SheetList(ctx, cb)
        list.update(base)
        layoutNow(list.view)
        var changed = 0
        list.view.adapter!!.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(start: Int, count: Int, payload: Any?) { changed += count }
        })
        list.setLrcIndex(1)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the line that stopped and the line that started", 2, changed)
    }

    @Test
    fun sheetReopensWhereItWasScrolled() {
        val list = com.taigashinohara.amateurmusic.ui.SheetList(ctx, cb)
        val queue = (0 until 300).map { entry(it, current = it == 0) }
        list.update(sheetState(queue))
        shadowOf(Looper.getMainLooper()).idle()
        layoutNow(list.view)
        list.view.scrollToPosition(120)
        layoutNow(list.view)
        val lm = list.view.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
        val before = lm.findFirstVisibleItemPosition()
        assertTrue("scrolled away from the top ($before)", before > 50)

        // Close (rows dropped), repeatedly as render() does, then reopen.
        list.clear()
        shadowOf(Looper.getMainLooper()).idle()
        list.clear()
        shadowOf(Looper.getMainLooper()).idle()
        list.update(sheetState(queue))
        shadowOf(Looper.getMainLooper()).idle()
        layoutNow(list.view)
        assertEquals("reopened at the same row", before, lm.findFirstVisibleItemPosition())
    }
}
