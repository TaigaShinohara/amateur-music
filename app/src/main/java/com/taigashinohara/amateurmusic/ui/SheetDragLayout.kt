package com.taigashinohara.amateurmusic.ui

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/** What the drag-to-dismiss layout needs from the screen that owns the
 *  sheet (the slide spring and the open/closed state stay there). */
interface SheetHost {
    val isSheetOpen: Boolean

    /** A finger took over: stop any slide animation and forget a close
     *  that was in flight. */
    fun onSheetDragStarted()

    fun sheetHeightPx(): Float

    /** The drag passed the dismiss threshold (or was flung down). */
    fun closeSheet(velocity: Float)

    /** The drag was released short of dismissing: spring back to rest. */
    fun springSheetHome(fromTranslationY: Float, velocity: Float)
}

/**
 * Expanded player sheet container with smooth vertical drag-to-dismiss:
 * intercepts downward drags when the inner list is scrolled to its top
 * or when starting from the top grabber/header area. Sheet follows the
 * finger via translationY, dismisses past threshold or downward fling,
 * otherwise springs back cleanly.
 */
class SheetDragLayout(context: Context, private val host: SheetHost) : FrameLayout(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var startX = 0f
    private var startY = 0f
    private var startRawY = 0f
    private var startTranslationY = 0f
    private var canDrag = false
    private var dragging = false
    private var velocityTracker: VelocityTracker? = null

    /** True while the sheet's list is at its very top (or absent), so a
     *  downward drag belongs to the sheet, not to the list. */
    private fun innerAtTop(): Boolean {
        val list = getChildAt(0) as? RecyclerView ?: return true
        return !list.canScrollVertically(-1)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!host.isSheetOpen) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = ev.x
                startY = ev.y
                startRawY = ev.rawY
                startTranslationY = translationY
                val inTopHeader = ev.y <= paddingTop + Ui.dp(context, 72)
                canDrag = inTopHeader || innerAtTop()
                dragging = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                val dx = ev.x - startX
                val dy = ev.y - startY
                if (!dragging && canDrag && dy > touchSlop && abs(dy) > abs(dx) &&
                    (startY <= paddingTop + Ui.dp(context, 72) || innerAtTop())
                ) {
                    dragging = true
                    host.onSheetDragStarted()
                    startRawY = ev.rawY
                    startTranslationY = translationY
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                return false
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.recycle()
                velocityTracker = null
                dragging = false
                canDrag = false
                return false
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!host.isSheetOpen) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                val dy = ev.rawY - startRawY
                if (!dragging && canDrag && dy > touchSlop) {
                    dragging = true
                    host.onSheetDragStarted()
                    startRawY = ev.rawY
                    startTranslationY = translationY
                }
                if (dragging) {
                    translationY = (startTranslationY + (ev.rawY - startRawY)).coerceAtLeast(0f)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    velocityTracker?.addMovement(ev)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vy = velocityTracker?.yVelocity ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null
                    dragging = false
                    canDrag = false
                    val dismissThreshold = host.sheetHeightPx() * 0.22f
                    val flingThreshold = Ui.dp(context, 350).toFloat()
                    if (ev.actionMasked == MotionEvent.ACTION_UP &&
                        (translationY > dismissThreshold || vy > flingThreshold)
                    ) {
                        host.closeSheet(vy.coerceAtLeast(0f))
                    } else if (!Motion.animationsEnabled(context)) {
                        translationY = 0f
                    } else {
                        host.springSheetHome(translationY, vy)
                    }
                    return true
                }
                velocityTracker?.recycle()
                velocityTracker = null
            }
        }
        return super.onTouchEvent(ev)
    }
}
