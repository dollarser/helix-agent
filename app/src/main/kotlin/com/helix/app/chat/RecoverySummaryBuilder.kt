package com.helix.app.chat

import com.helix.app.agent.ChatHistoryBuilder
import com.helix.app.agent.UnresolvedEffectPolicy
import com.helix.core.model.TurnState
import com.helix.core.storage.HelixStorage
import com.helix.core.storage.entity.ToolCallEntity
import com.helix.tools.framework.bindingOwner
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Bounded model-visible facts for a successor Turn; never another persisted conversation row. */
internal object RecoverySummaryBuilder {
    private const val MAX_CHARS = 12_000
    private const val MAX_CALLS = 32
    private const val MAX_SUMMARY_CHARS = 512

    data class ToolFact(
        val id: String,
        val name: String,
        val state: String,
        val resultStatus: String? = null,
        val resultSummary: String? = null,
        val reviewDecision: String? = null,
        val workflowLookup: JsonObject? = null,
    )

    fun build(
        storage: HelixStorage,
        predecessorTurnId: String,
    ): String {
        val turn = storage.turns.resolve(predecessorTurnId)
        val state = TurnState.valueOf(turn.state)
        require(state in setOf(TurnState.INTERRUPTED, TurnState.NEEDS_REVIEW)) {
            "recovery predecessor is not interrupted/review-pending: $state"
        }
        val reviews = storage.toolCallReviews.listByTurn(predecessorTurnId).associateBy { it.toolCallId }
        val calls =
            storage.toolCalls.listByTurn(predecessorTurnId).takeLast(MAX_CALLS).map { call ->
                val result = storage.toolResults.byToolCall(call.id)
                ToolFact(
                    id = call.id,
                    name = call.name,
                    state = call.state,
                    resultStatus = result?.status,
                    resultSummary = result?.summary,
                    reviewDecision = reviews[call.id]?.decision,
                    workflowLookup = if (call.id in reviews) null else unresolvedWorkflowLookup(storage, call),
                )
            }
        return format(predecessorTurnId, state, turn.errorCode, calls)
    }

    fun unresolvedEffectWarning(
        storage: HelixStorage,
        sessionId: String,
        excludeTurnId: String?,
    ): String? {
        val turnIds = UnresolvedEffectPolicy.unresolvedTurnIds(storage, sessionId).filterNot { it == excludeTurnId }
        if (turnIds.isEmpty()) return null
        val lines = mutableListOf<String>()
        for (turnId in turnIds.asReversed()) {
            val unresolved = storage.toolCallReviews.unresolvedToolCallIds(turnId)
            for (toolCallId in unresolved) {
                val call = storage.toolCalls.resolve(toolCallId)
                lines += "- turn=$turnId tool=${call.name} state=${call.state}"
                if (lines.size >= MAX_CALLS) break
            }
            if (lines.size >= MAX_CALLS) break
        }
        return buildString {
            appendLine("[UnresolvedEffects]")
            appendLine(
                "Earlier task-specific effects remain unconfirmed; " +
                    "these facts do not block unrelated new user tasks:",
            )
            lines.forEach(::appendLine)
            append(
                "Do not replay the listed original calls automatically. " +
                    "Follow ordinary permissions for the current request. " +
                    "Mention these uncertainties only when the current request depends on them; " +
                    "do not repeat an interruption warning in unrelated replies. " +
                    "A task-scoped notice is already shown in the conversation.",
            )
        }.take(MAX_CHARS)
    }

    fun format(
        predecessorTurnId: String,
        state: TurnState,
        errorCode: String?,
        calls: List<ToolFact>,
    ): String {
        require(state in setOf(TurnState.INTERRUPTED, TurnState.NEEDS_REVIEW))
        val text =
            buildString {
                appendLine("[RecoverySummary]")
                appendLine("Previous Turn: $predecessorTurnId")
                appendLine("Previous state: ${state.name}")
                errorCode?.takeIf { it.isNotBlank() }?.let { appendLine("Previous error: ${bounded(it)}") }
                if (calls.isEmpty()) {
                    appendLine("Tool facts: none")
                } else {
                    appendLine("Tool facts (durable, in original order):")
                    calls.takeLast(MAX_CALLS).forEach { fact ->
                        append("- call=${fact.id} ")
                        append(fact.name)
                        append(" [")
                        append(fact.state)
                        append(']')
                        fact.resultStatus?.let { status ->
                            append(" result=")
                            append(status)
                            fact.resultSummary?.let { summary ->
                                append(": ")
                                append(bounded(summary))
                            }
                        }
                        fact.reviewDecision?.let { review ->
                            append(" review=")
                            append(review)
                        }
                        fact.workflowLookup?.let { append(" workflow lookup key=$it") }
                        appendLine()
                    }
                }
                appendLine(
                    "Continue from the current durable world state. Inspect files/tests/external state as needed.",
                )
                append(
                    "Do not blindly replay unresolved or acknowledged-unknown external effects; " +
                        "any new effect must be a new ToolCall through normal policy/approval.",
                )
            }
        return text.take(MAX_CHARS)
    }

    private val workflowReviewPrefix =
        ChatHistoryBuilder.REVIEW_PREFIX + bindingOwner("plugin", "mobile-use") + ".ui_workflow_save|"

    private fun unresolvedWorkflowLookup(
        storage: HelixStorage,
        call: ToolCallEntity,
    ): JsonObject? {
        if (call.name != "ui_workflow_save" || call.state !in setOf("NEEDS_REVIEW", "INTERRUPTED")) return null
        val rows = storage.messages.byTurn(call.turnId)
        val model = storage.modelCalls.listByTurn(call.turnId).find { it.id == call.modelCallId }
        val step = rows.singleOrNull { it.id == model?.toolMessageId }
        val marker =
            rows.singleOrNull {
                step != null && it.sequence < step.sequence && it.role == "SYSTEM" &&
                    it.kind.startsWith(workflowReviewPrefix)
            }
        return marker?.let { workflowLookup(it.kind, call.argsJson) }
    }

    private fun workflowLookup(
        kind: String,
        argsJson: String,
    ): JsonObject? {
        val required = parseObject(kind.removePrefix(workflowReviewPrefix)).orEmpty()
        val args = parseObject(argsJson).orEmpty()
        val pkg = required["packageName"]
        return if (pkg is JsonPrimitive && pkg.isString && pkg == args["packageName"]) {
            JsonObject(required.filter { (key, value) -> key in setOf("packageName", "goal") && value == args[key] })
        } else {
            null
        }
    }

    private fun parseObject(text: String): JsonObject? =
        try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun bounded(value: String): String = value.replace('\n', ' ').take(MAX_SUMMARY_CHARS)
}
