package com.hilex.app.proot

import com.hilex.app.application.tools.ToolModelSchemaProjection
import com.hilex.app.mcp.McpToolDiscovery
import com.hilex.app.mcp.ToolDiscoveryWorkset
import com.hilex.app.plan.PlanTools
import com.hilex.core.agent.ModelInputEstimate
import com.hilex.core.model.ToolName
import com.hilex.tools.browser.BrowserDownloadTool
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalToolDiscoveryTest {
    private val registry = ToolRegistry()
    private val discovery = McpToolDiscovery(registry).also { it.register(registry) }
    private val run = LinuxRunTool.descriptor()
    private val catalog =
        listOf(
            run,
            DetachedJobTools.control(false),
            DetachedJobTools.control(true),
            DetachedJobTools.collect(),
            DetachedJobTools.await(),
            ProotLogTool.descriptor(),
            BrowserDownloadTool.descriptor(ToolOrigin.PluginOrigin("browser", "1", "browser")),
            PlanTools.descriptor(),
        )

    init {
        catalog.forEach { descriptor ->
            registry.register(
                descriptor,
                object : ToolExecutor {
                    override fun execute(call: com.hilex.tools.framework.ExecutableToolCall) =
                        ToolExecutorResult.Completed(buildJsonObject {})
                },
            )
        }
    }

    @Test fun terminalIntentRanksExecutionFirstWhileKeepingComplementaryCapabilities() {
        val query = "terminal command execute"
        val selected = discovery.search("s", query, 8)
        assertEquals(run, selected.first())
        assertEquals(run, discovery.search("other", "终端 执行", 8).first())
        assertEquals(listOf(run), discovery.search("exact", run.name.value, 8))
        val visible = discovery.visible("s", registry.all())
        assertTrue(visible.containsAll(ToolDiscoveryWorkset.complete(selected, catalog)))
        assertTrue(visible.any { it.name.value == LinuxRunTool.NAME })
        assertTrue(visible.any { it.name.value == DetachedJobTools.COLLECT })
        // Historical substring selection, only for this frozen production-descriptor comparison.
        val oldMatches =
            catalog.filter { tool ->
                val fields =
                    tool.inputSchema["properties"]
                        ?.jsonObject
                        ?.keys
                        .orEmpty()
                        .joinToString(" ")
                val text = "${tool.name.value} ${tool.description} $fields".lowercase()
                query.split(' ').any { it in text }
            }
        val oldTokens = tokens(ToolDiscoveryWorkset.complete(oldMatches, catalog))
        val newTokens = tokens(ToolDiscoveryWorkset.complete(selected, catalog))
        println(
            "terminal_discovery oldMatches=${oldMatches.map { it.name.value }} " +
                "newMatches=${selected.map { it.name.value }} oldTokens=$oldTokens newTokens=$newTokens",
        )
        val costs =
            catalog
                .sortedByDescending(ToolDiscoveryWorkset::bytes)
                .map { "${it.name.value}:${ToolDiscoveryWorkset.bytes(it)}" }
        println("terminal_costs $costs")
    }

    @Test fun videoProcessingQueriesSurfaceTheBundledMediaRuntime() {
        for (query in listOf("extract frames", "ffprobe", "视频", "抽帧")) {
            assertEquals(query, run, discovery.search(query, query, 4).firstOrNull())
        }
    }

    @Test fun explicitBackgroundDiscoveryPreservesTheCompleteLifecycleAndRecentExecutionTool() {
        val start = discovery.search("s", run.name.value, 1).single()
        val visible = discovery.visible("s", registry.all())
        assertTrue(visible.containsAll(ToolDiscoveryWorkset.complete(listOf(start), catalog)))
        assertTrue(run in visible)
        assertFalse(run in discovery.visible("other", registry.all()))
        assertTrue(visible.any { it.name == ToolName(DetachedJobTools.COLLECT) })
    }

    private fun tokens(tools: List<ToolDescriptor>): Long =
        ModelInputEstimate.of(emptyList(), tools.map(ToolModelSchemaProjection::project)).tools
}
