package com.hilex.app.chat

import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.application.tools.ToolFailureContent
import com.hilex.core.agent.LocalToolCallBatch
import com.hilex.core.agent.SettledCall
import com.hilex.core.agent.TestRunResult
import com.hilex.core.agent.TurnMessageDraft
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ToolDispatchOutcome
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.hilex.feature.conversation.R as ConversationR

/** Encodes ordered tool messages; never dispatches or settles a call. */
internal class ChatToolMessageEncoder(
    private val strings: (Int, Array<out Any>) -> String,
) {
    private fun str(
        id: Int,
        vararg args: Any,
    ): String = strings(id, args)

    fun assistantToolStepJson(batch: LocalToolCallBatch): String =
        buildJsonArray {
            batch.calls.forEach { call ->
                add(
                    buildJsonObject {
                        put("id", batch.wireId(call.callId))
                        put("localId", call.callId)
                        put("name", call.name)
                        com.hilex.app.agent.ToolHistoryArguments
                            .persist(this, call.arguments)
                    },
                )
            }
        }.toString()

    /**
     * Persists ONE settled tool result as a TOOL message (called in CALL SEQUENCE — the
     * back-fill order the next model request re-carries). The content is the bounded
     * `{"id","tool","status","summary"}` envelope. Successful content retains the
     * task-relevant fields of the Dispatcher's size-bounded payload. Full output remains
     * in tool_results; model projection never slices content or continuation tokens.
     */
    fun toolResultDraft(
        settled: SettledCall,
        logAvailable: Boolean = false,
    ): TurnMessageDraft {
        val projection = modelBody(settled)
        val visuals = visualArtifacts(settled)
        val body =
            buildJsonObject {
                put("id", settled.callId)
                put("tool", settled.toolName)
                put("status", projection.status)
                put("summary", projection.summary)
                projection.savedPreview?.let { put("savedBodyPreview", it) }
                val omissions =
                    when (val outcome = settled.outcome) {
                        is ToolDispatchOutcome.Succeeded -> outcome.result.mediaOmissions
                        is ToolDispatchOutcome.ExecutionFailed -> outcome.result?.mediaOmissions.orEmpty()
                        else -> emptySet()
                    }
                if (omissions.isNotEmpty()) {
                    put(
                        "mediaOmissions",
                        buildJsonArray {
                            omissions.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.name)) }
                        },
                    )
                }
                deliveryFacts(this, settled, logAvailable)
                if (settled.toolName != ToolResultReadTool.NAME) {
                    projection.limited?.let { put("inlineLimited", it) }
                }
                if (visuals.isNotEmpty()) {
                    put(
                        "visualArtifacts",
                        buildJsonArray {
                            visuals.forEach { image ->
                                add(
                                    buildJsonObject {
                                        put("artifactId", image.artifactId)
                                        put("sha256", image.sha256)
                                        put("mediaType", image.mediaType)
                                        put("sizeBytes", image.sizeBytes)
                                        put("width", image.width)
                                        put("height", image.height)
                                    },
                                )
                            }
                        },
                    )
                }
            }
        return TurnMessageDraft(
            role = ModelRole.TOOL,
            kind = ChatHistoryBuilder.KIND_TOOL_RESULT,
            content = body.toString(),
            visualArtifacts = visuals,
        )
    }

    private data class Body(
        val status: String,
        val summary: String,
        val limited: Boolean? = null,
        val savedPreview: kotlinx.serialization.json.JsonObject? = null,
    )

    private fun modelBody(settled: SettledCall): Body =
        when (val o = settled.outcome) {
            is ToolDispatchOutcome.Succeeded -> {
                executedBody(
                    settled.toolName,
                    "SUCCEEDED",
                    o.result.payload,
                    o.result.modelContent?.toString() ?: o.result.payload,
                )
            }

            is ToolDispatchOutcome.ExecutionFailed -> {
                ToolFailureContent.encode(o).let {
                    executedBody(settled.toolName, o.code.name, it, it)
                }
            }

            is ToolDispatchOutcome.Denied -> {
                Body(o.code.name, o.detail)
            }

            ToolDispatchOutcome.Cancelled -> {
                Body("CANCELLED", str(ConversationR.string.tool_summary_cancelled_before_start))
            }
        }

    private fun executedBody(
        name: String,
        status: String,
        saved: String,
        semantic: String,
    ): Body {
        if (ToolModelResult.inlineLimited(name, semantic)) {
            return Body(status, ToolModelResult.savedPreview(name, saved).toString(), true)
        }
        val summary = if (status == "SUCCEEDED") withTestSummary(name, semantic) else semantic
        val budgetPreview =
            if (summary != saved && summary.length > 256) {
                ToolModelResult.savedPreview(name, saved, maxCharacters = 192)
            } else {
                null
            }
        return Body(status, summary, false, budgetPreview)
    }

    private fun visualArtifacts(settled: SettledCall): List<com.hilex.core.model.VisualArtifact> {
        val outcome = settled.outcome
        val result =
            when (outcome) {
                is ToolDispatchOutcome.Succeeded -> outcome.result
                is ToolDispatchOutcome.ExecutionFailed -> outcome.result
                else -> null
            } ?: return emptyList()
        val visuals = listOfNotNull(result.visualArtifact) + result.visualArtifacts
        val nativeSuccess = settled.toolName == "ui_screenshot" && outcome is ToolDispatchOutcome.Succeeded
        return if (nativeSuccess) visuals else visuals.map { it.copy(registeredScreenCapture = false) }
    }

    private fun deliveryFacts(
        builder: kotlinx.serialization.json.JsonObjectBuilder,
        settled: SettledCall,
        logAvailable: Boolean,
    ) = with(builder) {
        settled.resultReference?.let {
            put("callRef", it)
            val executed =
                settled.outcome is ToolDispatchOutcome.Succeeded ||
                    settled.outcome is ToolDispatchOutcome.ExecutionFailed
            if (executed && logAvailable && settled.toolName in ToolResultContract.capturedLogTools) {
                put("logRef", it)
                put("logReadTool", ToolResultContract.LOG_READ_TOOL)
            }
        }
        when (val outcome = settled.outcome) {
            is ToolDispatchOutcome.ExecutionFailed -> {
                put("sideEffectFree", outcome.sideEffectFree)
                put("requiresReview", outcome.requiresReview)
            }

            is ToolDispatchOutcome.Succeeded -> {
                put("executorPayloadTruncated", outcome.result.truncated)
                put("executorOutputHash", outcome.result.outputHash.hex)
            }

            else -> {
                Unit
            }
        }
    }

    /**
     * P1 (research doc section 44 "structured test result"): for an exec tool, if the output
     * parses as a test/build aggregate, append the concise structured line so the model sees
     * "N passed, M failed" without re-reading the whole log. Non-exec tools and unrecognized
     * output pass through unchanged (the parser is fail-open: a miss yields the payload as-is).
     */
    private fun withTestSummary(
        toolName: String,
        payload: String,
    ): String =
        if (toolName in ToolResultContract.executionTools) {
            TestRunResult.parse(payload)?.let { "$payload\n${it.line}" } ?: payload
        } else {
            payload
        }
}
