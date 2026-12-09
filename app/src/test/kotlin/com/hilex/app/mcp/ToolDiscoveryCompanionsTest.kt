package com.hilex.app.mcp

import com.hilex.core.model.ToolName
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

class ToolDiscoveryCompanionsTest {
    private val registry = ToolRegistry().also { McpToolDiscovery(it).register(it) }
    private val base = requireNotNull(registry.resolveLatest(ToolName("tools_search")))
    private val origin = ToolOrigin.PluginOrigin("new-plugin", "1", "native")

    private fun tool(
        name: String,
        vararg companions: String,
    ) = base.copy(
        name = ToolName(name),
        origin = origin,
        modelInputOverride = null,
        discoveryCompanions = companions.map(::ToolName).toSet(),
    )

    @Test fun arbitraryPluginExpandsTransitiveCycleOnceInStableOrder() {
        val action = tool("sample_act", "sample_observe")
        val observe = tool("sample_observe", "sample_frame")
        val frame = tool("sample_frame", "sample_act")
        assertEquals(
            listOf(action, observe, frame),
            ToolDiscoveryWorkset.complete(listOf(action), listOf(frame, observe, action)),
        )
    }

    @Test fun unavailableMatchesAndCompanionsCannotEnterTheSnapshot() {
        val action = tool("sample_act", "sample_observe")
        val observe = tool("sample_observe")
        assertEquals(emptyList<Any>(), ToolDiscoveryWorkset.complete(listOf(action), listOf(observe)))
        assertEquals(listOf(action), ToolDiscoveryWorkset.complete(listOf(action), listOf(action)))
        val replacement = action.copy(description = "Replacement implementation contract")
        assertEquals(emptyList<Any>(), ToolDiscoveryWorkset.complete(listOf(action), listOf(replacement, observe)))
    }

    @Test fun missingCompanionDoesNotBorrowAnotherOriginOrActivateIt() {
        val action = tool("sample_act", "sample_observe")
        val foreign = tool("sample_observe").copy(origin = origin.copy(pluginVersion = "2"))
        assertEquals(listOf(action), ToolDiscoveryWorkset.complete(listOf(action), listOf(action, foreign)))
    }

    @Test fun exposureBudgetKeepsTheCompleteCompanionGroupOrOmitsIt() {
        val recent = tool("sample_act", "sample_observe")
        val observe = tool("sample_observe")
        val huge =
            tool("sample_huge").copy(
                inputSchema =
                    kotlinx.serialization.json.buildJsonObject {
                        put("type", kotlinx.serialization.json.JsonPrimitive("object"))
                        put("description", kotlinx.serialization.json.JsonPrimitive("x".repeat(70_000)))
                    },
            )
        val available = listOf(huge, recent, observe)
        assertEquals(listOf(recent, observe), ToolDiscoveryWorkset.retain(emptyList(), listOf(recent), available))
        assertEquals(listOf(huge), ToolDiscoveryWorkset.retain(listOf(huge), listOf(recent), available))
    }

    @Test fun recentPluginGroupFitsAtBudgetAndIsDeferredTogetherOneByteOver() {
        val recent = tool("sample_act", "sample_observe")
        val observe = tool("sample_observe")

        fun current(padding: Int) =
            tool("sample_new").copy(
                inputSchema =
                    kotlinx.serialization.json.buildJsonObject {
                        put("type", kotlinx.serialization.json.JsonPrimitive("object"))
                        put("description", kotlinx.serialization.json.JsonPrimitive("x".repeat(padding)))
                    },
            )
        val budget = 64 * 1024L
        val padding = (budget - listOf(current(0), recent, observe).sumOf(ToolDiscoveryWorkset::bytes)).toInt()
        for (extra in 0..1) {
            val selected = current(padding + extra)
            val available = listOf(selected, recent, observe)
            assertEquals(budget + extra, available.sumOf(ToolDiscoveryWorkset::bytes))
            assertEquals(
                if (extra == 0) available else listOf(selected),
                ToolDiscoveryWorkset.retain(listOf(selected), listOf(recent), available),
            )
            assertEquals(listOf(recent, observe), ToolDiscoveryWorkset.complete(listOf(recent), available))
        }
    }
}
