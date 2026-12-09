package com.hilex.app.settings

import com.hilex.app.AppContainer
import com.hilex.core.model.AgentMode
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.feature.conversation.application.SettingsExecutionAuthority
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.seconds

/** Configuration is a mutation, not a metadata permission exemption. */
internal object HelixSettingsApplyTool {
    fun descriptor() =
        ToolDescriptor(
            name = ToolName("settings_apply"),
            version = ToolVersion(1),
            description =
                "Change THIS session's mode/model/reasoning defaults for future inputs through normal tool " +
                    "authorization. The running turn retains its original configuration. " +
                    "Pending inputs must drain first. " +
                    "An active session accepts its existing provider/model only. " +
                    "Cannot grant permissions, enable native " +
                    "QuickJS, change profile, or create credentials. No separate settings confirmation is needed.",
            inputSchema =
                Json
                    .parseToJsonElement(
                        """{"type":"object","properties":{
            "mode":{"type":"string","description":"Use CHAT, PLAN, ACT or GOAL.","enum":["CHAT","PLAN","ACT","GOAL"]},
            "providerId":{"type":"string","maxLength":256},
            "model":{"type":"string","maxLength":256},
            "reasoning":{"type":"string","maxLength":32,"pattern":"^[A-Za-z][A-Za-z0-9_-]{0,31}$"}
            },"additionalProperties":false}""",
                    ).jsonObject,
            outputSchema = SettingsToolSchemas.applyOutput,
            operationClass = ToolOperationClass.LOCAL_MUTATION,
            timeout = 5.seconds,
            maxOutputBytes = 4096,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = ToolOrigin.BuiltInOrigin,
            discovery = ToolDiscoveryHints(category = "settings"),
        ).withModelInputShape(fieldDescriptions = true)

    fun register(
        registry: ToolRegistry,
        container: () -> AppContainer,
    ) {
        val descriptor = descriptor()

        registry.register(
            descriptor,
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                    val applied =
                        call.args.isNotEmpty() &&
                            runBlocking {
                                container().chatService.applyToolSettings(
                                    SettingsExecutionAuthority(
                                        requireNotNull(call.sessionId),
                                        call.turnId,
                                        call.toolCallId,
                                        call.toolName,
                                        call.deadline,
                                        call.cancel,
                                    ),
                                    call.args["mode"]
                                        ?.jsonPrimitive
                                        ?.content
                                        ?.let(AgentMode::valueOf),
                                    call.args["providerId"]?.jsonPrimitive?.content,
                                    call.args["model"]?.jsonPrimitive?.content,
                                    call.args["reasoning"]?.jsonPrimitive?.content?.let {
                                        ReasoningEffort.valueOf(it.uppercase(java.util.Locale.ROOT))
                                    },
                                )
                            }
                    return if (applied) {
                        ToolExecutorResult.Completed(
                            buildJsonObject {
                                put("applied", true)
                                put("effectiveFor", "future_inputs")
                            },
                        )
                    } else {
                        ToolExecutorResult.Failed(
                            "SETTINGS_NOT_APPLIED: check session settings and pending inputs. " +
                                "Changing provider or model requires an idle session.",
                            sideEffectFree = true,
                        )
                    }
                }
            },
        )
    }
}
