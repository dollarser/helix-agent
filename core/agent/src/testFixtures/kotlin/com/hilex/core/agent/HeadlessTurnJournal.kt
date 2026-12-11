package com.hilex.core.agent

import com.hilex.core.model.AssistantToolCall
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.ToolName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** In-memory full journal interface; actual Room atomicity is tested by TurnCommitStoreDeviceTest. */
@Suppress("TooManyFunctions")
class HeadlessTurnJournal(
    override val id: String = "turn",
) : AgentTurnJournal {
    val runtime = BatchTurnRuntime("model-1")
    val history = mutableListOf(ModelMessage(ModelRole.USER, "Read the two fixture values and report the result."))
    val log = mutableListOf<String>()
    val modelFailures = mutableListOf<String>()
    var failManifest = false
    var compactions = 0
    val promptSnapshots = mutableListOf<Pair<PromptSnapshot?, Boolean>>()

    override fun snapshot() = runtime.snapshot()

    override fun currentStream() = runtime.currentStream()

    override suspend fun beginModelStream(compacting: Boolean): ModelStreamState {
        log += "begin:${snapshot().modelCallId}"
        return runtime.beginModelStream()
    }

    override suspend fun retryModelStream(nextModelCallId: String) {
        log += "retry:$nextModelCallId"
        runtime.closeSummary(nextModelCallId)
    }

    override suspend fun recordBudgetRequest(
        payload: String,
        summary: Boolean,
    ) = Unit

    override suspend fun recordDiagnostic(
        kind: String,
        body: String,
    ) {
        log += "diagnostic:$kind"
        if (kind == ModelFailureDiagnostics.TYPE) modelFailures += body
    }

    override suspend fun recordPromptSnapshot(
        prompt: PromptSnapshot?,
        compacting: Boolean,
    ) {
        promptSnapshots += prompt to compacting
        log += "prompt:${snapshot().modelCallId}"
    }

    override suspend fun recordRequestManifest(manifestJson: String?) {
        check(!failManifest) { "manifest disk failure" }
        requireNotNull(manifestJson)
        log += "manifest:${snapshot().modelCallId}"
    }

    override suspend fun recordInputRequestStarted(messageIds: Set<String>) {
        log += "input:${snapshot().modelCallId}"
    }

    override suspend fun beginToolBatch(callIds: List<String>) {
        runtime.beginBatch(callIds)
    }

    override suspend fun commitModelToolStep(toolCallsJson: String) {
        val calls =
            Json.parseToJsonElement(toolCallsJson).jsonArray.map { value ->
                val row = value.jsonObject
                AssistantToolCall(
                    ToolCallId(row.getValue("id").jsonPrimitive.content),
                    ToolName(row.getValue("name").jsonPrimitive.content),
                    row.getValue("arguments").jsonPrimitive.content,
                )
            }
        history += ModelMessage(ModelRole.ASSISTANT, currentStream().text, toolCalls = calls)
        log += "assistant-committed"
        runtime.markModelCallClosed()
    }

    override fun settleBatchCall(
        callId: String,
        sideEffectUnknown: Boolean,
    ) {
        log += "settled:$callId"
        runtime.settleCall(callId, sideEffectUnknown)
    }

    override suspend fun openNextModelCall(
        messages: List<TurnMessageDraft>,
        nextModelCallId: String,
        reviewCallIds: List<String>,
    ) {
        messages.forEach { draft ->
            if (draft.role == ModelRole.TOOL) {
                val value = Json.parseToJsonElement(draft.content).jsonObject
                history +=
                    ModelMessage(
                        ModelRole.TOOL,
                        value.getValue("value").jsonPrimitive.content,
                        toolCallId = ToolCallId(value.getValue("id").jsonPrimitive.content),
                        toolName = ToolName(value.getValue("name").jsonPrimitive.content),
                    )
            } else {
                history += ModelMessage(draft.role, draft.content)
            }
        }
        log += "results-committed"
        runtime.advanceModelCall(nextModelCallId, reviewCallIds)
    }

    override suspend fun commitCompaction(
        plan: ContextCompactionPlan,
        nextModelCallId: String?,
        failureReason: String?,
    ) {
        if (failureReason == null) {
            compactions++
            history.clear()
            history.addAll(
                ContextSummaryFormat(
                    "Summarize.",
                    "Preserve facts.",
                ).summarizedRequest(plan, currentStream().text).messages,
            )
        }
        log += "compaction-committed:${failureReason == null}"
        runtime.closeSummary(nextModelCallId)
    }
}
