package com.taigashinohara.amateurmusic.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.widget.SeekBar
import com.taigashinohara.amateurmusic.data.Waveform

/** Where the lists get waveforms from. [get] never waits: null means "not
 *  measured yet", and [request] asks for it. */
interface WaveSource {
    fun get(uri: String): Waveform?
    fun request(uri: String)

    object None : WaveSource {
        override fun get(uri: String): Waveform? = null
        override fun request(uri: String) {}
    }
}

/**
 * Draws a waveform as round-capped bars, the part before [fraction] in
 * [played] and the rest in [rest]. Until the file is measured the bars are
 * all the same minimum height: a flat line, not an invented shape.
 */
private class WaveBars(c: Context, barDp: Int, gapDp: Int) {
    private val bar = Ui.dp(c, barDp).toFloat()
    private val pitch = bar + Ui.dp(c, gapDp)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = bar
        strokeCap = Paint.Cap.ROUND
    }
    private var lines = FloatArray(0)
    private var forWidth = -1
    private var forHeight = -1

    var played = 0
    var rest = 0
    var fraction = 0f
    var wave: Waveform? = null
        set(value) {
            if (field !== value) forWidth = -1
            field = value
        }

    fun draw(canvas: Canvas, w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (w != forWidth || h != forHeight) layout(w, h)
        paint.color = rest
        canvas.drawLines(lines, paint)
        val x = w * fraction.coerceIn(0f, 1f)
        if (x <= 0f) return
        canvas.save()
        canvas.clipRect(0f, 0f, x, h.toFloat())
        paint.color = played
        canvas.drawLines(lines, paint)
        canvas.restore()
    }

    private fun layout(w: Int, h: Int) {
        forWidth = w
        forHeight = h
        val count = ((w - bar) / pitch).toInt() + 1
        // Spread the leftover so the last bar ends at the right edge.
        val step = if (count > 1) (w - bar) / (count - 1) else 0f
        val levels = wave?.bars(count)
        val reach = h / 2f - bar / 2f
        lines = FloatArray(count * 4)
        for (i in 0 until count) {
            val x = bar / 2f + i * step
            val half = (reach * (levels?.get(i) ?: 0f)).coerceAtLeast(bar * 0.4f)
            lines[i * 4] = x
            lines[i * 4 + 1] = h / 2f - half
            lines[i * 4 + 2] = x
            lines[i * 4 + 3] = h / 2f + half
        }
    }
}

/** A waveform to look at (mini player, resume card, unselected version). */
@SuppressLint("ViewConstructor")
class WaveView(c: Context, barDp: Int = 3, gapDp: Int = 2) : View(c) {
    private val bars = WaveBars(c, barDp, gapDp)

    var wave: Waveform?
        get() = bars.wave
        set(value) {
            bars.wave = value
            invalidate()
        }

    var fraction: Float
        get() = bars.fraction
        set(value) {
            if (value == bars.fraction) return
            bars.fraction = value
            invalidate()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        colors(Ui.TEXT)
    }

    fun colors(played: Int, rest: Int = Ui.WAVE) {
        bars.played = played
        bars.rest = rest
        invalidate()
    }

    override fun onDraw(canvas: Canvas) = bars.draw(canvas, width, height)
}

/**
 * The waveform that is also the seek bar. It is a platform SeekBar in
 * everything but looks, so dragging, keyboard and screen readers work as
 * they do on any other seek bar.
 */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
class WaveSeekBar(c: Context, private val onUserSeek: (Long) -> Unit) : SeekBar(c) {
    private val bars = WaveBars(c, 3, 2)

    var wave: Waveform?
        get() = bars.wave
        set(value) {
            bars.wave = value
            invalidate()
        }

    init {
        setPadding(0, 0, 0, 0)
        thumb = null
        splitTrack = false
        background = null
        colors(Ui.TEXT)
        setOnSeekBarChangeListener(object : OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                invalidate()
                if (fromUser) onUserSeek(p.toLong())
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    fun colors(played: Int, rest: Int = Ui.WAVE) {
        bars.played = played
        bars.rest = rest
        invalidate()
    }

    @Synchronized
    override fun onDraw(canvas: Canvas) {
        bars.fraction = if (max > 0) progress.toFloat() / max else 0f
        bars.draw(canvas, width, height)
    }
}

/** A song's tile: its own color with its own waveform in white. */
class WaveTile(c: Context) : View(c) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val radius = Ui.dp(c, Ui.RADIUS_TILE).toFloat()
    private val box = RectF()
    private var wave: Waveform? = null

    /** False while the tile still shows the not-measured-yet look. */
    val ready: Boolean get() = wave != null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun bind(seed: String, wave: Waveform?) {
        fill.color = Ui.artworkBaseColor(seed)
        this.wave = wave
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        box.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(box, radius, radius, fill)
        drawTileBars(canvas, box, wave)
    }

    companion object {
        /** The seven bars, shared with the home screen widget. */
        fun drawTileBars(canvas: Canvas, box: RectF, wave: Waveform?) {
            val n = Waveform.TILE_BARS
            val levels = wave?.tileBars(n)
            // On the 52dp tile: 3dp bars, 5dp apart, up to 26dp tall.
            val u = box.width() / 52f
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                strokeWidth = 3f * u
                strokeCap = Paint.Cap.ROUND
            }
            for (i in 0 until n) {
                val x = box.centerX() + (i - (n - 1) / 2f) * 5f * u
                val half = ((levels?.get(i) ?: 0f) * 11.5f * u).coerceAtLeast(0.5f * u)
                canvas.drawLine(x, box.centerY() - half, x, box.centerY() + half, paint)
            }
        }
    }
}
