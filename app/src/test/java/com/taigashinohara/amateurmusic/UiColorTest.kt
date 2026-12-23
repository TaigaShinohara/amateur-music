package com.taigashinohara.amateurmusic

import android.graphics.Color
import com.taigashinohara.amateurmusic.ui.Ui
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** WCAG 2.2 AA for every color pair the screens use: 4.5:1 for text, 3:1
 *  for waveforms and control outlines. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UiColorTest {

    @After
    fun tearDown() = RuntimeEnvironment.setQualifiers("notnight")

    private fun luminance(c: Int): Double {
        fun ch(v: Int) = (v / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * ch(Color.red(c)) + 0.7152 * ch(Color.green(c)) + 0.0722 * ch(Color.blue(c))
    }

    private fun check(name: String, a: Int, b: Int, atLeast: Double) {
        val (x, y) = luminance(a) to luminance(b)
        val ratio = (max(x, y) + 0.05) / (min(x, y) + 0.05)
        assertTrue("$name is ${"%.2f".format(ratio)}:1", ratio >= atLeast)
    }

    @Test
    fun everyPairIsReadable() {
        for (mode in listOf("notnight", "night")) {
            RuntimeEnvironment.setQualifiers(mode)
            Ui.applyTheme(RuntimeEnvironment.getApplication())
            for ((name, bg) in listOf("BG" to Ui.BG, "SURFACE" to Ui.SURFACE)) {
                check("$mode TEXT on $name", Ui.TEXT, bg, 4.5)
                check("$mode MUTED on $name", Ui.MUTED, bg, 4.5)
                check("$mode LIVE on $name", Ui.LIVE, bg, 4.5)
                check("$mode WAVE on $name", Ui.WAVE, bg, 3.0)
            }
            check("$mode ON_TEXT on TEXT", Ui.ON_TEXT, Ui.TEXT, 4.5)
            check("$mode TEXT on SEGMENT", Ui.TEXT, Ui.SEGMENT, 4.5)
            check("$mode TEXT on SURFACE_STRONG", Ui.TEXT, Ui.SURFACE_STRONG, 4.5)
        }
        Ui.SONG_COLORS.forEachIndexed { i, c -> check("tile $i", Color.WHITE, c, 4.5) }
    }
}
