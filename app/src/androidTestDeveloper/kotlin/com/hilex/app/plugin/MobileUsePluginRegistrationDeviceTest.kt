package com.hilex.app.plugin

import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.eval.OwnedAccessibilityBackend
import com.hilex.tools.framework.ToolOrigin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** App-level proof that Mobile Use is a Plugin contribution, not a renamed built-in tool group. */
class MobileUsePluginRegistrationDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val container get() = app.appContainer

    private val backend = OwnedAccessibilityBackend(app)

    @Before fun requireBackend() = runBlocking { backend.connectForMobileTools() }

    @After fun restoreBackend() = backend.close()

    @Test
    fun nativeDisableRepairAndReenableUseTheProductionCatalog() {
        val service = container.pluginService
        val record = service.list().single { it.native?.pluginId == "mobile-use" }
        val tools = container.toolPipeline.registry
        val session =
            java.util.UUID
                .randomUUID()
                .toString()
        container.storage.sessions.create(session, "Native fixture", null, null, 0)
        val lines =
            com.hilex.app.internal
                .PrefsLineStore(app, "helix-mobile-use", synchronous = true)
        val globalKey = globalKey()
        val originalLines = lines.lines(globalKey)
        val grants =
            com.hilex.extensions.mobileuse.config
                .MobileUseGrantStore(lines::lines, lines::setLines, { service.catalog.selectionId(it, "mobile-use") })
        grants.configureGlobal(setOf(app.packageName), false)
        try {
            service.setEnabled(record.id, true)
            val old = mobileUseBinding()
            service.catalog.select(session, record.id, false)
            val source = requireNotNull(tools.resolveBinding(old)).descriptor.origin.canonicalOf()
            assertEquals(false, service.catalog.sourceAvailable(source, session))
            service.catalog.select(session, record.id, true)
            assertEquals(true, service.catalog.sourceAvailable(source, session))
            val center =
                com.hilex.extensions.mobileuse.automation
                    .AutomationPermissionCenter(app)
            assertNotNull(center.conversationGrant(session))
            val persisted = service.catalog.selected(session)
            val accessibility = center.serviceState()
            val root =
                com.hilex.tools.deviceaccess.DeviceAccess
                    .root("mobile-use")
            val rootGrant = root?.cachedAppGrant
            service.setEnabled(record.id, false)
            // A plugin revocation denies a previously admitted call without revoking app OS grants.
            assertEquals(null, center.conversationGrant(session))
            assertEquals(persisted, service.catalog.selected(session))
            assertEquals(accessibility, center.serviceState())
            assertEquals(rootGrant, root?.cachedAppGrant)
            service.repairNative(record.id)
            assertEquals(false, service.list().single { it.id == record.id }.enabled)
            assertEquals(null, tools.resolveBinding(old))
            service.setEnabled(record.id, true)
            assertEquals(true, container.pluginRegistry.ready("mobile-use"))
            assertEquals(null, tools.resolveBinding(old))
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                service.remove(service.list().single { it.id == record.id })
            }
        } finally {
            service.catalog.select(session, record.id, false)
            lines.setLines(globalKey, originalLines)
            service.setEnabled(record.id, record.enabled)
            container.storage.deleteSessionPermanently(session)
        }
    }

    private fun globalKey() = com.hilex.extensions.mobileuse.config.MobileUseGrantStore.CONFIG_KEY

    private fun mobileUseBinding() =
        container.toolPipeline.registry
            .snapshot()
            .first {
                (it.descriptor.origin as? ToolOrigin.PluginOrigin)?.pluginId == "mobile-use"
            }.ref

    @Test
    fun mobileUseRegistersOnceWithPluginProvenance() {
        val manifest = container.pluginRegistry.find("mobile-use")
        assertNotNull(manifest)
        assertEquals("1", manifest?.version)
        assertEquals("mobile-use", manifest?.helixRuntimeId)

        val uiTools =
            container.toolPipeline.registry
                .all()
                .filter { (it.name.value.startsWith("ui_") || it.name.value.startsWith("mobile_")) }
        assertEquals(
            setOf(
                "mobile_screen",
                "mobile_find",
                "mobile_click",
                "mobile_long_press",
                "mobile_set_text",
                "mobile_ime_action",
                "mobile_set_value",
                "mobile_scroll",
                "mobile_swipe",
                "mobile_type",
                "mobile_wait",
                "mobile_apps",
                "mobile_launch",
                "mobile_system",
                "mobile_gesture",
                "mobile_capture_series",
            ),
            uiTools.map { it.name.value }.toSet(),
        )
        val expected = ToolOrigin.PluginOrigin("mobile-use", "1", "mobile-use")
        assertTrue(uiTools.all { it.origin == expected })
        assertTrue(uiTools.all { it.contractHash.hex.length == 64 })
    }
}
