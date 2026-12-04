package com.hilex.extensions.mobileuse

import com.hilex.extensions.mobileuse.automation.AutomationWaitResult
import com.hilex.extensions.mobileuse.tools.AutomationTools
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

/** Confirmed facts only: never apply these results after dispatching an action or publishing an image. */
internal object AutomationTermination {
    private val cancelledBeforeDispatch =
        ToolExecutorResult.CancelledWithEffectTruth(
            "AUTOMATION_CANCELLED_BEFORE_DISPATCH",
            sideEffectFree = true,
            requiresReview = false,
        )
    private val deadlineBeforeDispatch =
        ToolExecutorResult.TimedOutWithEffectTruth(
            "AUTOMATION_DEADLINE_BEFORE_DISPATCH",
            sideEffectFree = true,
            requiresReview = false,
        )
    val observationCancelled =
        ToolExecutorResult.CancelledWithEffectTruth(
            "AUTOMATION_WAIT_CANCELLED",
            sideEffectFree = true,
            requiresReview = false,
        )
    val observationTimedOut =
        ToolExecutorResult.TimedOutWithEffectTruth(
            "AUTOMATION_DEADLINE_BEFORE_OBSERVATION",
            sideEffectFree = true,
            requiresReview = false,
        )

    fun expiredWait() = observationTimedOut.copy(auditDetail = waitAudit("DEADLINE_BEFORE_OBSERVATION", 0))

    fun cancelledWait(result: AutomationWaitResult): ToolExecutorResult {
        val fact = requireNotNull(result.cancellation)
        return observationCancelled.copy(auditDetail = waitAudit(fact.source.name, result.pollCount, fact.observedAt))
    }

    fun waitAudit(
        source: String,
        polls: Int,
        at: Instant = Instant.now(),
    ) = buildJsonObject {
        put("cancelSource", source)
        put("observedAtEpochMillis", at.toEpochMilli())
        put("pollCount", polls)
    }

    fun beforeDispatch(call: ExecutableToolCall): ToolExecutorResult? {
        val signal = call.cancel.observedWaitSource()
        return when {
            signal != null -> {
                if (call.toolName == AutomationTools.WAIT) {
                    cancelledBeforeDispatch.copy(auditDetail = waitAudit(signal.name, 0))
                } else {
                    cancelledBeforeDispatch
                }
            }

            !Instant.now().isBefore(call.deadline) -> {
                if (call.toolName == AutomationTools.WAIT) {
                    deadlineBeforeDispatch.copy(auditDetail = waitAudit("DEADLINE_BEFORE_DISPATCH", 0))
                } else {
                    deadlineBeforeDispatch
                }
            }

            else -> {
                null
            }
        }
    }
}
