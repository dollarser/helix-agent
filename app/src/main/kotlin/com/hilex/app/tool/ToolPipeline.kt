package com.hilex.app.tool

import com.helix.core.model.ToolName
import com.helix.core.model.ToolVersion
import com.helix.core.policy.DataSensitivity
import com.helix.extensions.a2a.A2aToolDispatchFacts
import com.helix.extensions.mcp.McpToolDispatchFacts
import com.helix.tools.framework.AuditSink
import com.helix.tools.framework.ToolDescriptor
import com.helix.tools.framework.ToolDispatcher
import com.helix.tools.framework.ToolOrigin
import com.helix.tools.framework.ToolRegistry
import com.helix.tools.framework.ToolScheduler
import com.hilex.app.approval.StorageApprovalBroker
import kotlinx.serialization.json.JsonObject

/**
 * The app's tool pipeline bundle (roadmap HXA-036/037): the registered tool contracts +
 * registry, the production [ToolDispatcher] (doc 11: Dispatcher 唯一入口), the
 * deterministic [ToolScheduler] (bounded platform-decided parallelism, call-order
 * back-fill) and the storage-backed [StorageApprovalBroker]. AppContainer constructs it
 * once per process (doc 02 section 12: AppContainer creates the process-level Tool
 * Registry and the dispatcher stack); the chat service and the UI observe it through this
 * façade — the UI never touches the dispatcher, the scheduler, the broker or storage
 * directly.
 *
 * The HXA-036 registered set is the first real tool, `time_now` (read-only, no approval); the
 * mutating tools arrive with their own HXAs and register here.
 */
@Suppress("LongParameterList") // Process-level services and discovery inputs supplied by the composition root.
class ToolPipeline(
    val registry: ToolRegistry,
    val dispatcher: ToolDispatcher,
    val broker: StorageApprovalBroker,
    val auditSink: AuditSink,
    val scheduler: ToolScheduler,
    val plugins: com.helix.extensions.plugin.PluginRegistry? = null,
    /**
     * HXA-209 (ADR-PERMISSIONS-001 section 1.1): the shared disabled-tool predicate — the
     * ONE instance the model schema, tools_search, the loaded window and the execution entry
     * all read, so a disable can never be visible on one surface and refused on another.
     * Null when no availability store is wired (everything stays visible).
     */
    val disabledToolFilter: ((sessionId: String, descriptor: ToolDescriptor) -> Boolean)? = null,
    val skills: com.helix.extensions.skills.SkillRepository? = null,
    val pluginPromptContext: ((String, String?) -> com.hilex.app.plugin.PluginPromptContext)? = null,
    mcpEndpointAliases: () -> Map<String, Set<String>> = { emptyMap() },
) {
    internal val mcpDiscovery =
        com.hilex.app.mcp
            .McpToolDiscovery(registry, ::modelAvailability, mcpEndpointAliases)

    internal fun modelAvailability(sessionId: String): (ToolDescriptor) -> Boolean {
        val native = plugins?.modelAvailability(sessionId)
        return { descriptor ->
            (disabledToolFilter?.invoke(sessionId, descriptor) ?: true) &&
                (native?.invoke(descriptor) ?: (descriptor.origin !is ToolOrigin.PluginOrigin))
        }
    }

    private var mcpFactsProvider:
        ((String, String, ToolDescriptor, JsonObject, DataSensitivity) -> McpToolDispatchFacts?)? = null
    private var a2aFactsProvider:
        ((String, ToolDescriptor, JsonObject, DataSensitivity) -> A2aToolDispatchFacts?)? = null

    fun installMcpFactsProvider(
        provider: (String, String, ToolDescriptor, JsonObject, DataSensitivity) -> McpToolDispatchFacts?,
    ) {
        check(mcpFactsProvider == null) { "MCP dispatch facts provider is already installed" }
        mcpFactsProvider = provider
    }

    fun mcpDispatchFacts(
        sessionId: String,
        toolCallId: String,
        descriptor: ToolDescriptor,
        arguments: JsonObject,
        sensitivity: DataSensitivity,
    ): McpToolDispatchFacts? = mcpFactsProvider?.invoke(sessionId, toolCallId, descriptor, arguments, sensitivity)

    fun installA2aFactsProvider(
        provider: (String, ToolDescriptor, JsonObject, DataSensitivity) -> A2aToolDispatchFacts?,
    ) {
        check(a2aFactsProvider == null) { "A2A dispatch facts provider is already installed" }
        a2aFactsProvider = provider
    }

    fun a2aDispatchFacts(
        sessionId: String,
        descriptor: ToolDescriptor,
        arguments: JsonObject,
        sensitivity: DataSensitivity,
    ): A2aToolDispatchFacts? = a2aFactsProvider?.invoke(sessionId, descriptor, arguments, sensitivity)

    /**
     * Resolves the newest registered version of [name] — null when the tool (or the name
     * itself, which must be a valid [ToolName]) is not registered. Model-requested tool
     * calls are matched against the registry this way; an unknown name is a stable
     * dispatcher rejection, not an app crash.
     */
    fun resolveLatest(name: String): ToolDescriptor? =
        runCatching { ToolName(name) }
            .getOrNull()
            ?.let { registry.resolveLatest(it) }

    /** The version the registry binds to [name] (0 when unregistered — a placeholder the
     * dispatcher rejects as unknown before the version is ever consulted). */
    fun versionFor(name: String): ToolVersion = resolveLatest(name)?.version ?: ToolVersion(0)

    /** Clears the dispatcher's same-turn denial set for [turnId] (called at turn end). */
    fun endTurn(turnId: String) {
        dispatcher.endTurn(turnId)
    }
}
