package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.ui.SpringValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The analytic spring behind the sheet animation (OP-01): the math is
 * pinned here so the feel cannot silently change — same trajectory at
 * any frame rate, no ringing at the landing for z >= 1, exact settle.
 */
class SpringValueTest {

    private fun runToSettle(s: SpringValue, w: Float, z: Float, dt: Float, maxSteps: Int = 10_000): Int {
        var steps = 0
        while (steps < maxSteps) {
            steps++
            if (!s.step(dt, w, z)) break
        }
        return steps
    }

    @Test
    fun settlesExactlyOnTarget() {
        val s = SpringValue(1000f, target = 0f)
        runToSettle(s, 16f, 0.88f, 1f / 60f)
        assertEquals(0f, s.value, 0.0001f)
        assertEquals(0f, s.velocity, 0.0001f)
    }

    @Test
    fun frameRateIndependentTrajectory() {
        // The same spring stepped at 30fps and at 120fps must be at the
        // same place at the same wall-clock moment (closed-form, not
        // integration) — this is what keeps the landing identical on
        // every device.
        fun valueAfter(seconds: Float, dt: Float): Float {
            val s = SpringValue(1000f, target = 0f)
            var t = 0f
            while (t < seconds) {
                s.step(dt, 16f, 0.88f)
                t += dt
            }
            return s.value
        }
        val coarse = valueAfter(0.2f, 1f / 30f)
        val fine = valueAfter(0.2f, 1f / 120f)
        assertEquals(coarse, fine, 1.0f)
    }

    @Test
    fun criticallyDampedNeverOvershoots() {
        val s = SpringValue(0f, target = 100f)
        var steps = 0
        while (steps++ < 10_000) {
            val moving = s.step(1f / 60f, 32f, 1.0f)
            assertTrue("z=1 must not overshoot: ${s.value}", s.value <= 100.001f)
            if (!moving) break
        }
        assertEquals(100f, s.value, 0.0001f)
    }

    @Test
    fun sheetSpringSettlesWithinGate() {
        // Gate 7: daily motions land within ~400ms. The PRODUCTION
        // sheet spring crossing a full phone height must settle in
        // that window (w=16 measured 683ms and was stiffened to 28).
        val s = SpringValue(2500f, target = 0f)
        val steps = runToSettle(
            s,
            com.taigashinohara.amateurmusic.ui.Motion.SPRING_SHEET_W,
            com.taigashinohara.amateurmusic.ui.Motion.SPRING_SHEET_Z,
            1f / 60f,
        )
        val ms = steps * (1000f / 60f)
        assertTrue("sheet spring settled in ${ms}ms (gate: ~400ms)", ms <= 450f)
    }

    @Test
    fun retargetKeepsValueAndVelocity() {
        // Principle 5 (interruptible): a new goal mid-flight inherits
        // the current position and velocity — no jump, no restart.
        val s = SpringValue(1000f, target = 0f)
        repeat(6) { s.step(1f / 60f, 16f, 0.88f) }
        val vBefore = s.value
        val velBefore = s.velocity
        s.target = 1000f // user reverses: close -> open
        assertEquals(vBefore, s.value, 0.0001f)
        assertEquals(velBefore, s.velocity, 0.0001f)
        runToSettle(s, 16f, 0.88f, 1f / 60f)
        assertEquals(1000f, s.value, 0.0001f)
    }
}
