package com.hilex.app.mcp

import com.hilex.core.model.SafetyProfile
import com.hilex.core.policy.DataSensitivity
import com.hilex.extensions.mcp.McpDynamicToolBridge
import com.hilex.extensions.mcp.McpHandshakeService
import com.hilex.extensions.mcp.McpHandshakeSnapshot
import com.hilex.extensions.mcp.McpResourceBlob
import com.hilex.extensions.mcp.McpServerConfig
import com.hilex.extensions.mcp.McpSessionCheckpointTracker
import com.hilex.extensions.mcp.McpSessionSendSummary
import com.hilex.extensions.mcp.McpSsrfEndpointGate
import com.hilex.extensions.mcp.McpToolDispatchFacts
import com.hilex.extensions.mcp.McpToolRuntime
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolRegistry
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap

@Suppress("TooManyFunctions") // MCP lifecycle facade includes live-call cleanup coordination
class McpAppService(
    private val storage: McpStorageBridge,
    private val profile: () -> SafetyProfile,
    private val registry: ToolRegistry,
    lanScopes: () -> Set<com.hilex.core.policy.NetworkOriginScope> = { emptySet() },
    private val prepareCredential: suspend (McpServerConfig) -> Unit = {},
    publishResourceBlob: ((ExecutableToolCall, McpResourceBlob, Int) -> JsonObject)? = null,
    private val media: com.hilex.extensions.mcp.McpResultMedia =
        com.hilex.extensions.mcp
            .McpResultMedia(),
    private val sourceAvailable: (String, String?) -> Boolean = { _, _ -> true },
) {
    private val callGate = Any()
    private val liveCalls = mutableMapOf<String, Int>()

    fun cleanupIfIdle(
        serverId: String,
        cleanup: () -> Unit,
    ): Boolean =
        synchronized(callGate) {
            if (liveCalls.getOrDefault(serverId, 0) != 0) {
                false
            } else {
                cleanup()
                true
            }
        }

    private fun <T> withLiveCall(
        serverId: String,
        admitted: () -> Unit,
        block: () -> T,
    ): T {
        synchronized(callGate) {
            admitted()
            liveCalls[serverId] = liveCalls.getOrDefault(serverId, 0) + 1
        }
        try {
            return block()
        } finally {
            synchronized(callGate) {
                val remaining = liveCalls.getValue(serverId) - 1
                if (remaining == 0) liveCalls.remove(serverId) else liveCalls[serverId] = remaining
            }
        }
    }

    private val endpointGate = McpSsrfEndpointGate(profile, lanScopes)
    private val handshake = McpHandshakeService(storage.credentials(), endpointGate, "Helix", "1")
    private val runtime =
        McpToolRuntime(
            storage.credentials(),
            endpointGate,
            "Helix",
            "1",
            prepareCredential,
            publishResourceBlob = publishResourceBlob,
        )
    private val activeBridges = ConcurrentHashMap<String, McpDynamicToolBridge>()
    private val trackers = ConcurrentHashMap<String, McpSessionCheckpointTracker>()
    private val pendingSummaries = ConcurrentHashMap<String, PendingSend>()
    private val sentBySession = ConcurrentHashMap<String, ArrayDeque<McpSessionSendSummary>>()

    private fun requireSource(
        serverId: String,
        sessionId: String?,
    ) {
        if (!sourceAvailable(serverId, sessionId)) {
            throw java.util.concurrent.CancellationException("CONNECTOR_SESSION_DISABLED")
        }
    }

    fun registerDisabled(
        id: String,
        endpoint: String,
        authAlias: String?,
    ): McpServerConfig = storage.registerDisabled(id, endpoint, authAlias)

    suspend fun testConnection(id: String): McpHandshakeSnapshot {
        val config = storage.load(id)
        prepareCredential(config)
        return handshake.testConnection(config)
    }

    /** User action after reviewing the test snapshot and exact tool selection. */
    fun enable(
        snapshot: McpHandshakeSnapshot,
        toolNames: Set<String>,
    ) {
        val available = snapshot.metadata.tools.associateBy { it.name }
        require(toolNames.isNotEmpty() || snapshot.metadata.capabilities.resources) {
            "select a tool or use a Resources-capable server"
        }
        require(toolNames.all { it in available }) { "MCP tool selection contains an unknown tool" }
        val enabledConfig = storage.load(snapshot.serverId.value).copy(enabled = true)
        val selected = toolNames.sorted().map { McpToolSchemaAdapter.adapt(available.getValue(it)) }
        lateinit var bridge: McpDynamicToolBridge
        val onSend: (com.hilex.tools.framework.ExecutableToolCall) -> Unit = { call ->
            check(activeBridges[snapshot.serverId.value] === bridge) { "MCP_SERVER_DISABLED_OR_REPLACED" }
            requireSource(snapshot.serverId.value, call.sessionId)
            pendingSummaries.remove(call.toolCallId)?.let { pending -> recordSent(pending.sessionId, pending.summary) }
        }
        val baseCaller = runtime.caller(enabledConfig, onSend = onSend)
        val resourceCaller = runtime.caller(enabledConfig, resourceOperation = true, onSend = onSend)
        bridge =
            McpDynamicToolBridge(
                config = enabledConfig,
                identity = snapshot.identity,
                metadata = selected,
                media = media,
                resourceCaller =
                    if (snapshot.metadata.capabilities.resources) {
                        guardedCaller(snapshot.serverId.value, { bridge }, resourceCaller)
                    } else {
                        null
                    },
                caller = guardedCaller(snapshot.serverId.value, { bridge }, baseCaller),
            )
        synchronized(callGate) {
            bridge.register(registry) {
                storage.enableSnapshot(snapshot, toolNames)
                activeBridges[snapshot.serverId.value] = bridge
            }
        }
    }

    private fun guardedCaller(
        serverId: String,
        bridge: () -> McpDynamicToolBridge,
        caller: com.hilex.extensions.mcp.McpToolCaller,
    ) = com.hilex.extensions.mcp.McpToolCaller { call, name ->
        withLiveCall(serverId, admitted = {
            com.hilex.extensions.mcp.requireMcpCallAdmission {
                requireSource(serverId, call.sessionId)
                check(activeBridges[serverId] === bridge()) { "MCP_SERVER_DISABLED_OR_REPLACED" }
            }
        }) { caller.call(call, name) }
    }

    fun isActive(serverId: String): Boolean = activeBridges.containsKey(serverId)

    /** A loaded bridge is not proof that subsequently saved configuration is in effect. */
    fun configurationLoaded(serverId: String): Boolean =
        activeBridges[serverId]?.matchesConfiguration(storage.load(serverId)) == true

    fun loadedServerIdentity(serverId: String) = activeBridges[serverId]?.serverIdentity()

    fun disable(serverId: String) {
        synchronized(callGate) {
            registry.replaceMcpServer(serverId, emptyList()) {
                storage.disable(serverId)
                activeBridges.remove(serverId)
            }
        }
    }

    fun delete(serverId: String) {
        disable(serverId)
        trackers.keys.removeIf { it.endsWith(":$serverId") }
        pendingSummaries.entries.removeIf { it.value.summary.serverId.value == serverId }
        // Bounded historical disclosure summaries survive uninstall, including other servers' sends.
        storage.delete(serverId)
    }

    @Suppress("ReturnCount") // non-MCP and inactive-server exits are distinct fail-closed boundaries
    fun dispatchFacts(
        sessionId: String,
        toolCallId: String,
        descriptor: ToolDescriptor,
        arguments: JsonObject,
        sensitivity: DataSensitivity,
    ): McpToolDispatchFacts? {
        val origin = descriptor.origin as? com.hilex.tools.framework.ToolOrigin.McpOrigin ?: return null
        val bridge = activeBridges[origin.serverId] ?: return null
        val tracker = trackers.getOrPut("$sessionId:${origin.serverId}") { McpSessionCheckpointTracker() }
        val facts = bridge.dispatchFacts(descriptor, arguments, sensitivity, tracker)
        pendingSummaries[toolCallId] = PendingSend(sessionId, facts.sendSummary)
        if (pendingSummaries.size > MAX_PENDING_SUMMARIES) pendingSummaries.clear()
        return facts
    }

    fun sentSummaries(sessionId: String): List<McpSessionSendSummary> =
        sentBySession[sessionId]?.let { summaries -> synchronized(summaries) { summaries.toList() } }.orEmpty()

    private fun recordSent(
        sessionId: String,
        summary: McpSessionSendSummary,
    ) {
        val summaries = sentBySession.getOrPut(sessionId) { ArrayDeque() }
        synchronized(summaries) {
            summaries.addLast(summary)
            while (summaries.size > MAX_SESSION_SUMMARIES) summaries.removeFirst()
        }
    }

    private companion object {
        const val MAX_PENDING_SUMMARIES = 256
        const val MAX_SESSION_SUMMARIES = 128
    }

    private data class PendingSend(
        val sessionId: String,
        val summary: McpSessionSendSummary,
    )
}
