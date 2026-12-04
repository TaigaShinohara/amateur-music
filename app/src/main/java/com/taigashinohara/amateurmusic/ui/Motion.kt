package com.taigashinohara.amateurmusic.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.provider.Settings
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.View
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Motion foundation (operability review v1, OP-01/OP-04/OP-05/OP-14).
 *
 * Tokens and rules come from the pleasant_motion skill: a movement exists
 * only to carry a meaning (state change / causality / spatial continuity /
 * feedback), daily motions stay within 400ms, springs are the means for
 * anything interruptible, and reduced-motion always lands on the final
 * state instantly. Numbers live here — screens never invent their own.
 */
object Motion {
    // Duration tokens (ms): feedback / state change / screen transition.
    const val FAST_MS = 150L
    const val BASE_MS = 250L
    const val SLOW_MS = 350L

    // Spring tokens (analytic solution, see SpringValue). The sheet is a
    // large surface: w=28, z=0.88 settles a full-height travel in
    // ~0.42s — inside gate 7's ~400ms — with a whisper of overshoot
    // (0.3%). w=16 measured 683ms in SpringValueTest: too stately.
    const val SPRING_SHEET_W = 28f
    const val SPRING_SHEET_Z = 0.88f

    /** Test hook: JVM screenshot tests capture the RESTING state, so
     *  they disable animation up front and every motion lands instantly
     *  (the same code path reduced-motion takes on a device). */
    @Volatile
    var testAnimationsDisabled = false

    /** True when motion may run: not disabled by tests, and the device
     *  has not asked for reduced motion (animator duration scale 0 —
     *  OP-14 / gate 8: the final state appears immediately instead). */
    fun animationsEnabled(context: Context): Boolean {
        if (testAnimationsDisabled) return false
        val scale = try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        } catch (_: Exception) {
            1f
        }
        return scale > 0f && ValueAnimator.areAnimatorsEnabled()
    }

    enum class Haptic { TICK, CONFIRM, LONG_PRESS }

    /** Small tactile answers at the moments a state is decided (OP-05):
     *  star toggles, chip/segment selection, sheet open/close, and the
     *  long-press that opens the queue menu. Nothing else — haptics on
     *  every tap would be noise, not feedback. */
    fun haptic(view: View, kind: Haptic) {
        val constant = when (kind) {
            Haptic.TICK -> HapticFeedbackConstants.CONTEXT_CLICK
            Haptic.CONFIRM ->
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    HapticFeedbackConstants.CONFIRM
                } else {
                    HapticFeedbackConstants.VIRTUAL_KEY
                }
            Haptic.LONG_PRESS -> HapticFeedbackConstants.LONG_PRESS
        }
        view.performHapticFeedback(constant)
    }

    /**
     * Press feedback (OP-04): a foreground ripple clipped to the view's
     * own silhouette, so every tappable element answers the press in the
     * same language. [radiusDp] < 0 draws an oval (round buttons);
     * [onAccent] lightens the ripple for elements sitting on the red
     * accent fill. Views keep their existing backgrounds — the ripple is
     * a foreground, so custom GradientDrawable surfaces keep working.
     */
    fun pressable(view: View, radiusDp: Int, onAccent: Boolean = false) {
        val c = view.context
        val color = when {
            onAccent -> 0x40FFFFFF
            Ui.isDark() -> 0x33FFFFFF
            else -> 0x1F000000
        }
        val mask = GradientDrawable().apply {
            if (radiusDp < 0) {
                shape = GradientDrawable.OVAL
            } else {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = Ui.dp(c, radiusDp).toFloat()
            }
            setColor(Color.WHITE)
        }
        view.foreground = RippleDrawable(ColorStateList.valueOf(color), null, mask)
    }
}

/**
 * An analytic (closed-form) spring — the Fluid recipe carried over from
 * the pleasant_motion skill's reference. Position and velocity are
 * computed directly from elapsed time, so the trajectory is identical at
 * 30fps and 120fps and the landing never rings. Retargeting keeps the
 * current value AND velocity, which is what makes an animation
 * interruptible instead of jumpy (principle 5).
 *
 * Pure Kotlin (no Android types) so the JVM tests can pin the math.
 */
class SpringValue(
    var value: Float,
    var velocity: Float = 0f,
    var target: Float = value,
) {
    /**
     * Advances the spring by [dtSeconds]. Returns true while it is still
     * moving; on settle the value snaps exactly onto the target.
     */
    fun step(dtSeconds: Float, w: Float, z: Float): Boolean {
        if (!(dtSeconds > 0f) || dtSeconds.isInfinite()) return value != target
        val dt = dtSeconds.toDouble()
        val omega = w.toDouble()
        val zeta = z.toDouble()
        val d = value.toDouble() - target
        val v = velocity.toDouble()
        val newX: Double
        val newV: Double
        when {
            zeta < 1.0 -> {
                val wd = omega * sqrt(1.0 - zeta * zeta)
                val e = exp(-zeta * omega * dt)
                val c = cos(wd * dt)
                val s = sin(wd * dt)
                val b = (v + zeta * omega * d) / wd
                newX = target + e * (d * c + b * s)
                newV = e * (v * c - ((zeta * omega * v + omega * omega * d) / wd) * s)
            }
            zeta == 1.0 -> {
                val e = exp(-omega * dt)
                val b = v + omega * d
                newX = target + e * (d + b * dt)
                newV = e * (v - omega * b * dt)
            }
            else -> {
                val k = omega * sqrt(zeta * zeta - 1.0)
                val r1 = -zeta * omega + k
                val r2 = -zeta * omega - k
                val a = (v - r2 * d) / (r1 - r2)
                val b = d - a
                newX = target + a * exp(r1 * dt) + b * exp(r2 * dt)
                newV = a * r1 * exp(r1 * dt) + b * r2 * exp(r2 * dt)
            }
        }
        value = newX.toFloat()
        velocity = newV.toFloat()
        // Settle window in the caller's units (px for the sheet): close
        // and slow enough reads as landed; snap so the resting state is
        // exact, never a pixel off.
        if (kotlin.math.abs(value - target) < 0.5f && kotlin.math.abs(velocity) < 5f) {
            value = target
            velocity = 0f
            return false
        }
        return true
    }
}

/**
 * Drives one [SpringValue] on the Choreographer. One driver per animated
 * value; when the spring settles the frame loop stops (gate 9 — nothing
 * keeps running off-screen). [retarget] mid-flight is the interrupt path:
 * the new goal inherits the current position and velocity.
 */
class SpringDriver(
    val spring: SpringValue,
    private val w: Float,
    private val z: Float,
    private val apply: (Float) -> Unit,
    private val onSettled: () -> Unit = {},
) {
    private val choreographer = Choreographer.getInstance()
    private var running = false
    private var lastNanos = 0L

    val isRunning: Boolean get() = running

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val dt = if (lastNanos == 0L) {
                1f / 60f
            } else {
                ((frameTimeNanos - lastNanos) / 1e9f).coerceIn(0.001f, 0.05f)
            }
            lastNanos = frameTimeNanos
            val moving = spring.step(dt, w, z)
            apply(spring.value)
            if (moving) {
                choreographer.postFrameCallback(this)
            } else {
                running = false
                onSettled()
            }
        }
    }

    fun start() {
        if (running) return
        running = true
        lastNanos = 0L
        choreographer.postFrameCallback(frameCallback)
    }

    fun retarget(newTarget: Float) {
        spring.target = newTarget
        start()
    }

    fun cancel() {
        running = false
        choreographer.removeFrameCallback(frameCallback)
    }
}
