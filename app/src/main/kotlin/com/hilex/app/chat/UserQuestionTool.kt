package com.hilex.app.chat

import com.hilex.app.infrastructure.prompt.packagedPromptTemplates
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.seconds

internal object UserQuestionTool {
    fun descriptor(): ToolDescriptor =
        ToolDescriptor(
            name = ToolName("ask_user"),
            version = ToolVersion(1),
            description =
                packagedPromptTemplates
                    .text("ask-user")
                    .lineSequence()
                    .map(String::trim)
                    .filter(String::isNotEmpty)
                    .joinToString(" "),
            inputSchema =
                Json
                    .parseToJsonElement(
                        """{"type":"object","properties":{
                "question":{"type":"string","minLength":1,"maxLength":1000},
                "options":{"type":"array","description":"Offer up to six choices.","maxItems":6,
                "items":{"type":"string","minLength":1,"maxLength":200}},
                "multiple":{"type":"boolean"}},"required":["question"],"additionalProperties":false}""",
                    ).jsonObject,
            outputSchema =
                Json
                    .parseToJsonElement(
                        """{
                "type":"object",
                "properties":{
                    "questionId":{"type":"string"},
                    "status":{"type":"string","enum":["AWAITING_ANSWER"]},
                    "note":{"type":"string"}
                },
                "required":["questionId","status","note"],
                "additionalProperties":false
                }""",
                    ).jsonObject,
            operationClass = ToolOperationClass.METADATA,
            timeout = 5.seconds,
            maxOutputBytes = 1024,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = ToolOrigin.BuiltInOrigin,
            discovery = ToolDiscoveryHints(category = "user"),
        ).withModelInputShape("additionalProperties", fieldDescriptions = true)

    fun register(
        registry: ToolRegistry,
        service: UserQuestionService,
        metadata: (ToolExecutor) -> ToolExecutor = { it },
    ) {
        val descriptor = descriptor()

        registry.register(
            descriptor,
            metadata(
                object : ToolExecutor {
                    @Suppress("ReturnCount") // Cancellation and expired calls cannot create a question.
                    override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                        if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                        if (java.time.Instant
                                .now()
                                .isAfter(call.deadline)
                        ) {
                            return ToolExecutorResult.TimedOut
                        }
                        val session =
                            call.sessionId
                                ?: return ToolExecutorResult.Failed("QUESTION_SESSION_REQUIRED", sideEffectFree = true)
                        val id = "question:$session:${call.turnId}:${call.toolCallId}"
                        try {
                            // Validate before entering storage: malformed arguments produced no effects.
                            UserQuestionService.decode(id, session, call.args)
                        } catch (_: IllegalArgumentException) {
                            return ToolExecutorResult.Failed("QUESTION_INVALID_ARGUMENTS", sideEffectFree = true)
                        }
                        service.offer(id, session, call.turnId, call.args)
                        return ToolExecutorResult.Completed(
                            buildJsonObject {
                                put("questionId", id)
                                put("status", "AWAITING_ANSWER")
                                put(
                                    "note",
                                    "No answer yet. Continue independent work; " +
                                        "do not assume consent or repeat the question.",
                                )
                            },
                        )
                    }
                },
            ),
        )
    }
}
