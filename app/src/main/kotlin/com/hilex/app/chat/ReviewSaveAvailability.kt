package com.hilex.app.chat

import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.agent.WorkflowReviewTarget
import com.hilex.app.infrastructure.chat.parseEvidenceObject
import com.hilex.app.infrastructure.chat.string
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.MessageEntity
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.core.storage.entity.ToolResultEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.IOException

internal fun availableReviewTarget(
    storage: HelixStorage,
    marker: MessageEntity,
    rows: List<MessageEntity>,
): WorkflowReviewTarget? =
    if (marker.turnId?.let { storage.turns.resolve(it).state } == "WAITING_MODEL") {
        reviewTargetBeforeStep(storage, marker, rows)
    } else {
        null
    }

/** Replay only the supplied prefix. Recovery can inspect an earlier step of a settled turn. */
@Suppress("ReturnCount")
internal fun reviewTargetBeforeStep(
    storage: HelixStorage,
    marker: MessageEntity,
    rows: List<MessageEntity>,
): WorkflowReviewTarget? {
    val turn = marker.turnId ?: return null
    val initial = WorkflowReviewTarget.parse(marker.kind) ?: return null
    val steps = rows.filter { it.sequence > marker.sequence && it.kind == ChatHistoryBuilder.KIND_TOOL_CALLS }
    val exposed = WorkflowReviewTarget.discoveryTools(marker.kind) ?: initial.tools
    if (!exposed.containsAll(initial.tools)) return null
    if (steps.isEmpty()) return initial
    if (steps.size > MAX_REVIEW_STEPS) return null
    val models = storage.modelCalls.listByTurn(turn).groupBy { it.toolMessageId }
    val calls = storage.toolCalls.listByTurn(turn).groupBy { it.modelCallId }
    var target = initial
    for ((index, step) in steps.sortedBy { it.sequence }.withIndex()) {
        if (!step.isAssistantStepOf(marker)) return null
        val model = models[step.id]?.singleOrNull() ?: return null
        val call = calls[model.id]?.singleOrNull() ?: return null
        if (!originalReviewCall(storage, step, call, target)) return null
        target = storage.advance(target, call, exposed, index == steps.lastIndex) ?: return null
    }
    return target
}

private const val MAX_REVIEW_STEPS = 3 // directory, document or exact miss, then one maintenance attempt
private const val MAX_READ_RESULT_BYTES = 4 * 1024 * 1024 // read descriptor's maximum output

private fun MessageEntity.isAssistantStepOf(marker: MessageEntity) =
    sessionId == marker.sessionId && turnId == marker.turnId && role == "ASSISTANT"

private fun HelixStorage.advance(
    target: WorkflowReviewTarget,
    call: ToolCallEntity,
    exposed: Set<String>,
    lastStep: Boolean,
): WorkflowReviewTarget? {
    val result = toolResults.byToolCall(call.id) ?: return null
    return reviewAfterCall(target, call, result, exposed, lastStep) {
        toolResults.readContent(result, MAX_READ_RESULT_BYTES)?.let(::parseEvidenceObject)
    }
}

private fun originalReviewCall(
    storage: HelixStorage,
    step: MessageEntity,
    call: ToolCallEntity,
    target: WorkflowReviewTarget,
): Boolean =
    readEvidence {
        val content = storage.messages.readContent(step) ?: return@readEvidence null
        com.hilex.core.model.JsonInputLimits
            .requireSafeNesting(content)
        val original = (Json.parseToJsonElement(content) as? JsonArray)?.singleOrNull() as? JsonObject
        val raw = original?.string("arguments") ?: return@readEvidence null
        val args = parseEvidenceObject(raw) ?: return@readEvidence null
        val settledArgs = parseEvidenceObject(call.argsJson) ?: return@readEvidence null
        val originalIdentity =
            original.string("localId") == call.callId && original.string("name") == call.name && call.callIndex == 0
        val sameScope = args["path"] == settledArgs["path"] && args["pattern"] == settledArgs["pattern"]
        originalIdentity && sameScope && target.matches(call.name, raw)
    } == true

@Suppress("ReturnCount")
internal fun reviewAfterCall(
    target: WorkflowReviewTarget,
    call: ToolCallEntity,
    result: ToolResultEntity,
    exposed: Set<String>,
    lastStep: Boolean,
    readBody: () -> JsonObject?,
): WorkflowReviewTarget? {
    if (result.toolCallId != call.id || !target.matches(call.name, call.argsJson)) return null
    if (call.name !in setOf("read", "glob")) {
        return if (lastStep) correctionTarget(target, call, result) else null
    }
    if (call.state != "COMPLETED" || result.status != "SUCCEEDED" || !result.verified) return null
    val body = readEvidence(readBody) ?: return null
    return discoveryTarget(target, call, body, exposed)
}

private fun correctionTarget(
    target: WorkflowReviewTarget,
    call: ToolCallEntity,
    result: ToolResultEntity,
): WorkflowReviewTarget? {
    val rejected = call.state in setOf("DENIED", "FAILED") && result.status == call.state
    val unexecuted = call.correctableRejection == true && call.executionStarted == false
    val path = target.concretePath(call.name, call.argsJson) ?: return null
    return if (rejected && unexecuted) WorkflowReviewTarget.create(path, setOf(call.name)) else null
}

private inline fun <T> readEvidence(block: () -> T?): T? =
    try {
        block()
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IOException) {
        null
    }
