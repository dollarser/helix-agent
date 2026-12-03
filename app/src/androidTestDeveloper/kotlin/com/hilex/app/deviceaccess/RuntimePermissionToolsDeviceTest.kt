package com.hilex.app.deviceaccess

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.core.model.CancelSignal
import com.helix.core.model.ExecutionTargetType
import com.helix.tools.deviceaccess.ShizukuGrant
import com.helix.tools.deviceaccess.readShizukuGrant
import com.helix.tools.framework.ExecutableToolCall
import com.helix.tools.framework.ToolExecutorResult
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.ui.resetDeterministicUiState
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/** The two Android prompt journeys are re-armed by scripts/test-runtime-permission-tools.py. */
@SdkSuppress(minSdkVersion = 30)
class RuntimePermissionToolsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val ui by lazy { instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES) }
    private val launches = CopyOnWriteArrayList<Intent>()
    private val monitor =
        object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                launches += Intent(intent)
                return null
            }
        }

    @Before fun observeLaunches() {
        compose.resetDeterministicUiState()
        awaitPackage(app.packageName)
        instrumentation.addMonitor(monitor)
    }

    @After fun stopObservingLaunches() {
        instrumentation.removeMonitor(monitor)
    }

    @Test fun queriesReadLiveStateWithoutLaunchingAndroidUi() {
        assertQuery("android.permission.INTERNET", "unsupported")
        val shizuku =
            when (readShizukuGrant()) {
                ShizukuGrant.GRANTED -> "granted"
                ShizukuGrant.DENIED -> "not-granted"
                else -> "unavailable"
            }
        assertQuery("shizuku", shizuku)
        assertQuery("overlay", if (Settings.canDrawOverlays(app)) "granted" else "not-granted")
        assertQuery("calendar", if (granted(Manifest.permission.WRITE_CALENDAR)) "granted" else "not-granted")
    }

    @Test fun runtimeGrantIsObservedThroughTheStatusTool() {
        val permission = Manifest.permission.RECORD_AUDIO
        prepareFixture(permission)
        assertQuery(permission, "not-granted")
        assertEquals("request-launched", tool("device_request_permission", permission))
        clickPermissionButton("permission_allow_foreground_only_button")
        awaitHelix()
        compose.onNodeWithTag("permissionRecoveryOpenSettings").assertDoesNotExist()
        assertTrue(granted(permission))
        assertQuery(permission, "granted")
        val previous = launches.size
        assertEquals("already-granted", tool("device_request_permission", permission))
        instrumentation.waitForIdleSync()
        assertEquals(previous, launches.size)
    }

    @Test fun repeatedCalendarDenialOpensSettingsOnlyWhenUserTaps() {
        prepareFixture(Manifest.permission.WRITE_CALENDAR)
        repeat(2) { attempt ->
            assertQuery("calendar", "not-granted")
            val previous = launches.size
            assertEquals("request-launched", tool("device_request_permission", "calendar"))
            if (attempt == 0) {
                clickPermissionButton("permission_deny_button")
            } else {
                clickPermissionButton(
                    "permission_deny_button",
                    "permission_deny_and_dont_ask_again_button",
                    "permission_deny_dont_ask_again_button",
                )
            }
            awaitHelix()
            assertRuntimeRequestOnly(previous)
            awaitRecoveryAction()
            if (attempt == 0) compose.onNodeWithTag("permissionRecoveryDismiss").performClick()
            assertEquals(false, granted(Manifest.permission.WRITE_CALENDAR))
        }
        assertQuery("calendar", "not-granted")
        val previous = launches.size
        assertEquals("request-launched", tool("device_request_permission", "calendar"))
        awaitHelix()
        awaitRecoveryAction()
        assertRuntimeRequestOnly(previous)
        assertQuery("calendar", "not-granted")
        val beforeTap = launches.size
        compose.onNodeWithTag("permissionRecoveryOpenSettings").performClick()
        val details = launches.drop(beforeTap).single { it.action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS }
        assertEquals("package:${app.packageName}", details.dataString)
        val settings = requireNotNull(details.resolveActivity(app.packageManager)).packageName
        awaitPackage(settings)
        try {
            assertQuery("calendar", "not-granted", settings)
        } finally {
            assertTrue(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        }
        awaitHelix()
        awaitRecoveryAction()
        compose.onNodeWithTag("permissionRecoveryDismiss").performClick()
        compose.onNodeWithTag("permissionRecoveryOpenSettings").assertDoesNotExist()
        assertEquals(false, granted(Manifest.permission.WRITE_CALENDAR))
        assertQuery("calendar", "not-granted")
    }

    private fun awaitRecoveryAction() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("permissionRecoveryOpenSettings").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("permissionRecoveryOpenSettings").assertIsDisplayed()
    }

    private fun prepareFixture(permission: String) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("runtimePermissionFixture") == "true")
        assertEquals(false, granted(permission))
    }

    private fun assertRuntimeRequestOnly(previous: Int) {
        assertEquals(listOf("android.content.pm.action.REQUEST_PERMISSIONS"), launches.drop(previous).map { it.action })
    }

    private fun granted(permission: String) = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun assertQuery(
        permission: String,
        expected: String,
        foreground: String = app.packageName,
    ) {
        val previous = launches.size
        assertEquals(expected, tool("device_permission_status", permission))
        instrumentation.waitForIdleSync()
        assertEquals("Status query launched an Activity for $permission", previous, launches.size)
        awaitPackage(foreground)
    }

    private fun tool(
        name: String,
        permission: String,
    ): String {
        val pipeline = app.appContainer.toolPipeline
        val descriptor = requireNotNull(pipeline.resolveLatest(name))
        val call =
            ExecutableToolCall(
                "permission-test-${System.nanoTime()}",
                name,
                "1",
                buildJsonObject { put("permission", permission) },
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(30),
                object : CancelSignal {
                    override fun isCancelled() = false
                },
            )
        val result = pipeline.registry.executor(descriptor.name, descriptor.version).execute(call)
        val output =
            when (result) {
                is ToolExecutorResult.Completed -> result.output
                is ToolExecutorResult.FailedWithOutput -> result.output
                else -> error("$name($permission) returned $result")
            }
        return output.jsonObject
            .getValue("status")
            .jsonPrimitive.content
    }

    private fun clickPermissionButton(vararg ids: String) {
        ui.serviceInfo = ui.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS }
        val namespaces = listOf("com.google.android.permissioncontroller", "com.android.permissioncontroller")
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val root = ui.rootInActiveWindow
            val owner = root?.packageName?.toString()
            if (root != null && owner in namespaces) {
                val buttons =
                    namespaces.flatMap { namespace ->
                        ids.flatMap { id -> root.findAccessibilityNodeInfosByViewId("$namespace:id/$id") }
                    }
                if (buttons.any { it.performAction(AccessibilityNodeInfo.ACTION_CLICK) }) return
            }
            SystemClock.sleep(50)
        }
        val foreground = ui.rootInActiveWindow?.packageName
        error("Android permission buttons ${ids.toList()} did not appear, foreground=$foreground")
    }

    private fun awaitHelix() {
        awaitPackage(app.packageName)
        compose.waitForIdle()
    }

    private fun awaitPackage(expected: String) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (ui.rootInActiveWindow?.packageName?.toString() == expected) return
            SystemClock.sleep(50)
        }
        assertEquals(expected, ui.rootInActiveWindow?.packageName?.toString())
    }
}
