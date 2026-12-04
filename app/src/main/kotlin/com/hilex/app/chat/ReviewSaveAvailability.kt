package com.hilex.app.chat

import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.approval.StorageAuditSink
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.MessageEntity
import com.hilex.tools.framework.bindingOwner
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Count immutable assistant call steps, including ones whose execution never produced a receipt. */
internal fun reviewSaveAvailable(
    storage: HelixStorage,
    marker: MessageEntity,
    rows: List<MessageEntity>,
): Boolean {
    val steps = rows.filter { it.sequence > marker.sequence && it.kind == ChatHistoryBuilder.KIND_TOOL_CALLS }
    val turn = marker.turnId ?: return false
    return storage.turns.resolve(turn).state == "WAITING_MODEL" &&
        (steps.isEmpty() || steps.singleOrNull()?.let { correctableSaveStep(storage, marker, turn, it) } == true)
}

@Suppress("ReturnCount") // Each missing piece of durable evidence closes the correction opportunity.
private fun correctableSaveStep(
    storage: HelixStorage,
    marker: MessageEntity,
    turn: String,
    step: MessageEntity,
): Boolean {
    val name = "ui_workflow_save"
    val owner = bindingOwner("plugin", "mobile-use")
    if (marker.kind.substringBefore('|') != ChatHistoryBuilder.REVIEW_PREFIX + owner + "." + name) return false
    val model = storage.modelCalls.listByTurn(turn).singleOrNull { it.toolMessageId == step.id } ?: return false
    val call =
        storage.toolCalls
            .listByTurn(turn)
            .filter { it.modelCallId == model.id }
            .singleOrNull() ?: return false
    if (call.name != name || call.state !in setOf("DENIED", "FAILED")) return false
    val result = storage.toolResults.byToolCall(call.id) ?: return false
    if (result.status != call.state) return false
    val event =
        storage.auditEvents
            .listByCorrelation(
                call.id,
            ).filter { it.type == StorageAuditSink.TYPE }
            .singleOrNull()
    if (event?.actor != StorageAuditSink.ACTOR) return false
    val audit = StorageAuditSink.parsePayloadObject(event.redactedPayload) ?: return false
    return correctableSaveReceipt(turn, name, audit) { storage.toolResults.readContent(result)?.let(::parseFacts) }
}

internal fun correctableSaveReceipt(
    turn: String,
    name: String,
    audit: JsonObject,
    failure: () -> JsonObject?,
): Boolean {
    if (audit["turnId"] != JsonPrimitive(turn) || audit["toolName"] != JsonPrimitive(name)) return false
    return if (audit["code"] == JsonPrimitive(DispatchOutcomeCode.INVALID_ARGUMENTS.name)) {
        audit["executionStartedAt"] == JsonNull && audit["decisionSource"] == JsonPrimitive("FRAMEWORK")
    } else {
        correctableNativeReceipt(audit, failure)
    }
}

private fun correctableNativeReceipt(
    audit: JsonObject,
    failure: () -> JsonObject?,
): Boolean {
    val detail = audit["executionDetail"] as? JsonObject
    if (audit["code"] != JsonPrimitive(DispatchOutcomeCode.TOOL_FAILED.name) ||
        detail?.get("saveInputRejected") != JsonPrimitive(true)
    ) {
        return false
    }
    val facts = failure()
    return facts?.get("sideEffectFree") == JsonPrimitive(true) && facts?.get("requiresReview") == JsonPrimitive(false)
}

private fun parseFacts(content: String): JsonObject? =
    try {
        Json.parseToJsonElement(content) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    }
