package com.taigashinohara.amateurmusic

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** What a tap on the widget's buttons does, before and after a first song. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerWidgetTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun widget(): View =
        PlayerWidgetProvider.buildViews(app).apply(app, FrameLayout(app))

    /** The picker inflates the bare layout; it must look like the placed widget. */
    @Test
    fun thePickerShowsTheFaceOfAFreshWidget() {
        val preview = LayoutInflater.from(app).inflate(R.layout.widget_player, FrameLayout(app), false)
        val placed = widget()
        for (id in listOf(R.id.widget_title, R.id.widget_sub)) {
            assertEquals(
                placed.findViewById<TextView>(id).text.toString(),
                preview.findViewById<TextView>(id).text.toString(),
            )
        }
        val a = art(preview)
        val b = art(placed)
        // Edges are anti-aliased differently; anything more is another picture.
        val different = (0 until SIZE * SIZE).count { i ->
            val p = a.getPixel(i % SIZE, i / SIZE)
            val q = b.getPixel(i % SIZE, i / SIZE)
            abs(Color.alpha(p) - Color.alpha(q)) > 64 || abs(Color.red(p) - Color.red(q)) > 64
        }
        assertTrue("$different pixels differ", different < SIZE * SIZE / 100)
        assertEquals(0xFF5B5573.toInt(), a.getPixel(SIZE / 2, SIZE / 4))
    }

    private fun art(view: View): Bitmap {
        val drawable = view.findViewById<ImageView>(R.id.widget_art).drawable
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, SIZE, SIZE)
        drawable.draw(Canvas(bitmap))
        return bitmap
    }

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

    private companion object {
        const val SIZE = 144
    }
}
