package com.hilex.app.diagnostics

import com.hilex.core.model.MessageRefEntry
import com.hilex.core.storage.dao.TraceModelRow
import com.hilex.core.storage.dao.TraceRows
import com.hilex.core.storage.entity.MessageEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.IOException

/** Content-free projection. A manifest reference is not a provider acknowledgement. */
data class TurnTrace(
    val turnId: String,
    val modelCalls: List<TraceModelCall>,
    val toolCalls: List<TraceToolCall>,
)

data class TraceModelCall(
    val id: String,
    val state: String,
    val createdAt: Long,
    val settledAt: Long?,
    val model: String?,
    val inputTokens: Long?,
    val outputTokens: Long?,
    val deliveries: List<TraceDeliveryAttempt> = emptyList(),
)

data class TraceDeliveryAttempt(
    val attempt: Int,
    val stage: String,
    val other: Int,
    val results: List<TraceResultDelivery>,
)

data class TraceResultDelivery(
    val position: Int,
    val tool: String,
    val text: String,
    val images: Int,
    val omitted: String?,
)

data class TraceToolCall(
    val id: String,
    val name: String,
    val state: String,
    val modelCallId: String?,
    val resultReferencedByModelCallId: String?,
)

internal const val MAX_RESULT_ENVELOPE_BYTES = 64 * 1024

internal fun TraceRows.projectTurnTrace(readEnvelope: (MessageEntity) -> String?): TurnTrace {
    val references = resultReferences(readEnvelope)
    val toolCalls = tools.map { TraceToolCall(it.id, it.name, it.state, it.modelCallId, references[it.id]) }
    return TurnTrace(turn.id, models.map { it.project() }, toolCalls)
}

private fun TraceRows.resultReferences(readEnvelope: (MessageEntity) -> String?): Map<String, String> {
    val requests =
        models
            .flatMap { model -> model.toolMessageIds().map { id -> id to model } }
            .groupBy({ it.first }, { it.second })
    val toolsByReference = tools.associateBy { "${turn.id}/${it.callId}" }
    val origins = models.associate { it.id to it.ordinal }
    val references = mutableMapOf<String, TraceModelRow>()
    resultMessages.forEach { message ->
        val candidates = requests[message.id] ?: return@forEach
        val body = readResultObject(message, readEnvelope) ?: return@forEach
        val tool = toolsByReference[body["callRef"].text()]?.takeIf { it.name == body["tool"].text() } ?: return@forEach
        val origin = origins[tool.modelCallId] ?: return@forEach
        val earliest = candidates.firstOrNull { it.ordinal > origin } ?: return@forEach
        if (earliest.ordinal < (references[tool.id]?.ordinal ?: Long.MAX_VALUE)) references[tool.id] = earliest
    }
    return references.mapValues { it.value.id }
}

private fun readResultObject(
    message: MessageEntity,
    readEnvelope: (MessageEntity) -> String?,
): JsonObject? =
    try {
        readEnvelope(message).obj()
    } catch (_: IllegalArgumentException) {
        null // Missing, oversized or hash-mismatched content is not evidence of a result reference.
    } catch (_: IOException) {
        null
    }

private fun TraceModelRow.project(): TraceModelCall {
    val counts = usage.obj()
    return TraceModelCall(
        id,
        state,
        createdAt,
        settledAt,
        providerSnapshot.obj()?.get("model").text(),
        counts?.get("inputTokens").number(),
        counts?.get("outputTokens").number(),
        deliveries(),
    )
}

private fun TraceModelRow.deliveries(): List<TraceDeliveryAttempt> {
    val manifest = requestManifest.obj()?.takeIf { it["c"].text() == id }
    val attempts = manifest?.get("delivery") as? JsonArray ?: return emptyList()
    return attempts.take(3).mapNotNull { value ->
        val record = value as? JsonObject ?: return@mapNotNull null
        val stage =
            record["stage"].text()?.takeIf { it in setOf("COMPILED", "ENCODED", "BODY_WRITTEN") }
                ?: return@mapNotNull null
        val entries = record["results"] as? JsonArray ?: return@mapNotNull null
        TraceDeliveryAttempt(
            record["attempt"].number()?.toInt() ?: return@mapNotNull null,
            stage,
            record["other"].number()?.toInt() ?: 0,
            entries.take(32).mapNotNull(::projectDelivery),
        )
    }
}

private fun projectDelivery(value: JsonElement): TraceResultDelivery? {
    val row = value as? JsonObject ?: return null
    val position = row["position"].number()?.toInt()
    val images = row["images"].number()?.toInt()
    return if (position != null && images != null) {
        row["tool"].text()?.let { tool ->
            row["text"].text()?.let { text ->
                TraceResultDelivery(position, tool.take(128), text.take(32), images, row["omitted"].text()?.take(256))
            }
        }
    } else {
        null
    }
}

private fun TraceModelRow.toolMessageIds(): List<String> {
    val obj = requestManifest.obj()?.takeIf { it["c"].text() == id }
    val refs = obj?.get("m") as? JsonArray
    return refs.orEmpty().mapNotNull { ref ->
        val pair = ref as? JsonArray
        if (pair?.size == 2 && pair[1].text()?.singleOrNull() == MessageRefEntry.ROLE_TOOL) pair[0].text() else null
    }
}

private fun String?.obj(): JsonObject? =
    try {
        this?.let { Json.parseToJsonElement(it) as? JsonObject }
    } catch (_: IllegalArgumentException) {
        null
    }

private fun JsonElement?.text(): String? =
    (this as? JsonPrimitive)
        ?.takeIf {
            it.isString
        }?.content
        ?.takeIf { it.isNotBlank() }

private fun JsonElement?.number(): Long? =
    (this as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf {
        it >=
            0
    }
