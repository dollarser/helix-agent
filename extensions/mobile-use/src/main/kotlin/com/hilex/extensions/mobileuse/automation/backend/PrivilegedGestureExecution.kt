package com.hilex.extensions.mobileuse.automation.backend

import android.os.Parcel
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import com.hilex.extensions.mobileuse.automation.AutomationActionResult
import com.hilex.extensions.mobileuse.automation.AutomationDeviceRequest
import com.hilex.extensions.mobileuse.automation.PrivilegedGestureReason

internal data class PrivilegedGestureReply(
    val status: String,
    val reason: PrivilegedGestureReason?,
    val dispatchedTarget: com.hilex.extensions.mobileuse.automation.AutomationDisplayTarget? = null,
) {
    fun writeReason(reply: Parcel) = reply.writeString(reason?.name)

    companion object {
        fun readAction(
            reply: Parcel,
            status: String,
        ): AutomationActionResult {
            val raw = if (reply.dataAvail() > 0) reply.readString() else null
            val reason =
                PrivilegedGestureReason.entries.firstOrNull {
                    it.name == raw &&
                        when (status) {
                            "TARGET_CHANGED" -> it != PrivilegedGestureReason.GESTURE_OCCLUDED
                            "GESTURE_OCCLUDED" -> it == PrivilegedGestureReason.GESTURE_OCCLUDED
                            "OUTCOME_UNKNOWN" -> true
                            else -> false
                        }
                }
            return AutomationActionResult(shizukuActionStatus(status), privilegedGestureReason = reason)
        }
    }
}

/** Keep physical ownership through cleanup; cancellation never releases a still-held touch. */
internal class PrivilegedGestureExecution(
    private val screen: ShizukuHierarchy,
    private val allowed: () -> Boolean,
) {
    fun execute(request: AutomationDeviceRequest): PrivilegedGestureReply {
        val guard =
            PrivilegedGestureGuard(
                request,
                { screen.deviceTarget(allowVisualFallback = request.wholeDisplay) },
                screen::gestureDisplay,
                screen::windows,
            )
        var dispatchedTarget: com.hilex.extensions.mobileuse.automation.AutomationDisplayTarget? = null
        val status =
            PrivilegedGestureRunner(
                now = SystemClock::uptimeMillis,
                sleep = SystemClock::sleep,
                allowed = allowed,
                ready = guard::ready,
                inject = { step, downTime ->
                    if (step.action == MotionEvent.ACTION_DOWN) dispatchedTarget = guard.pressTarget
                    inject(step.action, step.touches, downTime)
                },
                refusal = { guard.refusal },
            ).execute(privilegedGesturePlan(request.strokes))
        return PrivilegedGestureReply(status, guard.reason, dispatchedTarget)
    }

    private fun inject(
        action: Int,
        touches: List<PrivilegedTouch>,
        downTime: Long,
    ): Boolean {
        val properties =
            touches.map {
                MotionEvent.PointerProperties().apply {
                    id = it.id
                    toolType =
                        MotionEvent.TOOL_TYPE_FINGER
                }
            }
        val coordinates =
            touches.map {
                MotionEvent.PointerCoords().apply {
                    x = it.point.x
                    y = it.point.y
                    pressure =
                        1f
                    size = 1f
                }
            }
        val event =
            MotionEvent.obtain(
                downTime,
                SystemClock.uptimeMillis(),
                action,
                touches.size,
                properties.toTypedArray(),
                coordinates.toTypedArray(),
                0,
                0,
                1f,
                1f,
                0,
                0,
                InputDevice.SOURCE_TOUCHSCREEN,
                0,
            )
        return try {
            screen.inject(event)
        } finally {
            event.recycle()
        }
    }
}
