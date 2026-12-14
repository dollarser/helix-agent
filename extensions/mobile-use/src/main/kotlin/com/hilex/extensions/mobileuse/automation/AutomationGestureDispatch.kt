package com.hilex.extensions.mobileuse.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.hilex.tools.framework.ExecutableToolCall
import java.time.Instant

/** One physical gesture at a time; release only on the actual Android callback, not a watchdog timeout. */
internal class AutomationGestureDispatch(
    private val service: HelixAccessibilityService,
) {
    private val inFlight get() = service.physicalInput

    @Suppress("ReturnCount") // Pre-dispatch refusals and uncertain post-dispatch outcomes are distinct.
    fun execute(
        displayId: Int,
        session: ActiveAutomationSession,
        strokes: List<AutomationStroke>,
        call: ExecutableToolCall,
        admit: (ActiveAutomationSession) -> AutomationActionStatus?,
    ): AutomationActionResult {
        // A single Android StrokeDescription traverses a path at constant speed; do not fake a dwell.
        if (strokes.any { it.holdMillis > 0 }) {
            return AutomationActionResult(
                AutomationActionStatus.ACTION_NOT_SUPPORTED,
            )
        }
        val gesture = build(displayId, strokes)
        if (!callIsActive(call)) return notDispatched()
        val ticket = inFlight.acquire(AutomationRuntimePresentationFactory.borrow()) ?: return notDispatched()
        val presentation = service.runtimePresentation
        val hidden = presentation?.hideForOperation(call)
        if (presentation != null && hidden == null) {
            inFlight.release(ticket)
            return notDispatched()
        }
        hidden?.let { inFlight.attach(ticket, it) }
        val pending = PendingAutomationResult<AutomationActionResult>()
        val finishPhysicalOperation = { inFlight.release(ticket) }
        val callback = callback(pending, finishPhysicalOperation)
        var refusal: AutomationActionStatus? = null
        var entered = false
        try {
            val accepted =
                AutomationServiceController.withDeviceLease(session.id, mutation = true) { _, current ->
                    refusal = if (callIsActive(call)) admit(current) else AutomationActionStatus.ACTION_NOT_DISPATCHED
                    if (refusal != null) {
                        false
                    } else {
                        entered = true
                        service.dispatchGesture(gesture, callback, Handler(Looper.getMainLooper()))
                    }
                } == true
            if (!accepted) {
                finishPhysicalOperation()
                return AutomationActionResult(refusal ?: AutomationActionStatus.ACTION_NOT_DISPATCHED)
            }
            // Android cancellation may happen after partial motion. Never silently replay it.
            return pending.await(call) ?: AutomationActionResult(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN)
        } catch (_: RuntimeException) {
            return gestureFailure(entered, finishPhysicalOperation)
        } finally {
            pending.abandon()
        }
    }

    private fun gestureFailure(
        entered: Boolean,
        finish: () -> Unit,
    ): AutomationActionResult {
        if (entered) return AutomationActionResult(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN)
        finish()
        return notDispatched()
    }

    private fun callback(
        pending: PendingAutomationResult<AutomationActionResult>,
        finish: () -> Unit,
    ): AccessibilityService.GestureResultCallback =
        object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) {
                val status =
                    if (finishSafely(finish)) {
                        AutomationActionStatus.SUCCEEDED
                    } else {
                        AutomationActionStatus.ACTION_OUTCOME_UNKNOWN
                    }
                pending.complete(AutomationActionResult(status))
            }

            override fun onCancelled(gestureDescription: GestureDescription) {
                finishSafely(finish)
                pending.complete(AutomationActionResult(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN))
            }
        }

    @Suppress("TooGenericExceptionCaught") // NativeResource retains the failed cleanup fact; no success is returned.
    private fun finishSafely(finish: () -> Unit): Boolean =
        try {
            finish()
            true
        } catch (error: RuntimeException) {
            android.util.Log.e("MobileUseLifecycle", "Gesture cleanup failed: ${error.javaClass.simpleName}")
            false
        }

    private fun build(
        displayId: Int,
        strokes: List<AutomationStroke>,
    ): GestureDescription {
        val builder = GestureDescription.Builder()
        if (Build.VERSION.SDK_INT >= 30) builder.setDisplayId(displayId)
        strokes.forEach { stroke ->
            val path = Path()
            path.moveTo(stroke.points.first().x, stroke.points.first().y)
            stroke.points.drop(1).forEach { path.lineTo(it.x, it.y) }
            builder.addStroke(GestureDescription.StrokeDescription(path, stroke.startMillis, stroke.durationMillis))
        }
        return builder.build()
    }

    private fun callIsActive(call: ExecutableToolCall): Boolean =
        !call.cancel.isCancelled() && Instant.now().isBefore(call.deadline)

    private fun notDispatched() = AutomationActionResult(AutomationActionStatus.ACTION_NOT_DISPATCHED)
}
