package com.hilex.tools.framework

import com.hilex.core.model.ApprovalWaitCancelledException
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.ToolDispatchOutcome
import java.util.concurrent.CancellationException

/** Classifies only trusted framework/broker state; a generic dependency error remains a failure. */
internal fun thrownDispatchOutcome(
    cancellationRequested: Boolean,
    executorEntered: Boolean,
    failure: Throwable,
): ToolDispatchOutcome {
    val cancelled =
        cancellationRequested || failure is CancellationException || failure is ApprovalWaitCancelledException
    return when {
        cancelled && !executorEntered -> {
            ToolDispatchOutcome.Cancelled
        }

        cancelled -> {
            ToolDispatchOutcome.ExecutionFailed(
                DispatchOutcomeCode.CANCELLED_AFTER_START,
                "Execution was interrupted after executor entry.",
                requiresReview = true,
            )
        }

        else -> {
            ToolDispatchOutcome.ExecutionFailed(
                DispatchOutcomeCode.TOOL_FAILED,
                "unexpected dispatch failure: ${failure::class.simpleName}",
                sideEffectFree = !executorEntered,
                requiresReview = executorEntered,
            )
        }
    }
}

/** Audit failure must propagate too, retaining the original failure as evidence. */
@Suppress("TooGenericExceptionCaught")
internal fun auditFailurePreservingCause(
    failure: Throwable,
    record: () -> Unit,
) {
    try {
        record()
    } catch (auditFailure: Throwable) {
        auditFailure.addSuppressed(failure)
        throw auditFailure
    }
}
