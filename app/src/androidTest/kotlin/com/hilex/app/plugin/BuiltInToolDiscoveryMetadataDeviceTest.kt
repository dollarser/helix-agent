package com.hilex.app.plugin

import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.tools.framework.ToolOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Classification is a declared contract, never inferred from spelling or wire aliases. */
class BuiltInToolDiscoveryMetadataDeviceTest {
    @Test
    fun registeredHostToolsDeclareTheirDiscoveryCategories() {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val descriptors =
            app.appContainer.toolPipeline.registry
                .all()
        val local =
            descriptors.filter {
                it.origin == ToolOrigin.BuiltInOrigin || it.origin is ToolOrigin.PluginOrigin
            }
        assertTrue("Expected production tools", local.isNotEmpty())
        assertTrue(
            "Missing declared categories: " + local.filter { it.discovery.category == null }.map { it.name.value },
            local.all { it.discovery.category != null },
        )
        val categories = local.associate { it.name.value to it.discovery.category }
        assertEquals("files", categories["read"])
        assertEquals("knowledge", categories["knowledge_read"])
        assertEquals("device", categories["hilex_create_reminder"])
        assertEquals("goals", categories["goal_update"])
        assertEquals("tools", categories["tools_search"])
        val info = local.single { it.name.value == "device_info" }
        val share = local.single { it.name.value == "device_share" }
        assertTrue(
            com.hilex.app.mcp.ToolDiscoveryMetadata
                .of(info)
                .searchText
                .contains("设备 信息"),
        )
        assertTrue(
            com.hilex.app.mcp.ToolDiscoveryMetadata
                .of(share)
                .searchText
                .contains("备忘录"),
        )
    }
}
