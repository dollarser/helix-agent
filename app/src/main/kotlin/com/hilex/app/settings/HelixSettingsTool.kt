package com.hilex.app.settings

import com.hilex.app.AppContainer
import com.hilex.app.provider.ProviderRowUi
import com.hilex.app.provider.reasoningOptionsFor
import com.hilex.core.model.Capability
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.seconds

internal object HelixSettingsTool {
    fun descriptor() =
        ToolDescriptor(
            name = ToolName("settings_inspect"),
            version = ToolVersion(1),
            description =
                "Inspect this session's saved mode/model/reasoning, up to 40 selectable chat models " +
                    "and device capability availability. Takes no arguments and changes nothing. " +
                    "Use settings_apply for authorized future-input changes, or device_open_page for navigation. " +
                    "Capability availability is not tool authorization. " +
                    "Missing permission requires user action.",
            inputSchema =
                Json
                    .parseToJsonElement(
                        """{"type":"object","properties":{},"additionalProperties":false}""",
                    ).jsonObject,
            outputSchema = SettingsToolSchemas.inspectOutput,
            operationClass = ToolOperationClass.READ_ONLY,
            timeout = 5.seconds,
            maxOutputBytes = 32768,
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
        registry.register(descriptor(), executor(container))
        HelixSettingsApplyTool.register(registry, container)
    }

    fun executor(container: () -> AppContainer) =
        object : ToolExecutor {
            @Suppress("ReturnCount") // Reject stale calls and obsolete args before container access.
            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                if (!java.time.Instant
                        .now()
                        .isBefore(call.deadline)
                ) {
                    return ToolExecutorResult.TimedOut
                }
                if (call.args.isNotEmpty()) {
                    return ToolExecutorResult.Failed(
                        "settings_inspect takes no arguments; use settings_apply or device_open_page.",
                        sideEffectFree = true,
                    )
                }
                return ToolExecutorResult.Completed(inspect(call, container()))
            }
        }

    private fun inspect(
        call: ExecutableToolCall,
        app: AppContainer,
    ): JsonObject =
        buildJsonObject {
            call.sessionId?.let { sessionId ->
                app.storage.sessions.find(sessionId)?.let { session ->
                    session.providerId?.let { put("currentProviderId", it) }
                    session.modelId?.let { put("currentModel", it) }
                }
                app.storage.sessionRunControls.forSession(sessionId)?.let { control ->
                    put("currentMode", control.mode.name)
                    put("currentReasoning", control.reasoning.name)
                }
            }
            put("profile", app.profileStore.profile.name)
            put("advancedAvailable", app.manualTerminal != null)
            put(
                "guidance",
                "Standard supports files, JavaScript, browser and authorized Android tools. " +
                    "Pro includes Linux and terminal tools, without granting permissions. " +
                    "Use tools_search for optional tools. Missing tools may not need Pro. " +
                    "DENIED/LOST requires user permission action; UNAVAILABLE means platform/build unavailable. " +
                    "Use device_request_permission for a specific Android grant. " +
                    "Use provider_setup for a custom provider form or subscription sign-in. " +
                    "Have the user confirm in the system UI and check the resulting state. " +
                    "GRANTED is platform availability, not per-call scope authorization.",
            )
            put(
                "capabilities",
                buildJsonObject {
                    Capability.entries.forEach {
                        put(
                            it.name,
                            app.capabilityCenter
                                .resolveOnly(it)
                                .state.name,
                        )
                    }
                },
            )
            put("models", selectableModels(app.providerService.rows.value))
        }

    internal fun selectableModels(rows: List<ProviderRowUi>) =
        buildJsonArray {
            var count = 0
            for (row in rows.filter { it.chatSelectable }) {
                for (model in row.conversationModels.filter(row::modelSelectable)) {
                    add(
                        buildJsonObject {
                            put("providerId", row.id)
                            put("displayName", row.displayName)
                            put("model", model)
                            put("reasoning", buildJsonArray { row.reasoningOptionsFor(model).forEach { add(it.name) } })
                        },
                    )
                    count++
                    if (count == 40) return@buildJsonArray
                }
            }
        }
}
