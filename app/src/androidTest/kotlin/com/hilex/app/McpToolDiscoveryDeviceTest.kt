package com.hilex.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.core.model.AgentMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.ToolOperationClass
import com.hilex.tools.framework.ToolOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McpToolDiscoveryDeviceTest {
    @Test
    @Suppress("LongMethod") // One production dispatcher flow and guaranteed registry cleanup.
    fun searchExposesOnlyMatchingEnabledSchemasAndDisableDropsThem() {
        val container = ApplicationProvider.getApplicationContext<HelixApplication>().appContainer
        InstrumentationRegistry.getArguments().getString("discoveryPreviousFixture")?.let { previous ->
            require(previous.startsWith("catalog-"))
            val owned = requireNotNull(container.storage.sessions.find(previous))
            require(owned.title == "Catalog test" && owned.providerId == null && owned.modelId == null)
            val turns = container.storage.turns.listBySession(previous)
            require(turns.all { it.state == "CREATED" })
            require(turns.flatMap { container.storage.toolCalls.listByTurn(it.id) }.all { it.name == "tools_search" })
            container.storage.deleteSessionPermanently(previous)
        }
        val pipeline = container.toolPipeline
        val search = requireNotNull(pipeline.resolveLatest("tools_search"))
        val server = "discoveryfixture"
        val session = "catalog-${System.nanoTime()}"
        val turn = "catalog-turn-${System.nanoTime()}"
        val chat = container.chatService
        container.storage.sessions.create(session, "Catalog test", null, null, System.currentTimeMillis())
        container.storage.turns.start(turn, session, System.currentTimeMillis())
        chat.openSession(session)
        val catalog =
            (0 until 500).map { index ->
                search.copy(
                    name =
                        com.hilex.tools.framework.RemoteToolNames
                            .mcp(server, "tool_$index"),
                    description = "catalog operation $index",
                    operationClass = ToolOperationClass.NETWORK,
                    origin = ToolOrigin.McpOrigin(server, "2025-03-26", "a".repeat(64)),
                )
            }
        pipeline.registry.replaceMcpServer(
            server,
            catalog.map {
                com.hilex.tools.framework.ToolBinding(
                    it,
                    object : com.hilex.tools.framework.ToolExecutor {
                        override fun execute(call: com.hilex.tools.framework.ExecutableToolCall) =
                            com.hilex.tools.framework.ToolExecutorResult.Cancelled
                    },
                )
            },
        )
        try {
            val result =
                container.toolExecution.dispatchToolCall(
                    turn,
                    turn,
                    "tools_search",
                    """{"query":"tool_499"}""",
                    mode = AgentMode.ACT,
                )
            assertTrue(result.toString(), result is ToolDispatchOutcome.Succeeded)
            val payload = (result as ToolDispatchOutcome.Succeeded).result.payload
            val match =
                org.json
                    .JSONObject(payload)
                    .getJSONArray("tools")
                    .getJSONObject(0)
            assertEquals(setOf("name", "description", "source", "category"), match.keys().asSequence().toSet())
            val visible =
                pipeline.mcpDiscovery
                    .visible(session, pipeline.registry.all())
                    .filter { it.origin is ToolOrigin.McpOrigin }
            assertEquals(
                listOf(
                    com.hilex.tools.framework.RemoteToolNames
                        .mcp(server, "tool_499")
                        .value,
                ),
                visible.map {
                    it.name.value
                },
            )
            pipeline.registry.replaceMcpServer(server, emptyList())
            assertTrue(pipeline.mcpDiscovery.visible(session, pipeline.registry.all()).none { it in catalog })
        } finally {
            pipeline.registry.replaceMcpServer(server, emptyList())
            pipeline.endTurn(turn)
            chat.closeSession()
            container.storage.deleteSessionPermanently(session)
        }
    }
}
