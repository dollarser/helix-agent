package com.hilex.core.agent

import com.hilex.core.agent.ModelRecoveryPolicy
import com.hilex.core.agent.ModelStreamState
import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelFailureDiagnostic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelRecoveryPolicyTest {
    @Test fun reasoningAlreadyDeliveredPreventsReplay() {
        val stream = ModelStreamState()
        stream.apply(ModelEvent.ReasoningDelta("partial reasoning"))
        stream.apply(ModelEvent.Error(ModelErrorCode.TRANSPORT, retryable = true))
        assertNull(ModelRecoveryPolicy.retryDelayMillis(true, 0, stream))
    }

    @Test fun evenAnEmptyToolStartPreventsReplay() {
        val stream = ModelStreamState()
        stream.apply(
            ModelEvent.ToolCallStarted(
                0,
                com.hilex.core.model
                    .ToolCallId("call"),
                "read",
            ),
        )
        stream.apply(ModelEvent.Error(ModelErrorCode.TRANSPORT, retryable = true))
        assertNull(ModelRecoveryPolicy.retryDelayMillis(true, 0, stream, jitter = 0.5))
    }

    @Test fun partialTextIsNotSilentlyReplayed() {
        val stream = ModelStreamState()
        stream.apply(ModelEvent.TextDelta("partial"))
        stream.apply(ModelEvent.Error(ModelErrorCode.TRANSPORT, retryable = true))
        assertNull(ModelRecoveryPolicy.retryDelayMillis(true, 0, stream, jitter = 0.5))
    }

    @Test fun transientEmptyInferenceAllowsFiveRetries() {
        val stream = ModelStreamState()
        stream.apply(ModelEvent.Error(ModelErrorCode.TRANSPORT, retryable = true))
        assertEquals(1_000L, ModelRecoveryPolicy.retryDelayMillis(true, 0, stream, jitter = 0.5))
        assertEquals(2_000L, ModelRecoveryPolicy.retryDelayMillis(true, 1, stream, jitter = 0.5))
        assertEquals(16_000L, ModelRecoveryPolicy.retryDelayMillis(true, 4, stream, jitter = 0.5))
        assertNull(ModelRecoveryPolicy.retryDelayMillis(true, 5, stream))
        assertNull(ModelRecoveryPolicy.retryDelayMillis(false, 0, stream))
    }

    @Test fun onlyLocalAccountUnavailabilityCanRecoverBeforeManagedDispatch() {
        val stream = ModelStreamState()

        fun unavailable(stage: ModelFailureDiagnostic.Stage) =
            ModelEvent.Error(
                ModelErrorCode.TRANSPORT,
                true,
                ModelFailureDiagnostic(stage, ModelFailureDiagnostic.Reason.ACCOUNT_STATE_UNAVAILABLE),
            )
        stream.apply(unavailable(ModelFailureDiagnostic.Stage.HTTP))
        assertEquals(false, ModelRecoveryPolicy.beforeAccountDispatch(stream))
        val local = ModelStreamState().apply { apply(unavailable(ModelFailureDiagnostic.Stage.CONFIGURATION)) }
        assertEquals(true, ModelRecoveryPolicy.beforeAccountDispatch(local))
    }

    @Test fun permanentFailureDoesNotRetry() {
        val stream = ModelStreamState()
        stream.apply(ModelEvent.Error(ModelErrorCode.TRANSPORT, retryable = false))
        assertNull(ModelRecoveryPolicy.retryDelayMillis(true, 0, stream, jitter = 0.5))
    }

    @Test fun retryAfterIsHonoredButPartialStreamsStillCannotReplay() {
        val stream = ModelStreamState()
        stream.apply(
            ModelEvent.Error(
                ModelErrorCode.RATE_LIMITED,
                true,
                com.hilex.core.model.ModelFailureDiagnostic(
                    com.hilex.core.model.ModelFailureDiagnostic.Stage.HTTP,
                    com.hilex.core.model.ModelFailureDiagnostic.Reason.HTTP_STATUS,
                    retryAfterMillis = 30_000,
                ),
            ),
        )
        assertEquals(30_000L, ModelRecoveryPolicy.retryDelayMillis(true, 0, stream, jitter = 0.5))
        stream.apply(ModelEvent.TextDelta("partial"))
        assertNull(ModelRecoveryPolicy.retryDelayMillis(true, 0, stream))
    }
}
