package com.hilex.app.eval

import android.app.UiAutomation
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import org.junit.Assert.assertTrue

internal fun verifyDesktopPreviewPinch(
    automation: UiAutomation,
    visibleWindow: () -> String?,
) {
    val framePattern = Regex("(?:frame|mFrame)=\\[(\\d+),(\\d+)]\\[(\\d+),(\\d+)]")

    fun frame(): Rect {
        val dump = requireNotNull(visibleWindow())
        check("isVisible=true" in dump)
        val bounds = requireNotNull(framePattern.find(dump)).groupValues.drop(1).map(String::toInt)
        return Rect(bounds[0], bounds[1], bounds[2], bounds[3])
    }
    val original = frame()
    pinchDesktopWindow(automation, original, 0.10f, 0.25f)
    val expanded = frame()
    assertTrue("Desktop pinch out: $original -> $expanded", expanded.width() > original.width() * 1.5f)
    pinchDesktopWindow(automation, expanded, 0.25f, 0.125f)
    val reduced = frame()
    assertTrue("Desktop pinch in: $expanded -> $reduced", reduced.width() < expanded.width() * 0.7f)
    android.util.Log.i("DesktopPreviewPinch", "Desktop window frames: $original -> $expanded -> $reduced")
}

private fun pinchDesktopWindow(
    automation: UiAutomation,
    bounds: Rect,
    start: Float,
    end: Float,
) {
    val downTime = SystemClock.uptimeMillis()

    fun send(
        action: Int,
        count: Int,
        radius: Float,
    ) {
        val properties =
            Array(count) { index ->
                MotionEvent.PointerProperties().apply {
                    id = index
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            }
        val coordinates =
            Array(count) { index ->
                MotionEvent.PointerCoords().apply {
                    x = bounds.exactCenterX()
                    y = bounds.exactCenterY() + bounds.height() * radius * (if (index == 0) -1 else 1)
                    pressure = 1f
                    size = 1f
                }
            }
        val event =
            MotionEvent.obtain(
                downTime,
                SystemClock.uptimeMillis(),
                action,
                count,
                properties,
                coordinates,
                0,
                0,
                1f,
                1f,
                0,
                0,
                InputDevice.SOURCE_TOUCHSCREEN,
                0,
            )
        try {
            assertTrue("System rejected action $action", automation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }
    send(MotionEvent.ACTION_DOWN, 1, start)
    send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, start)
    for (step in 1..8) {
        SystemClock.sleep(16)
        send(MotionEvent.ACTION_MOVE, 2, start + (end - start) * step / 8)
    }
    send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, end)
    send(MotionEvent.ACTION_UP, 1, end)
}
