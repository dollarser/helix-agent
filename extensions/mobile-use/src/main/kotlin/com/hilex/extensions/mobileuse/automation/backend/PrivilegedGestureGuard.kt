package com.hilex.extensions.mobileuse.automation.backend

import com.hilex.extensions.mobileuse.automation.AutomationDeviceRequest
import com.hilex.extensions.mobileuse.automation.AutomationDisplayTarget
import com.hilex.extensions.mobileuse.automation.AutomationNodeBounds
import com.hilex.extensions.mobileuse.automation.AutomationPoint
import com.hilex.extensions.mobileuse.automation.AutomationWindowRegion
import com.hilex.extensions.mobileuse.automation.PrivilegedGestureReason
import com.hilex.extensions.mobileuse.automation.isWholeTaskTarget
import com.hilex.extensions.mobileuse.automation.privilegedGesturePermitted
import com.hilex.extensions.mobileuse.automation.sameWindow

/** Physical coordinates survive a window transition, but never a changed display mapping. */
internal data class GestureDisplay(
    val id: Int,
    val width: Int,
    val height: Int,
    val rotation: Int,
    val session: String = "",
)

internal fun AutomationDisplayTarget.gestureDisplay(): GestureDisplay =
    GestureDisplay(displayId, width, height, rotation, displaySession)

/** Authorization/cancellation is checked separately by the runner for every input event. */
internal class PrivilegedGestureGuard(
    private val request: AutomationDeviceRequest,
    private val target: () -> AutomationDisplayTarget?,
    private val display: () -> GestureDisplay,
    private val windows: () -> List<AutomationWindowRegion>,
) {
    private val pressDisplay = request.pressScope?.let { display() }
    var pressTarget: AutomationDisplayTarget? = null
        private set

    var refusal: String = "NOT_DISPATCHED"
        private set

    var reason: PrivilegedGestureReason? = null
        private set

    private fun refused(
        cause: PrivilegedGestureReason?,
        status: String = "TARGET_CHANGED",
    ): Boolean {
        refusal = status
        reason = cause
        return false
    }

    fun ready(entered: Boolean): Boolean =
        when {
            request.pressScope != null -> {
                directPress(entered, request.pressScope)
            }

            !entered -> {
                beforeDown()
            }

            // A shade/panel may replace the active root while this same authorized touch is held.
            request.wholeDisplay -> {
                requireNotNull(request.target).gestureDisplay() == display() ||
                    refused(PrivilegedGestureReason.DISPLAY_MAPPING_CHANGED)
            }

            else -> {
                withinApp()
            }
        }

    @Suppress("ReturnCount") // Each boundary has its own pre-dispatch refusal.
    private fun directPress(entered: Boolean, scope: com.hilex.core.policy.AutomationSessionScope): Boolean {
        val mapping = requireNotNull(pressDisplay)
        if (display() != mapping) return refused(PrivilegedGestureReason.DISPLAY_MAPPING_CHANGED)
        val point =
            request.strokes
                .single()
                .points
                .single()
        if (!AutomationNodeBounds(0, 0, mapping.width, mapping.height).contains(point)) {
            return refused(null, "INVALID_ARGUMENT")
        }
        if (entered && request.wholeDisplay) return true
        val current = target()
        if (current != null && current.gestureDisplay() != mapping) {
            return refused(PrivilegedGestureReason.DISPLAY_MAPPING_CHANGED)
        }
        if (current == null) {
            return (mapping.id == 0 && request.wholeDisplay) || refused(PrivilegedGestureReason.WINDOW_MISMATCH)
        }
        if (!scope.permitsPackage(current.packageName)) return refused(null, "TARGET_NOT_ALLOWLISTED")
        return admitPressWindow(current, point, entered)
    }

    private fun admitPressWindow(
        current: AutomationDisplayTarget,
        point: AutomationPoint,
        entered: Boolean,
    ): Boolean {
        if (!request.wholeDisplay && !current.bounds.contains(point)) return refused(null, "NOT_DISPATCHED")
        val covering = windows()
        val admitted = request.wholeDisplay || permitted(request.copy(target = current), current, covering)
        if (admitted &&
            !entered
        ) {
            pressTarget = current.takeIf { it.receivesPress(point, covering, request.wholeDisplay) }
        }
        return admitted
    }

    @Suppress("ReturnCount") // Validate execution identity and scope without rereading screen content.
    private fun beforeDown(): Boolean {
        val original = requireNotNull(request.target)
        val current = target()
        if (current != null && original.displaySession != current.displaySession) {
            return refused(PrivilegedGestureReason.WINDOW_MISMATCH)
        }
        if (current != null && original.gestureDisplay() != current.gestureDisplay()) {
            return refused(PrivilegedGestureReason.DISPLAY_MAPPING_CHANGED)
        }
        if (!original.sameWindow(current)) {
            return refused(PrivilegedGestureReason.WINDOW_MISMATCH)
        }
        val covering = windows()
        if (!original.isWholeTaskTarget(request.wholeDisplay) && covering.none { it.windowId == original.windowId }) {
            return refused(PrivilegedGestureReason.ORIGINAL_WINDOW_MISSING)
        }
        return permitted(request, requireNotNull(current), covering)
    }

    private fun withinApp(): Boolean {
        val original = requireNotNull(request.target)
        val current = target()
        // A new same-app window can be valid during a held touch. Check its actual covering windows.
        return when {
            current == null || original.packageName != current.packageName -> {
                refused(
                    PrivilegedGestureReason.WINDOW_MISMATCH,
                )
            }

            original.gestureDisplay() != current.gestureDisplay() -> {
                refused(
                    PrivilegedGestureReason.DISPLAY_MAPPING_CHANGED,
                )
            }

            else -> {
                permitted(request.copy(target = current), current, windows())
            }
        }
    }

    private fun permitted(
        bound: AutomationDeviceRequest,
        current: AutomationDisplayTarget,
        covering: List<AutomationWindowRegion>,
    ): Boolean {
        if (privilegedGesturePermitted(bound, current, covering)) return true
        // No unique active region means the platform did not establish occlusion. Keep the old
        // refusal status without claiming that some other window covered the path.
        val cause =
            when (covering.count { it.windowId == current.windowId }) {
                0 -> {
                    PrivilegedGestureReason.ORIGINAL_WINDOW_MISSING.takeIf {
                        current.windowId ==
                            request.target?.windowId
                    }
                }

                1 -> {
                    PrivilegedGestureReason.GESTURE_OCCLUDED
                }

                else -> {
                    null
                }
            }
        return refused(cause, "GESTURE_OCCLUDED")
    }
}

private fun AutomationNodeBounds.contains(point: AutomationPoint): Boolean {
    val withinX = point.x >= left && point.x < right
    return withinX && point.y >= top && point.y < bottom
}

private fun AutomationDisplayTarget.receivesPress(
    point: AutomationPoint,
    covering: List<AutomationWindowRegion>,
    wholeDisplay: Boolean,
): Boolean {
    val atPoint = covering.filter { it.bounds.contains(point) }
    if (atPoint.isEmpty()) return isWholeTaskTarget(wholeDisplay)
    val topLayer = atPoint.maxOf { it.layer }
    return bounds.contains(point) && atPoint.singleOrNull { it.layer == topLayer }?.windowId == windowId
}
