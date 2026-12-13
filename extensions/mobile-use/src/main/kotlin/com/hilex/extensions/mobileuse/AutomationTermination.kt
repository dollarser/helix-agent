package com.hilex.extensions.mobileuse

import com.hilex.extensions.mobileuse.automation.AutomationWaitResult
import com.hilex.extensions.mobileuse.tools.AutomationTools
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolDeadlineEffects
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

/** Confirmed facts only: never apply these results after dispatching an action or publishing an image. */
internal object AutomationTermination {
    private const val READ_ONLY =
        "MOBILE_USE_TIMEOUT_READ_ONLY: No device action or artifact publication was requested. " +
            "Check the selected backend and target, then obtain a fresh observation and tokens."
    private const val BEFORE =
        "MOBILE_USE_TIMEOUT_BEFORE_DISPATCH: No action or image publication was dispatched. " +
            "Check readiness and observe the current target before choosing a new call."
    private const val UNCERTAIN =
        "MOBILE_USE_TIMEOUT_UNCERTAIN: The action or publication may have occurred. " +
            "Do not replay it. Check current state with mobile_screen, or inspect existing artifacts first."

    val readOnly = ToolDeadlineEffects(READ_ONLY)
    val mutation = ToolDeadlineEffects(BEFORE, UNCERTAIN)

    private val cancelledBeforeDispatch =
        ToolExecutorResult.CancelledWithEffectTruth(
            "AUTOMATION_CANCELLED_BEFORE_DISPATCH",
            sideEffectFree = true,
            requiresReview = false,
        )
    val deadlineBeforeDispatch =
        ToolExecutorResult.TimedOutWithEffectTruth(
            BEFORE,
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
            READ_ONLY,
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

    fun beforeDispatch(
        call: ExecutableToolCall,
        effects: ToolDeadlineEffects? = null,
        admitMutation: Boolean = false,
    ): ToolExecutorResult? {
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
                val semanticRead = call.toolName == "mobile_screen" && retainsMobileUseOverlay(call.toolName, call.args)
                val timeout = if (effects === readOnly || semanticRead) observationTimedOut else deadlineBeforeDispatch
                if (call.toolName == AutomationTools.WAIT) {
                    timeout.copy(auditDetail = waitAudit("DEADLINE_BEFORE_DISPATCH", 0))
                } else {
                    timeout
                }
            }

            else -> {
                if (admitMutation && effects === mutation) call.beginDeadlineEffect?.invoke() else null
            }
        }
    }
}
