package com.taigashinohara.amateurmusic

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import com.taigashinohara.amateurmusic.ui.Motion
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
 * OP-02 (operability review v1): scroll positions survive render()
 * rebuilds. Runs on a SHORT viewport so the sample shelf genuinely
 * scrolls — at the screenshot tests' 915dp height it does not.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h400dp")
class ScrollPreservationTest {

    private fun allTexts(root: View): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v is TextView) v.text?.toString()?.let { out += it }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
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

    private fun findScrollView(root: View): ScrollView? {
        if (root is ScrollView) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findScrollView(root.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    @Test
    fun shelfScrollPositionSurvivesRebuild() {
        Motion.testAnimationsDisabled = true
        RuntimeEnvironment.getApplication()
            .getSharedPreferences("amateur", Context.MODE_PRIVATE)
            .edit().putBoolean("permissionAsked", true).apply()
        shadowOf(RuntimeEnvironment.getApplication()).declareComponentUnbindable(
            android.content.ComponentName(
                RuntimeEnvironment.getApplication(),
                com.taigashinohara.amateurmusic.playback.PlaybackService::class.java,
            ),
        )
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (allTexts(activity.window.decorView).any { it.contains("サンプル") }) break
            Thread.sleep(100)
        }
        shadowOf(Looper.getMainLooper()).idle()
        val root = activity.window.decorView
        val sv = findScrollView(root)
        assertTrue("shelf scroll view exists", sv != null)
        sv!!.scrollTo(0, 80)
        assertTrue("shelf actually scrolled (scrollY=${sv.scrollY})", sv.scrollY == 80)
        // A state change that re-renders: re-tap the active filter chip.
        val chip = findText(root, "最近作った")
        assertTrue("recent chip exists", chip != null)
        chip!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val rebuilt = findScrollView(root)
        assertTrue("scroll view rebuilt", rebuilt != null)
        assertTrue(
            "scroll position preserved across rebuild (OP-02): ${rebuilt!!.scrollY}",
            rebuilt.scrollY == 80,
        )
    }
}
