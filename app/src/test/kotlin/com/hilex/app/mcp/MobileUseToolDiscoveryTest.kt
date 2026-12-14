package com.hilex.app.mcp

import com.hilex.core.model.ToolName
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileUseToolDiscoveryTest {
    private val registry = ToolRegistry()
    private val discovery = McpToolDiscovery(registry).also { it.register(registry) }
    private val search = requireNotNull(registry.resolveLatest(ToolName("tools_search")))
    private val origin = ToolOrigin.PluginOrigin("mobile-use", "0.2.0", "mobile-use")
    private val gesture =
        search.copy(
            name = ToolName("mobile_gesture"),
            origin = origin,
            discoveryCompanions = setOf(ToolName("mobile_screen")),
        )
    private val device = search.copy(name = ToolName("mobile_screen"), origin = origin)

    init {
        listOf(gesture, device).forEach { descriptor ->
            registry.register(
                descriptor,
                object : ToolExecutor {
                    override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                        error("Discovery must not execute")
                    }
                },
            )
        }
    }

    @Test fun bilingualPluginNamesDiscoverTheSameToolsWithoutBroadeningAdmission() {
        for (query in listOf("手机操作", "Mobile Use", "mobile-use")) {
            assertEquals(setOf(gesture, device), discovery.search("selected", query, 8).toSet())
        }
        discovery.visible("restricted", listOf(search))
        assertTrue(discovery.search("restricted", "手机操作", 8).isEmpty())
        val denied = McpToolDiscovery(registry) { _, _ -> false }
        assertTrue(denied.search("denied", "手机操作", 8).isEmpty())
        discovery.visible("selected", registry.all())
        val entry = requireNotNull(discovery.catalog("selected")).entries.single { it.source == "plugin:mobile-use" }
        assertEquals(listOf("mobile-use", "Mobile Use", "手机操作"), entry.aliases)
    }

    @Test fun gestureSearchLoadsItsFrameContractInOnlyTheRequestingConversation() {
        discovery.visible("selected", registry.all())
        assertEquals(listOf(gesture), discovery.search("selected", "mobile_gesture", 1))
        assertEquals(setOf(search, gesture, device), discovery.visible("selected", registry.all()).toSet())
        assertEquals(listOf(search), discovery.visible("other", registry.all()))
    }

    @Test fun disabledOrRevokedFrameContractCannotBeLoadedAsADependency() {
        var allowed = true
        val filtered = McpToolDiscovery(registry) { _, tool -> allowed || tool != device }
        filtered.search("selected", "mobile_gesture", 1)
        assertTrue(device in filtered.visible("selected", registry.all()))
        allowed = false
        assertFalse(device in filtered.visible("selected", registry.all()))
        filtered.search("selected", "mobile_gesture", 1)
        assertFalse(device in filtered.visible("selected", registry.all()))
    }

    @Test fun dependencyCannotEscapeTheAdmittedRequestSnapshot() {
        discovery.visible("selected", listOf(search, gesture))
        discovery.search("selected", "mobile_gesture", 1)
        assertEquals(setOf(search, gesture), discovery.visible("selected", listOf(search, gesture)).toSet())
    }

    @Test fun frameDependencyNeverBorrowsAnotherPluginOrRuntimeBinding() {
        for (foreign in listOf(
            ToolOrigin.PluginOrigin("other", "0.2.0", "mobile-use"),
            ToolOrigin.PluginOrigin("mobile-use", "0.2.0", "other-runtime"),
            ToolOrigin.PluginOrigin("mobile-use", "0.3.0", "mobile-use"),
        )) {
            assertEquals(
                listOf(gesture),
                ToolDiscoveryWorkset.complete(listOf(gesture), listOf(gesture, device.copy(origin = foreign))),
            )
        }
    }
}
