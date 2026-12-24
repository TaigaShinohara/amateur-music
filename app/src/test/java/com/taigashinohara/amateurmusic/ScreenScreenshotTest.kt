package com.taigashinohara.amateurmusic

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.taigashinohara.amateurmusic.data.LibrarySnapshot
import com.taigashinohara.amateurmusic.data.PendingItem
import com.taigashinohara.amateurmusic.data.ResumePoint
import com.taigashinohara.amateurmusic.data.Song
import com.taigashinohara.amateurmusic.data.SongVersion
import com.taigashinohara.amateurmusic.data.SongWithVersions
import com.taigashinohara.amateurmusic.ui.ScreenCallbacks
import com.taigashinohara.amateurmusic.ui.ShelfActions
import com.taigashinohara.amateurmusic.ui.ShelfItem
import com.taigashinohara.amateurmusic.ui.ShelfItems
import com.taigashinohara.amateurmusic.ui.ShelfList
import com.taigashinohara.amateurmusic.ui.ShelfSort
import com.taigashinohara.amateurmusic.ui.ShelfState
import com.taigashinohara.amateurmusic.ui.ShelfFilter
import com.taigashinohara.amateurmusic.ui.WaveSeekBar
import com.taigashinohara.amateurmusic.ui.WaveTile
import com.taigashinohara.amateurmusic.ui.WaveView
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pre-delivery UI verification on the JVM (no emulator in this VM):
 * Robolectric launches the real activity, structural assertions catch
 * blank/collapsed screens, Roborazzi goldens catch visual regressions.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h915dp")
class ScreenScreenshotTest {

    private companion object {
        const val FIXED_NOW_MS = 1_796_871_600_000L
    }

