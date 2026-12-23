package com.taigashinohara.amateurmusic

import android.app.Application
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What a tap on the widget's buttons does, before and after a first song. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerWidgetTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun widget(): View =
        PlayerWidgetProvider.buildViews(app).apply(app, FrameLayout(app))

    @Test
    fun beforeAnySongTheButtonsOpenTheApp() {
        for (id in listOf(R.id.widget_play, R.id.widget_next)) {
            val button = widget().findViewById<View>(id)
            button.performClick()
            assertEquals(
                MainActivity::class.java.name,
                shadowOf(app).nextStartedActivity?.component?.className,
            )
            assertEquals("アプリを開く", button.contentDescription)
        }
        assertTrue(shadowOf(app).broadcastIntents.isEmpty())
    }

    @Test
    fun onceASongWasPlayedTheButtonsControlPlayback() {
        PlayerWidgetProvider.saveNowPlaying(app, "雨の日", "s1", "v1", "Suno", "")
        val widget = widget()
        widget.findViewById<View>(R.id.widget_play).performClick()
        widget.findViewById<View>(R.id.widget_next).performClick()
        assertNull(shadowOf(app).nextStartedActivity)
        assertEquals(
            listOf(PlayerWidgetProvider.ACTION_TOGGLE, PlayerWidgetProvider.ACTION_NEXT),
            shadowOf(app).broadcastIntents.map { it.action },
        )
        assertEquals("再生", widget.findViewById<View>(R.id.widget_play).contentDescription)
        assertEquals("次の曲", widget.findViewById<View>(R.id.widget_next).contentDescription)
    }
}
