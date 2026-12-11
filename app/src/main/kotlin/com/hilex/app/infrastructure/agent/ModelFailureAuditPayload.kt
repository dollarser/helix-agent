package com.hilex.app.infrastructure.agent

import com.hilex.core.agent.ModelRecoveryPolicy
import com.hilex.core.storage.entity.ModelCallEntity
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/** Server prose expires in the diagnostic archive; stable execution/error facts remain in Room. */
internal fun durableModelFailurePayload(payload: String): String =
    JsonObject(Json.parseToJsonElement(payload).jsonObject.filterKeys { it in HISTORY_FIELDS }).toString()

internal fun ModelCallEntity.exhaustedPureInference(errorCode: String?): Boolean {
    val facts = failureFacts?.let(::parseFailureFacts) ?: return false
    return state == "FAILED" && !summaryRequest && errorCode in setOf("TIMEOUT", "PROTOCOL") &&
        facts["code"] == JsonPrimitive(errorCode) && facts.hasExhaustedInferenceBudget() &&
        (errorCode == "TIMEOUT" || facts["reason"] == JsonPrimitive("MISSING_TERMINAL"))
}

private fun parseFailureFacts(payload: String): JsonObject? =
    try {
        Json.parseToJsonElement(payload) as? JsonObject
    } catch (_: SerializationException) {
        null
    }

private fun JsonObject.hasExhaustedInferenceBudget(): Boolean {
    val limit = ModelRecoveryPolicy.MAX_RETRIES
    return get("pureInference") == JsonPrimitive(true) &&
        (get("retryLimit") as? JsonPrimitive)?.intOrNull == limit &&
        (get("attempt") as? JsonPrimitive)?.intOrNull == limit + 1 &&
        get("recoveryDecision") == JsonPrimitive(ModelRecoveryPolicy.Reason.RETRY_LIMIT_REACHED.name)
}

private val HISTORY_FIELDS =
    setOf(
        "code",
        "stage",
        "reason",
        "httpStatus",
        "attempt",
        "receiving",
        "hasText",
        "hasToolFragments",
        "recoveryDecision",
        "pureInference",
        "retryable",
        "providerAllowsRetry",
        "streamCompleted",
        "retryLimit",
        "requestId",
        "retryAfterMillis",
        "serverCode",
        "errorParameter",
        "serverError",
    )
