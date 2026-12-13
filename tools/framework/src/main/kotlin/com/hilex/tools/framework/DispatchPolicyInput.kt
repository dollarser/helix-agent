package com.hilex.tools.framework

import com.hilex.core.model.A2aAgentId
import com.hilex.core.model.Capability
import com.hilex.core.model.McpServerId
import com.hilex.core.policy.PolicyInput
import com.hilex.core.policy.ToolCallSource

/** Builds policy facts only from the registered descriptor and trusted dispatch request. */
internal fun buildDispatchPolicyInput(
    request: ToolDispatchRequest,
    descriptor: ToolDescriptor,
    missingCapabilities: Set<Capability>,
): PolicyInput =
    PolicyInput(
        operationClass = descriptor.operationClassFor(request.args),
        mode = request.mode,
        chatToolsEnabled = request.chatToolsEnabled,
        profile = request.profile,
        source = toolCallSourceOf(descriptor),
        executionTarget = request.executionTarget,
        dataOrigin = request.dataOrigin,
        scope = request.scope,
        overwritesExisting = request.overwritesExisting,
        codeOrCommandChanged = request.codeOrCommandChanged,
        sourceBindingChanged = request.sourceBindingChanged,
        missingCapabilities = missingCapabilities,
        egress = request.egress,
        originSeenInSession = request.originSeenInSession,
        lanScopes = request.lanScopes,
    )

private fun toolCallSourceOf(descriptor: ToolDescriptor): ToolCallSource =
    when (val origin = descriptor.origin) {
        ToolOrigin.BuiltInOrigin -> {
            ToolCallSource.BuiltIn
        }

        is ToolOrigin.PluginOrigin -> {
            ToolCallSource.Plugin(origin.pluginId, origin.pluginVersion, origin.runtimeId)
        }

        is ToolOrigin.McpOrigin -> {
            ToolCallSource.Mcp(McpServerId(origin.serverId), origin.sourceSchemaHash)
        }

        is ToolOrigin.A2aOrigin -> {
            ToolCallSource.A2a(A2aAgentId(origin.agentId), origin.cardHash, origin.skillHash)
        }
    }
