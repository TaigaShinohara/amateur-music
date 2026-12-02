package com.taigashinohara.amateurmusic

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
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

    private fun launch(permissionAsked: Boolean): MainActivity {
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
        assertTrue("resume card", texts.any { it == "続きから" || it == "続き" })
        assertTrue("sample song listed", texts.any { it.contains("雨の日のテーマ") })
        assertTrue("filter chips", texts.any { it == "★だけ" })
        assertTrue("settings gear (R2-02)", texts.any { it == "⚙" })
        // DR-04: the resume song shows in the resume card and the mini
        // player only — it is no longer repeated as the first list row.
        assertTrue(
            "resume song not repeated in list (DR-04)",
            texts.count { it == "雨の日のテーマ（サンプル）" } == 2,
        )
        assertTrue("section heading without chip duplication (DR-04)", texts.any { it == "新着" })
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
        shot(activity, "onboarding")
    }

    @Test
    fun nowScreenShowsPlayerControls() {
        val activity = launch(permissionAsked = true)
        clickTab(activity, 1)
        var texts = allTexts(activity.window.decorView)
        assertTrue("song title", texts.any { it.contains("雨の日のテーマ") })
        assertTrue("lyrics tab", texts.any { it == "歌詞" })
        assertTrue("prompt tab", texts.any { it == "プロンプト・生成情報" })
        assertTrue("sleep timer", texts.any { it.contains("スリープタイマー") })
        assertTrue("song text edit (R2-03)", texts.any { it == "歌詞・プロンプトを編集" })
        assertTrue("unbundle link (R2-01)", texts.any { it.contains("入れるへ戻す") })
        val mini = activity.window.decorView.findViewWithTag<View>("miniplayer")
        assertTrue("mini player hidden on now screen (v0.4.0)", mini != null && mini.visibility == View.GONE)
        // PB-02 regression: switching versions before anything has played
        // (no controller in tests, empty queue on a device) must still
        // select the tapped version — the golden shows the v2 chip lit.
        val v2 = findText(activity.window.decorView, "v2")
        assertTrue("v2 chip exists", v2 != null)
        v2!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        texts = allTexts(activity.window.decorView)
        assertTrue("still on the song after version tap", texts.any { it.contains("雨の日のテーマ") })
        shot(activity, "now")
    }

    @Test
    fun tappingSongPlaysInPlace_miniPlayerOpensNow() {
        val activity = launch(permissionAsked = true)
        // Tap a listed song (not the resume song) on the shelf.
        val title = findText(activity.window.decorView, "駅前モーニング（サンプル）")
        assertTrue("song row exists", title != null)
        clickClickable(title!!)
        // v0.6.0: no jump to the Now tab — the shelf stays on screen and
        // the mini player appears carrying the tapped song (Apple Music
        // style). Before, the tap switched tabs (and, with no controller,
        // silently played nothing).
        var texts = allTexts(activity.window.decorView)
        assertTrue("still on shelf after tap", texts.any { it == "アマチュアミュージック" })
        assertTrue("now screen not shown", texts.none { it == "プロンプト・生成情報" })
        val mini = activity.window.decorView.findViewWithTag<View>("miniplayer")
        assertTrue("mini player visible after tap", mini != null && mini.visibility == View.VISIBLE)
        assertTrue(
            "mini player shows the tapped song",
            allTexts(mini!!).any { it == "駅前モーニング（サンプル）" },
        )
        // Tapping the mini player opens Now for that song.
        mini.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        texts = allTexts(activity.window.decorView)
        assertTrue("now screen opened from mini player", texts.any { it == "プロンプト・生成情報" })
        assertTrue("now shows the tapped song", texts.any { it == "駅前モーニング（サンプル）" })
        val miniAfter = activity.window.decorView.findViewWithTag<View>("miniplayer")
        assertTrue(
            "mini player hidden on now screen",
            miniAfter != null && miniAfter.visibility == View.GONE,
        )
    }

    @Test
    fun inboxShowsPendingItem() {
        val activity = launch(permissionAsked = true)
        clickTab(activity, 2)
        val texts = allTexts(activity.window.decorView)
        assertTrue("pending count", texts.any { it.contains("未確定") })
        assertTrue("pending file", texts.any { it.contains("audio_20251201_night.wav") })
        // DR-05: both card actions exist; the golden shows them stacked
        // inside the card instead of overflowing its right edge.
        assertTrue("paste button (DR-05)", texts.any { it == "歌詞・プロンプトを貼る" })
        assertTrue("send-to-shelf button (DR-05)", texts.any { it == "棚へ送る" })
        shot(activity, "inbox")
    }
}
