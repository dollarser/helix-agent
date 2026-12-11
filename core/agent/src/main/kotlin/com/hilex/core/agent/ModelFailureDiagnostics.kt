package com.hilex.core.agent

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Records the recovery policy decision for the failed ModelCall before any successor is registered. */
object ModelFailureDiagnostics {
    const val TYPE = "model.failure"
    const val MAX_BYTES = 4096

    @Suppress("CyclomaticComplexMethod") // Closed structural fields, never arbitrary diagnostic payloads.
    fun record(
        code: String?,
        stream: ModelStreamState,
        recovery: ModelRecoveryPolicy.Decision,
    ): String =
        buildJsonObject {
            put("code", code ?: "UNKNOWN")
            put("retryable", stream.retryableError)
            put("providerAllowsRetry", recovery.providerAllowsRetry)
            put("attempt", recovery.retries + 1)
            put("receiving", stream.receiving)
            put("hasText", stream.text.isNotBlank())
            put("hasToolFragments", stream.hasToolCallFragments)
            put("completedToolCalls", stream.finishedToolCalls.size)
            put("streamCompleted", stream.completed)
            put("recoveryDecision", recovery.reason.name)
            put("pureInference", recovery.pureInference)
            put("retryLimit", ModelRecoveryPolicy.MAX_RETRIES)
            recovery.delayMillis?.let { put("retryDelayMillis", it) }
            stream.failureDiagnostic?.let { failure ->
                put("stage", failure.stage.name)
                put("reason", failure.reason.name)
                failure.httpStatus?.let { put("httpStatus", it) }
                failure.responseType?.let { put("responseType", it.name) }
                put("receivedBytes", failure.receivedBytes)
                put("receivedChunks", failure.receivedChunks)
                put("elapsedMillis", failure.elapsedMillis)
                failure.requestId?.let { put("requestId", it) }
                failure.requestIdHash?.let { put("requestIdHash", it) }
                failure.adapterRetryable?.let { put("adapterRetryable", it) }
                failure.serverError?.let { put("serverError", it.name) }
                failure.errorBodyState?.let { put("errorBodyState", it.name) }
                failure.retryAfterMillis?.let { put("retryAfterMillis", it) }
                failure.serverMessage?.let { put("serverMessage", it) }
                failure.serverCode?.let { put("serverCode", it) }
                failure.errorParameter?.let { put("errorParameter", it) }
            }
        }.toString().also { check(it.toByteArray().size <= MAX_BYTES) }
}
