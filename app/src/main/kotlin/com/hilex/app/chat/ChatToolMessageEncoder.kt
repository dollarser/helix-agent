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
        readerEnabled: Boolean = false,
        logAvailable: Boolean = false,
    ): TurnMessageDraft {
        val status: String
        val summary: String
        when (val o = settled.outcome) {
            is ToolDispatchOutcome.Succeeded -> {
                status = "SUCCEEDED"
                summary =
                    withTestSummary(
                        settled.toolName,
                        ToolModelResult.project(
                            settled.toolName,
                            o.result.payload,
                            settled.resultReference.takeIf { readerEnabled },
                        ),
                    )
            }

            is ToolDispatchOutcome.Denied -> {
                status = o.code.name
                summary = o.detail
            }

            is ToolDispatchOutcome.ExecutionFailed -> {
                status = o.code.name
                summary = failureSummary(settled, o, readerEnabled)
            }

            ToolDispatchOutcome.Cancelled -> {
                status = "CANCELLED"
                summary = str(ConversationR.string.tool_summary_cancelled_before_start)
            }
        }
        val visual = visualArtifact(settled)
        val body =
            buildJsonObject {
                put("id", settled.callId)
                put("tool", settled.toolName)
                put("status", status)
                put("summary", summary)
                deliveryFacts(this, settled, logAvailable)
                visual?.let { image ->
                    put(
                        "visualArtifact",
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
            }
        return TurnMessageDraft(
            role = ModelRole.TOOL,
            kind = ChatHistoryBuilder.KIND_TOOL_RESULT,
            content = body.toString(),
            visualArtifact = visual,
        )
    }

    private fun visualArtifact(settled: SettledCall): com.hilex.core.model.VisualArtifact? {
        val outcome = settled.outcome
        val visual =
            when (outcome) {
                is ToolDispatchOutcome.Succeeded -> outcome.result.visualArtifact
                is ToolDispatchOutcome.ExecutionFailed -> outcome.result?.visualArtifact
                else -> null
            } ?: return null
        val nativeSuccess = settled.toolName == "ui_screenshot" && outcome is ToolDispatchOutcome.Succeeded
        return if (!nativeSuccess &&
            visual.registeredScreenCapture
        ) {
            visual.copy(registeredScreenCapture = false)
        } else {
            visual
        }
    }

    private fun failureSummary(
        settled: SettledCall,
        failure: ToolDispatchOutcome.ExecutionFailed,
        readerEnabled: Boolean,
    ) = ToolModelResult.project(
        settled.toolName,
        ToolFailureContent.encode(failure),
        settled.resultReference.takeIf { readerEnabled },
    )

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