    private val shotOptions = RoborazziOptions(
        compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.02f),
    )

    private fun shot(activity: MainActivity, name: String) {
        activity.window.decorView.captureRoboImage(
            File("src/test/screenshots/$name.png"),
            shotOptions,
        )
    }

    private fun allTexts(root: View): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v is TextView) v.text?.toString()?.let { out += it }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    /** The sheet is one virtualized list: rows below the screen do not exist
     *  until scrolled to. These move the list to its end / back to the top. */
    private fun scrollSheet(activity: MainActivity, toEnd: Boolean) {
        val frame = activity.window.decorView.findViewWithTag<ViewGroup>("sheetframe")
        val rv = frame.getChildAt(0) as androidx.recyclerview.widget.RecyclerView
        rv.scrollToPosition(if (toEnd) rv.adapter!!.itemCount - 1 else 0)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Gives a detached list a real viewport and runs its layout pass, so
     *  its row views exist (a RecyclerView creates rows only when laid out). */
    private fun layoutNow(v: View, widthDp: Int = 393, heightDp: Int = 915) {
        val d = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val w = (widthDp * d).toInt()
        val h = (heightDp * d).toInt()
        v.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        v.layout(0, 0, w, h)
    }

    private fun launch(permissionAsked: Boolean): MainActivity {
        // OP-01/OP-14: goldens capture the RESTING state. Animations
        // are disabled for the whole test process — the same instant
        // path reduced-motion takes on a device — so the sheet, the
        // mini player and the padding are always at their final state
        // when a screenshot is taken, never mid-flight.
        com.taigashinohara.amateurmusic.ui.Motion.testAnimationsDisabled = true
        // The sample rows' dates are relative to "now"; pin it (2026-12-10
        // 12:00 JST) so the goldens do not change with the day of the run.
        com.taigashinohara.amateurmusic.data.SampleData.clock = { FIXED_NOW_MS }
        com.taigashinohara.amateurmusic.ui.Ui.clock = { FIXED_NOW_MS }
        RuntimeEnvironment.getApplication()
            .getSharedPreferences("amateur", Context.MODE_PRIVATE)
            .edit().putBoolean("permissionAsked", permissionAsked).apply()
        // These tests verify UI, not a live media session. Since the
        // v0.7.0 manifest fix, the MediaController genuinely binds under
        // Robolectric — but Robolectric's shadow delivers
        // onServiceConnected with a null ComponentName, which NPEs inside
        // Media3 (on a real device Android always passes the real
        // component, so this cannot happen there). Declare the service
        // unbindable so the connection fails cleanly through the app's
        // normal error path instead of crashing the test looper.
        shadowOf(RuntimeEnvironment.getApplication()).declareComponentUnbindable(
            android.content.ComponentName(
                RuntimeEnvironment.getApplication(),
                com.taigashinohara.amateurmusic.playback.PlaybackService::class.java,
            ),
        )
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        // Sample seeding runs on a background executor; wait for it to land.
        val deadline = System.currentTimeMillis() + 40_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (activity.window.decorView.findViewWithTag<View>("resumecard") != null) break
            Thread.sleep(100)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("sample library loaded", activity.window.decorView.findViewWithTag<View>("resumecard") != null)
        return activity
    }

    private fun clickTab(activity: MainActivity, index: Int) {
        val tab = activity.window.decorView.findViewWithTag<View>("tab-$index")
        assertTrue("tab-$index exists", tab != null)
        tab.performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Waveforms are measured on a background thread and land as a
     *  re-render; a golden must show them, not the waiting state. */
    private fun waitForWaves(activity: MainActivity) {
        fun pending(v: View): Boolean = when (v) {
            is WaveTile -> !v.ready
            is WaveView -> v.wave == null
            is WaveSeekBar -> v.wave == null
            is ViewGroup -> (0 until v.childCount).any { pending(v.getChildAt(it)) }
            else -> false
        }
        val deadline = System.currentTimeMillis() + 40_000
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (!pending(activity.window.decorView)) return
            Thread.sleep(50)
        } while (System.currentTimeMillis() < deadline)
        throw AssertionError("waveforms never arrived")
    }

    /** The view carrying [label] as its spoken name (icon buttons have no text). */
    private fun findLabeled(root: View, label: String): View? {
        if (root.contentDescription?.toString() == label) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findLabeled(root.getChildAt(i), label)?.let { return it }
            }
        }
        return null
    }

    /** Library writes run on the io thread and come back as a re-render. */
    private fun waitForLabel(root: View, label: String) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (findLabeled(root, label) != null) return
            Thread.sleep(50)
        }
        throw AssertionError("never showed: $label")
    }

    @Test
    fun shelfMenuPicksWhichVersionsToKeep() {
        val activity = launch(permissionAsked = true)
        val root = activity.window.decorView
        // Playing something else puts the two-version sample back in the list.
        clickClickable(findText(root, "駅前モーニング（サンプル）")!!)
        activity.onSongLongPress("song-sample-ame")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("次に再生", "あとで再生", "残すバージョンを選ぶ", "共有"), dialogItems())
        fun dialog() = org.robolectric.shadows.ShadowDialog.getLatestDialog() as android.app.AlertDialog
        shadowOf(dialog()).clickOnItem(2)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("v2 ・ 0:14", "v1 ・ 0:12"), dialogItems())
        shadowOf(dialog()).clickOnItem(1)
        dialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()

        val library = com.taigashinohara.amateurmusic.data.Library(
            com.taigashinohara.amateurmusic.data.LibraryStore.shared(activity),
        )
        val deadline = System.currentTimeMillis() + 10_000
        fun kept() = library.snapshot().song("song-sample-ame")!!.versions.filter { it.starred }.map { it.label }
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (kept().isNotEmpty()) break
            Thread.sleep(50)
        } while (System.currentTimeMillis() < deadline)
        assertEquals(listOf("v1"), kept())
    }

    private fun openSheet(activity: MainActivity) {
        activity.window.decorView.findViewWithTag<View>("resumecard").performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** The titles of the dialog that is showing, clicked by [entry]. */
    private fun dialogItems(): List<String> {
        val list = (org.robolectric.shadows.ShadowDialog.getLatestDialog() as android.app.AlertDialog).listView
        return (0 until list.adapter.count).map { list.adapter.getItem(it).toString() }
    }

    private fun findText(root: View, text: String): TextView? {
        if (root is TextView && root.text?.toString() == text) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findText(root.getChildAt(i), text)?.let { return it }
            }
        }
        return null
    }

    /** Click the nearest ancestor that actually carries a click listener
     *  (list rows put theirs on the row, not on the title text). */
    private fun clickClickable(v: View) {
        var cur: View? = v
        while (cur != null && !cur.hasOnClickListeners()) {
            cur = cur.parent as? View
        }
        assertTrue("clickable ancestor exists", cur != null)
        cur!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun shelfShowsResumeCardAndSongs_notBlank() {
        val activity = launch(permissionAsked = true)
        waitForWaves(activity)
        val root = activity.window.decorView
        assertTrue("content height > 0", root.height > 0)
        val texts = allTexts(root)
        val title = findText(root, "棚")
        assertTrue("title on one line", title != null && title.lineCount == 1)
        assertTrue("search and settings beside it", findLabeled(root, "検索") != null && findLabeled(root, "設定") != null)
        // Nothing played yet: the 続きから card leads, and the mini player
        // (which would say the same) stays away.
        assertTrue("resume card with what is left", texts.any { it == "続きから ・ 残り 0:07" })
        val mini = root.findViewWithTag<View>("miniplayer")
        assertTrue("no mini player beside the card", mini.visibility == View.GONE)
        assertTrue("sample song listed", texts.any { it.contains("雨の日のテーマ") })
        assertTrue("filters", texts.containsAll(listOf("すべて", "残す曲", "まだ聞いてない")))
        assertTrue("heading is the order", texts.any { it == "新しい順" })
        assertTrue("no glyphs drawn as text", texts.none { t -> t.any { it in "▶♪♫⬇⚙★☆✕×●" } })
        shot(activity, "shelf")
    }

    @Test
    @Config(sdk = [35], qualifiers = "w393dp-h915dp-night")
    fun darkTheme() {
        val activity = launch(permissionAsked = true)
        waitForWaves(activity)
        shot(activity, "shelf_dark")
        openSheet(activity)
        waitForWaves(activity)
        shot(activity, "sheet_dark")
    }

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h640dp")
    fun narrowScreenKeepsEveryControl() {
        val activity = launch(permissionAsked = true)
        waitForWaves(activity)
        shot(activity, "shelf_narrow")
        openSheet(activity)
        waitForWaves(activity)
        val root = activity.window.decorView
        val frame = root.findViewWithTag<View>("sheetframe")
        for (tag in listOf("star", "sheetmenu", "shuffle", "playbtn", "repeat", "sleeptimer")) {
            val v = root.findViewWithTag<View>(tag)
            val at = IntArray(2)
            v.getLocationInWindow(at)
            assertTrue("$tag inside the screen", at[0] >= 0 && at[0] + v.width <= frame.width)
            assertTrue("$tag is 48dp to touch", v.height >= 48 && v.width >= 48)
        }
        shot(activity, "sheet_narrow")
    }

    @Test
    fun onboardingCardShownOnFirstRun() {
        val activity = launch(permissionAsked = false)
        val texts = allTexts(activity.window.decorView)
        assertTrue(
            "permission card",
            texts.any { it.contains("ダウンロードした曲を、自動で棚に入れます") },
        )
        // Minimal audit W2/R8: the "1回だけ" fact moved into the heading
        // and the separate description line is gone.
        assertTrue(
            "heading carries the once-only fact (W1)",
            texts.any { it.contains("許可は1回だけ") },
        )
        assertTrue(
            "no separate permission description (W2)",
            texts.none { it.contains("あとからでもできます") },
        )
        waitForWaves(activity)
        shot(activity, "onboarding")
    }

    @Test
    fun twoTabsOnly_nowTabIsGone() {
        val activity = launch(permissionAsked = true)
        val root = activity.window.decorView
        assertTrue("shelf tab exists", root.findViewWithTag<View>("tab-0") != null)
        assertTrue("inbox tab exists", root.findViewWithTag<View>("tab-1") != null)
        // Minimal audit S2/O17: the 「いま」 tab (and its play-button-like
        // ▶ glyph) is abolished; the player is the mini player's sheet.
        assertTrue("no third tab (S2)", root.findViewWithTag<View>("tab-2") == null)
        val texts = allTexts(root)
        assertTrue("no now tab label", texts.none { it.contains("いま") && it.contains("▶") })
    }

    @Test
    fun playerSheetReachesEveryPlayerFeature() {
        val activity = launch(permissionAsked = true)
        openSheet(activity)
        waitForWaves(activity)
        val root = activity.window.decorView
        var texts = allTexts(root)
        assertTrue("song title", texts.any { it.contains("雨の日のテーマ") })
        assertTrue("segments", texts.containsAll(listOf("歌詞", "つぎ", "作った時")))
        assertTrue("sleep timer", texts.any { it == "タイマー" })
        assertTrue("shuffle button (#6)", root.findViewWithTag<View>("shuffle") != null)
        assertTrue("repeat button (#7)", root.findViewWithTag<View>("repeat") != null)
        assertTrue("seek buttons (#4)", texts.containsAll(listOf("−10秒", "+10秒")))
        assertTrue("speed label (#5)", texts.any { it == "1.0×" })
        assertTrue("when and with what it was made", texts.any { it.contains("Suno") })
        assertTrue("waveform is the seek bar", root.findViewWithTag<View>("seek") is WaveSeekBar)
        assertTrue("time", texts.any { it == "0:05 / 0:12" })
        assertTrue(
            "mini player hidden while sheet is open",
            root.findViewWithTag<View>("miniplayer").visibility == View.GONE,
        )
        shot(activity, "sheet")

        // Everything that is not playing lives in the 「…」.
        root.findViewWithTag<View>("sheetmenu").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            listOf("編集", "共有", "クロスフェードをオンにする", "v1を外す", "この曲を削除"),
            dialogItems(),
        )
        org.robolectric.shadows.ShadowDialog.getLatestDialog().dismiss()

        // The star belongs to the version being heard, not to the song.
        findLabeled(root, "v1を残す曲にする")!!.performClick()
        waitForLabel(root, "v1を残す曲から外す")

        // PB-02 regression: switching versions before anything has played
        // must still select the tapped version.
        root.findViewWithTag<View>("lane-ver-sample-ame-2").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        texts = allTexts(root)
        assertTrue("v2 selected at the same place", texts.any { it == "0:05 / 0:14" })
        assertTrue("v1 is now the one to switch to", root.findViewWithTag<View>("lane-ver-sample-ame-1") != null)

        assertTrue("v2 has its own star", findLabeled(root, "v2を残す曲にする") != null)
        assertTrue("v1 keeps its mark", findLabeled(root, "v1に切り替える、残す曲") != null)
        shot(activity, "sheet_version_star")

        findText(root, "つぎ")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("empty queue state (#13)", allTexts(root).any { it == "つぎの曲はまだありません" })
        findText(root, "作った時")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("date made", allTexts(root).any { it == "作った日" })

        val sheetFrame = root.findViewWithTag<View>("sheetframe")
        assertTrue("sheet rests at translationY 0 (OP-01)", sheetFrame.translationY == 0f)
        root.findViewWithTag<View>("grabber").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("sheet closed", allTexts(root).none { it == "作った時" })
        // The version changed, so the card's 続き is no longer the loaded
        // one: the mini player takes over.
        assertTrue("mini player after close", root.findViewWithTag<View>("miniplayer").visibility == View.VISIBLE)
    }

    @Test
    fun tappingSongPlaysInPlace_miniPlayerOpensSheet() {
        val activity = launch(permissionAsked = true)
        // Tap a listed song (not the resume song) on the shelf.
        val title = findText(activity.window.decorView, "駅前モーニング（サンプル）")
        assertTrue("song row exists", title != null)
        clickClickable(title!!)
        // v0.6.0: no jump to a player tab — the shelf stays on screen and
        // the mini player appears carrying the tapped song (Apple Music
        // style). Before, the tap switched tabs (and, with no controller,
        // silently played nothing).
        var texts = allTexts(activity.window.decorView)
        assertTrue("still on shelf after tap", texts.any { it == "棚" })
        assertTrue("player sheet not shown", texts.none { it == "作った時" })
        val mini = activity.window.decorView.findViewWithTag<View>("miniplayer")
        assertTrue("mini player visible after tap", mini != null && mini.visibility == View.VISIBLE)
        assertTrue(
            "mini player shows the tapped song",
            allTexts(mini!!).any { it == "駅前モーニング（サンプル）" },
        )
        // Tapping the mini player opens the player sheet for that song.
        mini.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        texts = allTexts(activity.window.decorView)
        assertTrue("player sheet opened from mini player", texts.any { it == "作った時" })
        assertTrue("sheet shows the tapped song", texts.any { it == "駅前モーニング（サンプル）" })
        val miniAfter = activity.window.decorView.findViewWithTag<View>("miniplayer")
        assertTrue(
            "mini player hidden while sheet is open",
            miniAfter != null && miniAfter.visibility == View.GONE,
        )
    }

    @Test
    fun filterHeadingsDoNotRepeatChips_versionBadgeIsCount() {
        val activity = launch(permissionAsked = true)
        val root = activity.window.decorView
        // STARRED: the heading that repeated the chip is gone (I15/R5);
        // the starred sample song is listed.
        val starChip = findText(root, "残す曲")
        assertTrue("star chip exists", starChip != null)
        starChip!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        var texts = allTexts(root)
        assertTrue("no repeating heading (I15)", texts.none { it == "★の曲" })
        assertTrue("starred song listed", texts.any { it == "駅前モーニング（サンプル）" })
        // UNHEARD: same for its heading; the two-version sample song
        // carries the compressed count badge instead of per-version
        // labels (I5/R9).
        val unheardChip = findText(root, "まだ聞いてない")
        assertTrue("unheard chip exists", unheardChip != null)
        unheardChip!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        texts = allTexts(root)
        assertTrue("no repeating heading (I15)", texts.none { it == "まだ聞いてない曲" })
        assertTrue("count badge (I5)", texts.any { it.endsWith(" ・ 2バージョン") })
        assertTrue("no per-version badge labels (I5)", texts.none { it == "v1" || it == "v2" })
    }

    @Test
    fun shelfResumeCardHidesWhileItsSongIsLoaded() {
        // Minimal audit R1, at the Screens level (deterministic): with
        // hideResumeCard the card disappears and the song returns to the
        // plain list; without it the card leads the shelf.
        val ctx = RuntimeEnvironment.getApplication()
        val song = Song("s1", "テスト曲", "テスト曲", 1_000, lyrics = "歌詞いちぎょう")
        val ver = SongVersion("v1", "s1", "v1", "file:///x.wav", "x.wav", 60_000)
        val snap = LibrarySnapshot(
            listOf(SongWithVersions(song, listOf(ver))),
            emptyList(),
            ResumePoint("s1", "v1", 5_000),
        )
        val cb = object : ScreenCallbacks {
            override fun onPlaySong(songId: String) {}
            override fun onOpenNow() {}
            override fun onClosePlayerSheet() {}
            override fun onTogglePlayPause() {}
            override fun onNextTrack() {}
            override fun onPreviousTrack() {}
            override fun onSelectVersion(versionId: String) {}
            override fun onToggleStar(versionId: String) {}
            override fun onSeekTo(positionMs: Long) {}
            override fun onSleepTimerTap() {}
            override fun onPermissionAllow() {}
            override fun onPermissionLater() {}
            override fun onPermissionSettings() {}
            override fun onPastePending(item: PendingItem) {}
            override fun onResolvePending(item: PendingItem, targetSongId: String?) {}
            override fun onSongLongPress(songId: String) {}
            override fun onToggleShuffle() {}
            override fun onToggleRepeat() {}
            override fun onSeekBy(deltaMs: Long) {}
            override fun onSpeedTap() {}
            override fun onSheetTab(index: Int) {}
            override fun onQueueMove(index: Int, delta: Int) {}
            override fun onQueueRemove(index: Int) {}
            override fun onQueueJump(index: Int) {}
            override fun onSheetMenu(song: Song, version: SongVersion) {}
            override fun onPendingMenu(item: PendingItem) {}
            override fun onPickSong(onPicked: (songId: String) -> Unit) {}
            override fun onCopyText(label: String, text: String) {}
            override fun onAuditionPending(item: PendingItem) {}
        }
        val actions = object : ShelfActions {
            override fun onSearchToggle() {}
            override fun onSearchQuery(query: String) {}
            override fun onSortTap() {}
            override fun onFilter(filter: ShelfFilter) {}
        }
        fun state(hideResumeCard: Boolean) = ShelfState(
            snap, ShelfFilter.RECENT,
            permissionAsked = true, hasPermission = true, hideResumeCard = hideResumeCard,
            searchOpen = false, searchQuery = "", sort = ShelfSort.NEWEST,
        )
        // The item list is the shelf's content; the views follow from it.
        assertTrue(
            "resume row in the item list",
            ShelfItems.build(state(false)).any { it is ShelfItem.Resume },
        )
        assertTrue(
            "resume row dropped from the item list (R1)",
            ShelfItems.build(state(true)).none { it is ShelfItem.Resume },
        )
        // And on screen: lay the list out in a real viewport.
        val list = ShelfList(ctx, cb, actions)
        list.update(state(false))
        layoutNow(list.view)
        assertTrue("resume card shown", allTexts(list.view).any { it.startsWith("続きから") })
        list.update(state(true))
        shadowOf(Looper.getMainLooper()).idle()
        layoutNow(list.view)
        val hiddenTexts = allTexts(list.view)
        assertTrue("resume card hidden (R1)", hiddenTexts.none { it.startsWith("続きから") })
        assertTrue("song back in the list (R1)", hiddenTexts.any { it == "テスト曲" })
    }

    @Test
    fun inboxShowsPendingItem() {
        val activity = launch(permissionAsked = true)
        clickTab(activity, 1)
        waitForWaves(activity)
        val root = activity.window.decorView
        val texts = allTexts(root)
        assertTrue("pending file", texts.any { it == "audio_20251201_night" })
        assertTrue("new song is the default", findText(root, "新しい曲にする") != null)
        assertTrue("paste and send", texts.containsAll(listOf("歌詞・プロンプトを貼る", "棚へ送る")))
        shot(activity, "inbox")

        // Picking a shelf song adds it as a chosen destination, with the
        // version it will become.
        clickClickable(findText(root, "棚の曲に足す")!!)
        assertTrue("shelf songs offered", dialogItems().contains("雨の日のテーマ（サンプル）"))
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog() as android.app.AlertDialog
        val index = dialogItems().indexOf("雨の日のテーマ（サンプル）")
        dialog.listView.performItemClick(null, index, index.toLong())
        shadowOf(Looper.getMainLooper()).idle()
        val picked = findText(root, "雨の日のテーマ（サンプル）に足す")
        assertTrue("picked song is a destination", picked != null)
        assertTrue("and it is selected", (picked!!.parent as View).isSelected)
        assertTrue("it becomes v3", findText(root, "v3になる") != null)

        // v0.9.0 (#25): the discard exit.
        findLabeled(root, "その他の操作")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("破棄する"), dialogItems())
    }

    @Test
    fun shelfSearchFiltersAcrossAllSongs() {
        // #19 (v0.9.0): the search chip opens a field; typing narrows
        // the shelf to matches across ALL songs (not just the chip
        // filter's set), and the resume card steps aside while typing.
        val activity = launch(permissionAsked = true)
        val root = activity.window.decorView
        val chip = findLabeled(root, "検索")
        assertTrue("search chip exists (#19)", chip != null)
        clickClickable(chip!!)
        val field = root.findViewWithTag<android.widget.EditText>("searchfield")
        assertTrue("search field opens (#19)", field != null)
        field!!.setText("駅前")
        shadowOf(Looper.getMainLooper()).idle()
        val texts = allTexts(root)
        assertTrue("match listed", texts.any { it == "駅前モーニング（サンプル）" })
        // The non-match leaves the LIST; the one remaining occurrence
        // is the mini player's title (it always shows the loaded song).
        assertTrue(
            "non-match hidden from list",
            texts.count { it == "雨の日のテーマ（サンプル）" } == 1,
        )
        assertTrue(
            "resume card hidden while searching",
            texts.none { it.startsWith("続きから") },
        )
        // Sort row is part of the shelf chrome now (#20).
        assertTrue("sort row (#20)", findLabeled(root, "並び替え：新しい順") != null)
    }

    @Test
    fun shelfSearchKeepsCursorPosition() {
        // OP-07: editing the MIDDLE of a query must be possible. Through
        // v0.11.0 the shelf was rebuilt per keystroke and the host had to
        // capture/restore the cursor; the list now only DIFFS its rows, so
        // the search field is the same View throughout and its focus and
        // cursor are simply never touched.
        val activity = launch(permissionAsked = true)
        val root = activity.window.decorView
        clickClickable(findLabeled(root, "検索")!!)
        val field = root.findViewWithTag<android.widget.EditText>("searchfield")
        assertTrue("search field opens", field != null)
        assertTrue("opening the search focuses the field", field!!.isFocused)
        field.setText("駅前")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(
            "the field is not rebuilt by the results update",
            root.findViewWithTag<android.widget.EditText>("searchfield") === field,
        )
        // Put the cursor after the first character and type there —
        // an Editable.replace, which is what a real keystroke does
        // (a programmatic setText would move the cursor itself and
        // prove nothing).
        field.requestFocus()
        field.setSelection(1)
        field.text.replace(1, 1, "X")
        shadowOf(Looper.getMainLooper()).idle()
        val after = root.findViewWithTag<android.widget.EditText>("searchfield")
        assertTrue("still the same field", after === field)
        assertTrue("focus kept while typing", field.isFocused)
        assertTrue(
            "cursor stays mid-text, not forced to end (OP-07): " +
                "selection=${field.selectionStart}",
            field.selectionStart == 2,
        )
        assertTrue("the query is what was typed", field.text.toString() == "駅X前")
    }

}
