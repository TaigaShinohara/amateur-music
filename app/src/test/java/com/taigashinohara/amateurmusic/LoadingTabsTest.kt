package com.taigashinohara.amateurmusic

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import com.taigashinohara.amateurmusic.data.SampleData
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The tab bar is on screen before the library is: until the first snapshot
 *  lands it shows its real icons, and no "files waiting" dot. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h915dp")
class LoadingTabsTest {

    private val originalClock = SampleData.clock
    private val hold = CountDownLatch(1)

    @After
    fun release() {
        hold.countDown()
        SampleData.clock = originalClock
    }

    @Test
    fun tabsAreCompleteAndRespondWhileLoading() {
        // Seeding asks for the time first: holding it there keeps the
        // library loading for as long as the test needs.
        SampleData.clock = {
            hold.await(60, TimeUnit.SECONDS)
            originalClock()
        }
        shadowOf(RuntimeEnvironment.getApplication()).declareComponentUnbindable(
            android.content.ComponentName(
                RuntimeEnvironment.getApplication(),
                com.taigashinohara.amateurmusic.playback.PlaybackService::class.java,
            ),
        )
        val root = Robolectric.buildActivity(MainActivity::class.java).setup().get().window.decorView
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("still loading", root.findViewWithTag<View>("resumecard"))

        assertTabs(root, selected = 0)
        root.findViewWithTag<View>("tab-1").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTabs(root, selected = 1)
    }

    private fun assertTabs(root: View, selected: Int) {
        for (i in 0..1) {
            val tab = root.findViewWithTag<ViewGroup>("tab-$i")
            val iconBox = tab.getChildAt(0) as ViewGroup
            assertNotNull("tab-$i has its icon", (iconBox.getChildAt(0) as ImageView).drawable)
            assertEquals("tab-$i has no waiting dot", View.GONE, iconBox.getChildAt(1).visibility)
            assertEquals("tab-$i selection", i == selected, tab.isSelected)
            assertTrue("tab-$i is named", !tab.contentDescription.isNullOrEmpty())
        }
    }
}
