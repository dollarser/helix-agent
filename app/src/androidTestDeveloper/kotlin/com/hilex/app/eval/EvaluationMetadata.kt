package com.hilex.app.eval

import com.hilex.app.AppContainer
import com.hilex.app.chat.ModelToolExposureOrder
import com.hilex.app.goal.GoalLifecycleTools
import com.hilex.core.agent.ModePolicy
import com.hilex.core.agent.ToolModeProfile
import com.hilex.core.model.AgentMode
import com.hilex.extensions.plugin.preferredTools
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Opt-in fixture observation uses the exact saved Conversation grant, never a global session. */
internal fun evaluationAutomationPort(
    center: com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter,
    conversationId: String,
): com.hilex.extensions.mobileuse.automation.AutomationToolPort {
    val grant = requireNotNull(center.conversationGrant(conversationId))
    val call =
        com.hilex.tools.framework.ExecutableToolCall(
            "fixture-observe",
            "mobile_screen",
            "1",
            JsonObject(emptyMap()),
            com.hilex.core.model.ExecutionTargetType.LOCAL_ANDROID,
            java.time.Instant
                .now()
                .plusSeconds(120),
            com.hilex.core.model.NoCancellation,
            conversationId,
            "fixture-setup",
            grant.scope.toScopeRef(),
        )
    return com.hilex.extensions.mobileuse.automation
        .PermissionCenterAutomationToolPort(center)
        .forCall(call)
}

/** Records every exposed contract, including tools the model did not select. */
internal fun exposedEvaluationTools(
    container: AppContainer,
    mode: AgentMode,
): JsonObject {
    val latest =
        container.toolPipeline.registry.all().groupBy { it.name }.values.map { versions ->
            versions.maxBy { it.version.value }
        }
    val control = container.chatService.runControl.value
    val session = requireNotNull(container.chatService.screen.value.openSessionId)
    val preferred = container.pluginRegistry.preferredTools(session)
    val admitted =
        ModePolicy
            .filterTools(mode, latest, control.chatToolsEnabled) {
                ToolModeProfile(it.discoveryOperationClass)
            }.filter {
                it.name.value !in
                    (com.hilex.app.memory.MemoryTools.reads + com.hilex.app.memory.MemoryTools.writes) ||
                    container.memory?.enabled == true
            }.filter { it.name.value !in GoalLifecycleTools.names || mode != AgentMode.PLAN }
    val exposed =
        container.toolPipeline.mcpDiscovery
            .visible(
                session,
                admitted,
                ModelToolExposureOrder.defaultNames(preferred),
            ).filter { container.toolPipeline.disabledToolFilter?.invoke(session, it) ?: true }
            .filter {
                it.name.value !in
                    (com.hilex.app.memory.MemoryTools.reads + com.hilex.app.memory.MemoryTools.writes) ||
                    container.memory?.enabled == true
            }.filter { it.name.value !in GoalLifecycleTools.names || mode != AgentMode.PLAN }
            .let {
                ModelToolExposureOrder.prioritize(
                    it,
                    preferred = preferred,
                )
            }
    return buildJsonObject { exposed.forEach { put(it.name.value, it.version.value) } }
}

internal fun evaluationDevice(): JsonObject =
    buildJsonObject {
        put("model", android.os.Build.MODEL)
        put("api", android.os.Build.VERSION.SDK_INT)
        put(
            "abi",
            android.os.Build.SUPPORTED_ABIS
                .first(),
        )
        put("pageSizeBytes", android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE))
    }

/** Counts observed durable rows only; unmeasured recovery/first-pass metrics stay absent. */
internal fun evaluationTrajectory(
    container: AppContainer,
    sessionId: String,
): JsonObject {
    val storage = container.storage
    val turns = storage.turns.listBySession(sessionId)
    val calls = turns.flatMap { storage.toolCalls.listByTurn(it.id) }
    val approvals = calls.mapNotNull { storage.approvals.byToolCall(it.callId) }
    return buildJsonObject {
        put("turns", turns.size)
        put("modelCalls", turns.sumOf { storage.modelCalls.listByTurn(it.id).size })
        put("toolCalls", calls.size)
        put("approvalsRequired", approvals.size)
        put("approvalsAnswered", approvals.count { it.decision != null })
        put("unknownEffects", calls.count { storage.toolResults.byToolCall(it.callId)?.status == "NEEDS_REVIEW" })
    }
}
