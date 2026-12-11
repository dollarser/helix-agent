package com.hilex.app.application.tools

import com.hilex.app.AppWorkspaceTools
import com.hilex.app.automation.AutomationModule
import com.hilex.app.root.RootModule
import com.hilex.app.tool.ToolPipeline
import com.hilex.core.agent.runtime.TurnCancelSignal
import com.hilex.core.agent.runtime.TurnExecutionHandles
import com.hilex.core.model.AgentMode
import com.hilex.core.model.Capability
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolVersion
import com.hilex.core.policy.DataOrigin
import com.hilex.core.policy.PluginSelectionScope
import com.hilex.extensions.plugin.executionContext
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDispatchRequest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Builds a trusted request from live facts; cancellation and dispatch state stay with their owners. */
internal class ToolDispatchRequests(
    private val toolPipeline: ToolPipeline,
    private val liveHandles: TurnExecutionHandles,
    private val lanScopes: () -> Set<com.hilex.core.policy.NetworkOriginScope>,
) {
    /**
     * The trusted dispatch request (doc 11: the dispatcher receives the contract target —
     * the app cannot lower a tool's isolation. Root and Accessibility tools bind their current
     * short-lived user scope and data origin here; dynamic MCP/A2A egress stays separately bound.
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList")
    fun build(
        turn: ToolDispatchTurn,
        toolCallId: String,
        toolName: ToolName,
        descriptor: ToolDescriptor?,
        args: JsonObject,
        profile: SafetyProfile,
        mode: AgentMode,
        chatToolsEnabled: Boolean,
    ): ToolDispatchRequest {
        val mcpFacts =
            descriptor?.let {
                toolPipeline.mcpDispatchFacts(
                    sessionId = turn.sessionId,
                    toolCallId = toolCallId,
                    descriptor = it,
                    arguments = args,
                    sensitivity = com.hilex.core.policy.DataSensitivity.NORMAL,
                )
            }
        val a2aFacts =
            descriptor?.let {
                toolPipeline.a2aDispatchFacts(
                    sessionId = turn.sessionId,
                    descriptor = it,
                    arguments = args,
                    sensitivity = com.hilex.core.policy.DataSensitivity.NORMAL,
                )
            }
        val egressFacts =
            mcpFacts?.let {
                Triple(
                    it.egress,
                    it.originSeenInSession,
                    it.sourceBindingChanged || (it.checkpointRequired && it.originSeenInSession),
                )
            }
                ?: a2aFacts?.let {
                    Triple(
                        it.egress,
                        it.originSeenInSession,
                        it.sourceBindingChanged || (it.checkpointRequired && it.originSeenInSession),
                    )
                }
        val pluginContext = toolPipeline.plugins?.executionContext(descriptor, turn.sessionId)
        val workflowDocument =
            descriptor?.origin == com.hilex.tools.framework.ToolOrigin.BuiltInOrigin &&
                AppWorkspaceTools.isDocument(toolName.value, (args["path"] as? JsonPrimitive)?.content)
        val documentScope =
            if (workflowDocument) {
                AutomationModule
                    .workflowSelectionId(
                        turn.sessionId,
                    )?.let(::PluginSelectionScope)
            } else {
                null
            }
        val navigationScope =
            if (descriptor?.origin == com.hilex.tools.framework.ToolOrigin.BuiltInOrigin &&
                toolName.value in navigationTools
            ) {
                AutomationModule.Navigation.scope(turn.sessionId)
            } else {
                null
            }
        val accessibilityOrigin =
            navigationScope != null || pluginContext?.dataOrigin == DataOrigin.ACCESSIBILITY ||
                (
                    pluginContext == null &&
                        com.hilex.core.model.Capability.MOBILE_USE in descriptor?.requiredCapabilities.orEmpty()
                )
        return ToolDispatchRequest(
            toolCallId = toolCallId,
            turnId = turn.id,
            sessionId = turn.sessionId,
            toolName = toolName,
            toolVersion = descriptor?.version ?: ToolVersion(0),
            args = args,
            mode = mode,
            chatToolsEnabled = chatToolsEnabled,
            profile = profile,
            executionTarget = descriptor?.executionTarget ?: ExecutionTargetType.LOCAL_ANDROID,
            dataOrigin =
                when {
                    workflowDocument -> DataOrigin.LOCAL
                    pluginContext != null -> pluginContext.dataOrigin
                    accessibilityOrigin -> DataOrigin.ACCESSIBILITY
                    descriptor?.executionTarget == ExecutionTargetType.LOCAL_ROOT -> DataOrigin.ROOT
                    else -> DataOrigin.WORKSPACE
                },
            scope =
                RootModule.scopeFor(descriptor?.name?.value)
                    ?: pluginContext?.scope
                    ?: navigationScope
                    ?: documentScope,
            routeCapabilities = if (navigationScope != null) setOf(Capability.MOBILE_USE) else emptySet(),
            uiToken = "chat:${turn.id}",
            egress = egressFacts?.first,
            originSeenInSession = egressFacts?.second ?: true,
            lanScopes = lanScopes(),
            overwritesExisting = false,
            codeOrCommandChanged = false,
            sourceBindingChanged = egressFacts?.third ?: false,
            cancel = liveHandles.cancelSignal(turn.id) ?: TurnCancelSignal { false },
            remainingExecutionMillis =
                liveHandles.goalTime(turn.id)?.let { timer -> { timer.remainingExecutionMillis() } }
                    ?: { Long.MAX_VALUE },
        )
    }

    private companion object {
        val navigationTools =
            setOf(com.hilex.tools.android.AndroidOpenSettingsTool.NAME, com.hilex.tools.android.AndroidOpenUriTool.NAME)
    }
}
