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
import java.io.File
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

    /** The sheet list only builds rows that are on screen. Walk every row
     *  so an assertion can see text that sits below the first viewport
     *  (the player header grew in v0.14, which pushed the info block down). */
    private fun sheetTexts(activity: MainActivity): List<String> {
        val frame = activity.window.decorView.findViewWithTag<ViewGroup>("sheetframe")
        val rv = frame.getChildAt(0) as androidx.recyclerview.widget.RecyclerView
        val seen = linkedSetOf<String>()
        val count = rv.adapter!!.itemCount
        for (i in 0 until count) {
            rv.scrollToPosition(i)
            shadowOf(Looper.getMainLooper()).idle()
            seen += allTexts(activity.window.decorView)
        }
        return seen.toList()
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
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (allTexts(activity.window.decorView).any { it.contains("サンプル") }) break
            Thread.sleep(100)
        }
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    private fun clickTab(activity: MainActivity, index: Int) {
        val tab = activity.window.decorView.findViewWithTag<View>("tab-$index")
        assertTrue("tab-$index exists", tab != null)
        tab.performClick()
        shadowOf(Looper.getMainLooper()).idle()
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
        val root = activity.window.decorView
        assertTrue("content height > 0", root.height > 0)
        val texts = allTexts(root)
        assertTrue("app title", texts.any { it.contains("アマチュアミュージック") })
        // DR-01 regression: the large title must fit on ONE line (at 34sp
        // it wrapped mid-word as 「アマチュアミュー／ジック」).
        val title = findText(root, "アマチュアミュージック")
        assertTrue("app title view exists", title != null)
        assertTrue("app title on one line (DR-01)", title!!.lineCount == 1)
        // Minimal audit I14/R6: the subtitle that restated the app name
        // under the title is gone.
        assertTrue("no restating subtitle (I14)", texts.none { it == "自分の生成曲の棚" })
        // Resume card does not duplicate the mini player when both show the same song.
        assertTrue("no duplicate resume card with mini player", texts.none { it == "続きから" || it == "続き" })
        assertTrue("sample song listed", texts.any { it.contains("雨の日のテーマ") })
        assertTrue("all filter chip", texts.any { it == "すべて" })
        assertTrue("filter chips", texts.any { it == "★だけ" })
        assertTrue("settings gear (R2-02)", texts.any { it == "⚙" })
        assertTrue("section heading matches sort", texts.any { it == "新しい順" })
        assertTrue("item count shown", texts.any { it.endsWith("曲") })
        // Play/pause uses crisp vector PlayPauseDrawable instead of Unicode ▶.
        assertTrue("no Unicode play glyph on shelf", texts.none { it == "▶" })
        assertTrue("mini player vector play button", root.findViewWithTag<View>("miniplaybtn") != null)
        val mini = activity.window.decorView.findViewWithTag<View>("miniplayer")
        assertTrue("mini player visible on shelf (v0.4.0)", mini != null && mini.visibility == View.VISIBLE)
        shot(activity, "shelf")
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
        // Open the sheet from the mini player.
        val mini = activity.window.decorView.findViewWithTag<View>("miniplayer")
        assertTrue("mini player visible", mini != null && mini.visibility == View.VISIBLE)
        mini!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        var texts = allTexts(activity.window.decorView)
        assertTrue("song title", texts.any { it.contains("雨の日のテーマ") })
        assertTrue("lyrics tab", texts.any { it == "歌詞" })
        assertTrue("prompt tab", texts.any { it == "生成情報" })
        assertTrue("sleep timer", texts.any { it.contains("スリープタイマー") })
        // v0.9.0 baseline additions, all inside the existing sheet:
        assertTrue("shuffle button (#6)", activity.window.decorView.findViewWithTag<View>("shuffle") != null)
        assertTrue("repeat button (#7)", activity.window.decorView.findViewWithTag<View>("repeat") != null)
        assertTrue("seek back (#4)", texts.any { it == "-10秒" })
        assertTrue("seek forward (#4)", texts.any { it == "+10秒" })
        assertTrue("speed label (#5)", texts.any { it == "1.0×" })
        assertTrue("volume label (#41)", texts.any { it == "音量" })
        assertTrue("volume slider (#41)", activity.window.decorView.findViewWithTag<View>("volumebar") != null)
        assertTrue("queue segment (#13)", texts.any { it == "つぎ" })
        // The footer (edit / playback settings / management links) is the
        // last row of the sheet's list: scroll to it, then back.
        scrollSheet(activity, toEnd = true)
        val footerTexts = allTexts(activity.window.decorView)
        assertTrue("song text edit (R2-03, +title #24)", footerTexts.any { it == "曲名・歌詞・プロンプトを編集" })
        assertTrue("delete song link (#25)", footerTexts.any { it == "この曲を削除" })
        assertTrue("crossfade setting (#8)", footerTexts.any { it == "クロスフェード" })
        assertTrue("unbundle link shortened (W6)", footerTexts.any { it == "バージョンを外す" })
        assertTrue(
            "old long unbundle link gone (W6)",
            footerTexts.none { it.contains("入れるへ戻す") },
        )
        scrollSheet(activity, toEnd = false)
        // The queue segment shows the (empty, in tests) queue state.
        val queueSeg = findText(activity.window.decorView, "つぎ")
        assertTrue("queue segment exists", queueSeg != null)
        queueSeg!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        texts = allTexts(activity.window.decorView)
        assertTrue("empty queue state (#13)", texts.any { it == "キューはまだありません" })
        val lyricsSeg = findText(activity.window.decorView, "歌詞")
        assertTrue("lyrics segment exists", lyricsSeg != null)
        lyricsSeg!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        // Minimal audit W6: the unbundle link is the short action label;
        // the destination is the confirmation dialog's job.
        assertTrue("unbundle link shortened (W6)", texts.any { it == "バージョンを外す" })
        assertTrue(
            "old long unbundle link gone (W6)",
            texts.none { it.contains("入れるへ戻す") },
        )
        // The canonical service line lives under the title (audit N6).
        assertTrue("service line", texts.any { it.contains("Suno") })
        val miniWhileOpen = activity.window.decorView.findViewWithTag<View>("miniplayer")
        assertTrue(
            "mini player hidden while sheet is open",
            miniWhileOpen != null && miniWhileOpen.visibility == View.GONE,
        )
        // PB-02 regression: switching versions before anything has played
        // (no controller in tests, empty queue on a device) must still
        // select the tapped version — the golden shows the v2 chip lit.
        val v2 = findText(activity.window.decorView, "v2")
        assertTrue("v2 chip exists", v2 != null)
        v2!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        texts = allTexts(activity.window.decorView)
        assertTrue("still on the song after version tap", texts.any { it.contains("雨の日のテーマ") })
        shot(activity, "sheet")
        // Minimal audit R2: the prompt tab no longer repeats service /
        // model — the line under the title is the one canonical place.
        val promptSeg = findText(activity.window.decorView, "生成情報")
        assertTrue("prompt segment exists", promptSeg != null)
        promptSeg!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val promptTexts = sheetTexts(activity)
        assertTrue("prompt body has the date made", promptTexts.any { it.contains("作った日") })
        assertTrue(
            "no service/model repeat in prompt tab (R2)",
            promptTexts.none { it.contains("サービス：") || it.contains("モデル：") },
        )
        scrollSheet(activity, toEnd = false)
        // OP-01: with animations disabled (test/reduced-motion path),
        // the opened sheet rests exactly in place — no residual slide
        // offset on its frame. On a device the same state is where the
        // spring lands.
        val sheetFrame = activity.window.decorView.findViewWithTag<View>("sheetframe")
        assertTrue("sheet frame found", sheetFrame != null)
        assertTrue(
            "sheet rests at translationY 0 (OP-01)",
            sheetFrame!!.translationY == 0f,
        )
        // The grabber closes the sheet and the mini player returns.
        val grabber = activity.window.decorView.findViewWithTag<View>("grabber")
        assertTrue("grabber exists", grabber != null)
        grabber!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        texts = allTexts(activity.window.decorView)
        assertTrue("sheet closed", texts.none { it == "生成情報" })
        val miniAfter = activity.window.decorView.findViewWithTag<View>("miniplayer")
        assertTrue(
            "mini player back after close",
            miniAfter != null && miniAfter.visibility == View.VISIBLE,
        )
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
        assertTrue("still on shelf after tap", texts.any { it == "アマチュアミュージック" })
        assertTrue("player sheet not shown", texts.none { it == "生成情報" })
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
        assertTrue("player sheet opened from mini player", texts.any { it == "生成情報" })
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
        val starChip = findText(root, "★だけ")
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
        assertTrue("count badge (I5)", texts.any { it == "v×2" })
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
            override fun onToggleStar(songId: String) {}
            override fun onSeekTo(positionMs: Long) {}
            override fun onSleepTimerTap() {}
            override fun onPermissionAllow() {}
            override fun onPermissionLater() {}
            override fun onPermissionSettings() {}
            override fun onUnbundleVersion(version: SongVersion) {}
            override fun onEditSongText(song: Song) {}
            override fun onPastePending(item: PendingItem) {}
            override fun onResolvePending(item: PendingItem, targetSongId: String?) {}
            override fun onSongLongPress(songId: String) {}
            override fun onToggleShuffle() {}
            override fun onToggleRepeat() {}
            override fun onSeekBy(deltaMs: Long) {}
            override fun onSpeedTap() {}
            override fun onVolumeChange(level: Int) {}
            override fun onSheetTab(index: Int) {}
            override fun onQueueMove(index: Int, delta: Int) {}
            override fun onQueueRemove(index: Int) {}
            override fun onQueueJump(index: Int) {}
            override fun onDeleteSong(song: Song) {}
            override fun onDiscardPending(item: PendingItem) {}
            override fun onCrossfadeToggle() {}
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
        assertTrue("resume card shown", allTexts(list.view).any { it == "続きから" })
        list.update(state(true))
        shadowOf(Looper.getMainLooper()).idle()
        layoutNow(list.view)
        val hiddenTexts = allTexts(list.view)
        assertTrue("resume card hidden (R1)", hiddenTexts.none { it == "続きから" || it == "続き" })
        assertTrue("song back in the list (R1)", hiddenTexts.any { it == "テスト曲" })
    }

    @Test
    fun inboxShowsPendingItem() {
        val activity = launch(permissionAsked = true)
        clickTab(activity, 1)
        val texts = allTexts(activity.window.decorView)
        assertTrue("pending count", texts.any { it.contains("未確定") })
        assertTrue("pending file", texts.any { it.contains("audio_20251201_night.wav") })
        // DR-05: both card actions exist; the golden shows them stacked
        // inside the card instead of overflowing its right edge.
        assertTrue("paste button (DR-05)", texts.any { it == "歌詞・プロンプトを貼る" })
        assertTrue("send-to-shelf button (DR-05)", texts.any { it == "棚へ送る" })
        // v0.9.0 (#25): the discard exit exists on the card too.
        assertTrue("discard link (#25)", texts.any { it == "破棄する" })
        shot(activity, "inbox")
    }

    @Test
    fun shelfSearchFiltersAcrossAllSongs() {
        // #19 (v0.9.0): the search chip opens a field; typing narrows
        // the shelf to matches across ALL songs (not just the chip
        // filter's set), and the resume card steps aside while typing.
        val activity = launch(permissionAsked = true)
        val root = activity.window.decorView
        val chip = findText(root, "検索")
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
            texts.none { it == "続きから" || it == "続き" },
        )
        // Sort row is part of the shelf chrome now (#20).
        assertTrue("sort row (#20)", texts.any { it.startsWith("並び替え：") })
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
        clickClickable(findText(root, "検索")!!)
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
