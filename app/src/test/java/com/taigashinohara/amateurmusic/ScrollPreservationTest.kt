package com.taigashinohara.amateurmusic

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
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

    private fun findList(root: View): RecyclerView? {
        if (root is RecyclerView) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findList(root.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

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
        val deadline = System.currentTimeMillis() + 40_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (allTexts(activity.window.decorView).any { it.contains("サンプル") }) break
            Thread.sleep(100)
        }
        shadowOf(Looper.getMainLooper()).idle()
        val root = activity.window.decorView
        val shelf = findList(root)
        assertTrue("shelf list exists", shelf != null)
        val title = findText(root, "棚")!!
        val fullTitlePx = title.textSize
        val restingOffset = shelf!!.computeVerticalScrollOffset()
        // Half-way through the header: it is still on screen, shrinking.
        shelf.scrollBy(0, 30)
        idle()
        // The offset is the list's own estimate (rows differ in height), so
        // it is compared with itself, not with the 30px asked for.
        val scrolled = shelf.computeVerticalScrollOffset()
        assertTrue("shelf actually scrolled (offset=$scrolled)", scrolled > restingOffset)
        assertTrue(
            "large title shrank with the scroll (${title.textSize} < $fullTitlePx)",
            title.textSize < fullTitlePx,
        )
        // A state change that re-renders: re-tap the active filter chip.
        val chip = findText(root, "すべて")
        assertTrue("all chip exists", chip != null)
        chip!!.performClick()
        idle()
        assertTrue(
            "same list instance — nothing was rebuilt",
            findList(root) === shelf,
        )
        assertTrue(
            "scroll position preserved across a re-render (OP-02): " +
                "${shelf.computeVerticalScrollOffset()}",
            shelf.computeVerticalScrollOffset() == scrolled,
        )
        // Leaving the tab and coming back keeps each list where it was.
        root.findViewWithTag<View>("tab-1").performClick()
        idle()
        assertTrue("inbox list shown", findList(root) !== shelf)
        root.findViewWithTag<View>("tab-0").performClick()
        idle()
        assertTrue("shelf list is back", findList(root) === shelf)
        assertTrue(
            "scroll position preserved across a tab round trip: " +
                "${shelf.computeVerticalScrollOffset()}",
            shelf.computeVerticalScrollOffset() == scrolled,
        )
    }
}
