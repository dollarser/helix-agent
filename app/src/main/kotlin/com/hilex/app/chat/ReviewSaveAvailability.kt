package com.hilex.app.chat

import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.agent.WorkflowReviewTarget
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.MessageEntity

/** Count immutable assistant call steps, including ones whose execution never produced a receipt. */
internal fun availableReviewTarget(
    storage: HelixStorage,
    marker: MessageEntity,
    rows: List<MessageEntity>,
): WorkflowReviewTarget? {
    val steps = rows.filter { it.sequence > marker.sequence && it.kind == ChatHistoryBuilder.KIND_TOOL_CALLS }
    val turn = marker.turnId
    val waiting = turn != null && storage.turns.resolve(turn).state == "WAITING_MODEL"
    return when {
        !waiting -> null
        steps.isEmpty() -> WorkflowReviewTarget.parse(marker.kind)
        else -> steps.singleOrNull()?.let { correctableSaveStep(storage, marker, requireNotNull(turn), it) }
    }
}

@Suppress("ReturnCount") // Each missing piece of durable evidence closes the correction opportunity.
private fun correctableSaveStep(
    storage: HelixStorage,
    marker: MessageEntity,
    turn: String,
    step: MessageEntity,
): WorkflowReviewTarget? {
    val target = WorkflowReviewTarget.parse(marker.kind) ?: return null
    val model = storage.modelCalls.listByTurn(turn).singleOrNull { it.toolMessageId == step.id } ?: return null
    val call =
        storage.toolCalls
            .listByTurn(turn)
            .filter { it.modelCallId == model.id }
            .singleOrNull() ?: return null
    val path = target.concretePath(call.name, call.argsJson) ?: return null
    if (call.state !in setOf("DENIED", "FAILED")) return null
    val result = storage.toolResults.byToolCall(call.id) ?: return null
    if (result.status != call.state) return null
    if (call.correctableRejection != true || call.executionStarted != false) return null
    return WorkflowReviewTarget.create(path, setOf(call.name))
}
