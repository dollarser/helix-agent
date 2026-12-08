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

class AccessibilityPermissionRequestDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun resumedExecutorOpensAndroidSettingsWithoutChangingTheGrant() {
        compose.resetDeterministicUiState()
        val app = compose.activity.applicationContext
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
        val result = executor.execute(call) as ToolExecutorResult.Completed
        val receipt = result.output.jsonObject
        val recovery = requireNotNull(route.recovery)
        assertEquals("request-launched", receipt.getValue("status").jsonPrimitive.content)
        assertEquals(recovery.reason, receipt.getValue("reason").jsonPrimitive.content)
        assertEquals(recovery.userAction, receipt.getValue("userAction").jsonPrimitive.content)
        try {
            awaitPackage(ui, settings)
        } finally {
            if (foregroundPackage(ui) == settings) {
                assertTrue(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            }
        }
        awaitPackage(ui, app.packageName)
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
