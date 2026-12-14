package com.hilex.app.deviceaccess

import android.accessibilityservice.AccessibilityService
import android.app.UiAutomation
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.MainActivity
import com.hilex.app.tool.DevicePermissionTool
import com.hilex.app.ui.PermissionFlow
import com.hilex.app.ui.SystemPermissionRequest
import com.hilex.app.ui.resetDeterministicUiState
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolRegistry
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class AccessibilityPermissionRequestDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun resumedExecutorOpensAndroidSettingsWithoutChangingTheGrant() {
        compose.resetDeterministicUiState()
        val original = compose.activity
        val app = original.applicationContext
        val ui =
            InstrumentationRegistry.getInstrumentation().getUiAutomation(
                UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES,
            )

        fun grantState() =
            listOf(Settings.Secure.ACCESSIBILITY_ENABLED, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                .map { Settings.Secure.getString(app.contentResolver, it) }
        val before = grantState()
        val route = SystemPermissionRequest(app).resolve("accessibility")
        require(route is PermissionFlow.SettingsPage) {
            "Fixture requires at least one Helix service needing authorization or reconnection"
        }
        val settings =
            requireNotNull(
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).resolveActivity(app.packageManager),
            ).packageName
        val registry = ToolRegistry()
        val descriptor = DevicePermissionTool.register(registry, app)
        val executor = registry.executor(descriptor.name, descriptor.version)
        val call =
            ExecutableToolCall(
                "accessibility-flow",
                DevicePermissionTool.NAME,
                "1",
                buildJsonObject { put("permission", "accessibility") },
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(30),
                object : CancelSignal {
                    override fun isCancelled() = false
                },
            )
        val request = CompletableFuture.supplyAsync { executor.execute(call) }
        try {
            awaitPackage(ui, settings)
            assertTrue(!request.isDone)
            InstrumentationRegistry.getInstrumentation().runOnMainSync { original.recreate() }
            compose.waitUntil(10_000) { original.isDestroyed }
            awaitPackage(ui, settings)
            assertTrue(!request.isDone)
        } finally {
            if (foregroundPackage(ui) == settings) {
                assertTrue(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            }
        }
        awaitPackage(ui, app.packageName)
        // Advance Compose frames while the recreated Activity restores its result launcher.
        compose.waitUntil(10_000) { request.isDone }
        val result = request.get(0, TimeUnit.SECONDS) as ToolExecutorResult.Completed
        assertTrue(original !== compose.activity)
        val receipt = result.output.jsonObject
        val recovery = requireNotNull(route.recovery)
        val expected = if (recovery.reason == "accessibility-enabled-not-connected") "granted" else "not-granted"
        assertEquals(expected, receipt.getValue("status").jsonPrimitive.content)
        assertEquals("settings-launched", receipt.getValue("dispatch").jsonPrimitive.content)
        assertEquals(recovery.reason, receipt.getValue("reason").jsonPrimitive.content)
        assertEquals(recovery.userAction, receipt.getValue("userAction").jsonPrimitive.content)
        assertEquals(before, grantState())
        assertTrue(SystemPermissionRequest(app).resolve("accessibility") is PermissionFlow.SettingsPage)
    }

    private fun awaitPackage(
        ui: UiAutomation,
        expected: String,
    ) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (foregroundPackage(ui) == expected) return
            SystemClock.sleep(100)
        }
        assertEquals(expected, foregroundPackage(ui))
    }

    private fun foregroundPackage(ui: UiAutomation): String? {
        val root = ui.rootInActiveWindow ?: return null
        return try {
            root.packageName?.toString()
        } finally {
            root.recycle()
        }
    }
}
