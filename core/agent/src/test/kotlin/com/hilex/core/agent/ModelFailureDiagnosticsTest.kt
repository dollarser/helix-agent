package com.hilex.core.agent

import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelFailureDiagnostic
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ModelFailureDiagnosticsTest {
    @Test fun preservesAdapterFactsWhenProviderDisablesRetry() {
        val stream = ModelStreamState()
        stream.apply(
            ModelEvent.Error(
                ModelErrorCode.PROTOCOL,
                false,
                ModelFailureDiagnostic(
                    ModelFailureDiagnostic.Stage.HTTP,
                    ModelFailureDiagnostic.Reason.HTTP_STATUS,
                    httpStatus = 422,
                    requestId = "req-test-42",
                    adapterRetryable = true,
                ),
            ),
        )
        val result =
            Json
                .parseToJsonElement(
                    ModelFailureDiagnostics.record("PROTOCOL", stream, ModelRecoveryPolicy.decide(false, 0, stream)),
                ).jsonObject
        assertEquals("422", result.getValue("httpStatus").jsonPrimitive.content)
        assertEquals("req-test-42", result.getValue("requestId").jsonPrimitive.content)
        assertEquals("true", result.getValue("adapterRetryable").jsonPrimitive.content)
        assertEquals("false", result.getValue("retryable").jsonPrimitive.content)
        assertEquals("PROVIDER_RETRY_DISABLED", result.getValue("recoveryDecision").jsonPrimitive.content)
    }

    @Test fun partialToolStreamExplainsWhyItCannotReplayWithoutLoggingArguments() {
        val stream = ModelStreamState()
        stream.apply(
            ModelEvent.ToolCallStarted(
                0,
                com.hilex.core.model
                    .ToolCallId("call"),
                "write",
            ),
        )
        stream.apply(ModelEvent.ToolArgumentsDelta(0, "PRIVATE_SENTINEL"))
        stream.apply(ModelEvent.Error(ModelErrorCode.TRANSPORT, true))
        val result = ModelFailureDiagnostics.record("TRANSPORT", stream, ModelRecoveryPolicy.decide(true, 0, stream))
        assertFalse(result.contains("PRIVATE_SENTINEL"))
        val data = Json.parseToJsonElement(result).jsonObject
        assertEquals("true", data.getValue("hasToolFragments").jsonPrimitive.content)
        assertEquals("TOOL_FRAGMENTS", data.getValue("recoveryDecision").jsonPrimitive.content)
    }

    @Test fun retryAndExhaustionAreSeparateFacts() {
        val stream = ModelStreamState()
        stream.apply(ModelEvent.Error(ModelErrorCode.TIMEOUT, true))

        fun decision(
            retries: Int,
            eligible: Boolean = true,
        ) = Json
            .parseToJsonElement(
                ModelFailureDiagnostics.record(
                    "TIMEOUT",
                    stream,
                    ModelRecoveryPolicy.decide(true, retries, stream, eligible),
                ),
            ).jsonObject

        val limit = ModelRecoveryPolicy.MAX_RETRIES
        assertEquals("RETRY_PLANNED", decision(limit - 1).getValue("recoveryDecision").jsonPrimitive.content)
        val end = decision(limit)
        assertEquals("RETRY_LIMIT_REACHED", end.getValue("recoveryDecision").jsonPrimitive.content)
        assertEquals("true", end.getValue("pureInference").jsonPrimitive.content)
        assertEquals((limit + 1).toString(), end.getValue("attempt").jsonPrimitive.content)
        val excluded = decision(limit, eligible = false)
        assertEquals("REQUEST_EXCLUDED", excluded.getValue("recoveryDecision").jsonPrimitive.content)
        assertEquals("false", excluded.getValue("pureInference").jsonPrimitive.content)
    }
}
