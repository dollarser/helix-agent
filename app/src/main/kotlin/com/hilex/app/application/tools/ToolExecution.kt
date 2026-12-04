package com.hilex.app.application.tools

import com.hilex.core.model.AgentMode
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.extensions.plugin.PluginTaskIdentity
import com.hilex.tools.framework.ApprovalRequest
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolDescriptor
import kotlinx.serialization.json.JsonObject

/** App execution entry points; conversation presentation does not own dispatch. */
interface ToolExecution {
    fun onApprovalCard(
        approvalId: String,
        request: ApprovalRequest,
    ): Pair<ToolDescriptor, PluginTaskIdentity>

    // Preserve explicit original-call identity, authorization context and cancellation.
    @Suppress("LongParameterList")
    fun dispatchToolCall(
        toolCallId: String,
        turnId: String,
        toolNameRaw: String,
        rawArgsJson: String,
        mode: AgentMode = AgentMode.ACT,
        chatToolsEnabled: Boolean = false,
        parent: ExecutableToolCall? = null,
        callbackCancel: CancelSignal? = null,
    ): ToolDispatchOutcome

    fun dispatchScriptToolCall(
        parent: ExecutableToolCall,
        id: String,
        tool: String,
        arguments: JsonObject,
        cancel: CancelSignal,
    ): ToolDispatchOutcome
}
