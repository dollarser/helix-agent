package com.hilex.tools.framework

import com.hilex.core.model.ApprovalWaitCancelledException
import com.hilex.core.model.ToolDispatchOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DispatchCancellationBoundaryTest {
    @Test fun commonApprovalWaitCancellationOnlyProvesNoExecutionBeforeStart() {
        val cancellation = ApprovalWaitCancelledException("synthetic pending request cancelled")
        assertEquals(ToolDispatchOutcome.Cancelled, thrownDispatchOutcome(false, false, cancellation))
        assertTrue(thrownDispatchOutcome(false, true, cancellation) is ToolDispatchOutcome.ExecutionFailed)
    }

    @Test fun arbitraryFailureDoesNotClaimCancellationBeforeExecution() {
        assertTrue(
            thrownDispatchOutcome(false, false, IllegalStateException("synthetic failure"))
                is ToolDispatchOutcome.ExecutionFailed,
        )
    }
}
