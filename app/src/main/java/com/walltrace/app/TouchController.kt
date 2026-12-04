package com.walltrace.app

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.walltrace.app.core.PictureState
import kotlin.math.atan2
import kotlin.math.hypot

/** One finger: tap to place, drag to move. Two fingers: pinch to resize, twist to rotate. */
class TouchController(
    private val onTap: (Float, Float) -> Unit,
    private val onDrag: (Float, Float, Float, Float) -> Unit,
    private val onPinchTwist: (Float, Float) -> Unit,
) : View.OnTouchListener {
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    private var multiTouch = false
    private var lastSpan = 0f
    private var lastAngle = 0f

    private fun span(e: MotionEvent) = hypot(e.getX(1) - e.getX(0), e.getY(1) - e.getY(0))

    // Screen y points down, so it is negated to make counter-clockwise positive.
    private fun angle(e: MotionEvent) =
        Math.toDegrees(atan2(-(e.getY(1) - e.getY(0)), e.getX(1) - e.getX(0)).toDouble()).toFloat()

    override fun onTouch(v: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
                dragging = false
                multiTouch = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouch = true
                if (e.pointerCount == 2) {
                    lastSpan = span(e)
                    lastAngle = angle(e)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Re-baseline using the two fingers that remain.
                if (e.pointerCount > 2) lastSpan = 0f
            }
            MotionEvent.ACTION_MOVE -> {
                if (e.pointerCount >= 2) {
                    val s = span(e)
                    val a = angle(e)
                    if (lastSpan > 0f && s > 0f) {
                        onPinchTwist(s / lastSpan, PictureState.normalizeDegrees(a - lastAngle))
                    }
                    lastSpan = s
                    lastAngle = a
                } else if (!multiTouch) {
                    val slop = ViewConfiguration.get(v.context).scaledTouchSlop
                    if (!dragging && hypot(e.x - downX, e.y - downY) > slop) dragging = true
                    if (dragging) {
                        onDrag(lastX, lastY, e.x, e.y)
                        lastX = e.x
                        lastY = e.y
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging && !multiTouch) {
                    v.performClick()
                    onTap(e.x, e.y)
                }
            }
        }
        return true
    }
}
