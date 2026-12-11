package com.hilex.app.agent

import com.hilex.app.infrastructure.agent.durableModelFailurePayload
import com.hilex.core.agent.ModelFailureDiagnostics
import com.hilex.core.agent.ModelRecoveryPolicy
import com.hilex.core.agent.ModelStreamState
import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelFailureDiagnostic
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelFailureAuditPayloadTest {
    @Test fun serverTextIsAvailableForExpiringDetailsButNeverCopiedIntoTheLongLivedAudit() {
        val stream = ModelStreamState()
        val diagnostic =
            ModelFailureDiagnostic(
                ModelFailureDiagnostic.Stage.HTTP,
                ModelFailureDiagnostic.Reason.HTTP_STATUS,
                httpStatus = 400,
                serverMessage = "Maximum context length is 32768",
                serverCode = "BadRequestError",
                errorParameter = "max_tokens",
            )
        stream.apply(ModelEvent.Error(ModelErrorCode.PROTOCOL, false, diagnostic))
        val full = ModelFailureDiagnostics.record("PROTOCOL", stream, ModelRecoveryPolicy.decide(true, 0, stream))
        assertTrue(full.contains("Maximum context length"))
        val durable = durableModelFailurePayload(full)
        assertFalse(durable.contains("serverMessage"))
        assertFalse(durable.contains("Maximum context length"))
        assertTrue(durable.contains("BadRequestError"))
        assertTrue(durable.contains("400"))
    }
}
