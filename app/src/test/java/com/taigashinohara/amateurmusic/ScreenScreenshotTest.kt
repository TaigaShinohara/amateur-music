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

    @Test
    fun shelfShowsResumeCardAndSongs_notBlank() {
        val activity = launch(permissionAsked = true)
        val root = activity.window.decorView
        assertTrue("content height > 0", root.height > 0)
        val texts = allTexts(root)
        assertTrue("app title", texts.any { it.contains("アマチュアミュージック") })
        assertTrue("resume card", texts.any { it == "続きから" || it == "続き" })
        assertTrue("sample song listed", texts.any { it.contains("雨の日のテーマ") })
        assertTrue("filter chips", texts.any { it == "★だけ" })
        assertTrue("settings gear (R2-02)", texts.any { it == "⚙" })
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
        val texts = allTexts(activity.window.decorView)
        assertTrue("song title", texts.any { it.contains("雨の日のテーマ") })
        assertTrue("lyrics tab", texts.any { it == "歌詞" })
        assertTrue("prompt tab", texts.any { it == "プロンプト・生成情報" })
        assertTrue("sleep timer", texts.any { it.contains("スリープタイマー") })
        assertTrue("song text edit (R2-03)", texts.any { it == "歌詞・プロンプトを編集" })
        assertTrue("unbundle link (R2-01)", texts.any { it.contains("入れるへ戻す") })
        val mini = activity.window.decorView.findViewWithTag<View>("miniplayer")
        assertTrue("mini player hidden on now screen (v0.4.0)", mini != null && mini.visibility == View.GONE)
        shot(activity, "now")
    }

    @Test
    fun inboxShowsPendingItem() {
        val activity = launch(permissionAsked = true)
        clickTab(activity, 2)
        val texts = allTexts(activity.window.decorView)
        assertTrue("pending count", texts.any { it.contains("未確定") })
        assertTrue("pending file", texts.any { it.contains("audio_20251201_night.wav") })
        shot(activity, "inbox")
    }
}
