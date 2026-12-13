package com.hilex.app.eval

import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.audit.dispatchLog
import com.hilex.core.model.AgentMode
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.ToolName
import com.hilex.core.policy.DataOrigin
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter
import com.hilex.extensions.mobileuse.automation.AutomationServiceState
import com.hilex.tools.deviceaccess.DeviceAccess
import com.hilex.tools.framework.ToolDispatchRequest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Owner-prepared update dialog; no UiAutomation connection competing with the shell dump. */
class ShizukuMobileUseDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val container get() = app.appContainer
    private val center get() = AutomationPermissionCenter(app)

    @Test
    @Suppress("LongMethod")
    fun productionDispatcherRejectsUnauthorizedCallsThenUpdatesWechat() {
        val enabled = InstrumentationRegistry.getArguments().getString("helixShizukuUpdate")
        assumeTrue(enabled != null)
        require(enabled == "true")
        val rootMode = InstrumentationRegistry.getArguments().getString("helixRootInstaller") == "true"
        val confirmText = InstrumentationRegistry.getArguments().getString("helixConfirmText") ?: "Update"
        require(confirmText in setOf("Install", "INSTALL", "Update", "UPDATE"))
        val installerPackage =
            InstrumentationRegistry.getArguments().getString("helixInstallerPackage")
                ?: "com.google.android.packageinstaller"
        require(installerPackage in setOf("com.google.android.packageinstaller", "com.android.packageinstaller"))
        println("SHIZUKU_WAITING_ACCESSIBILITY_REBIND")
        val connectedDeadline = SystemClock.elapsedRealtime() + 30_000
        while (center.serviceState() != AutomationServiceState.CONNECTED &&
            SystemClock.elapsedRealtime() < connectedDeadline
        ) {
            SystemClock.sleep(100)
        }
        assertEquals(AutomationServiceState.CONNECTED, center.serviceState())

        val session = "shizuku-fixture-${System.nanoTime()}"
        val turn = "$session-turn"
        val now = System.currentTimeMillis()
        val before = packageTime()
        container.storage.sessions.create(session, "Shizuku integration fixture", null, null, now)
        container.storage.turns.start(turn, session, now)
        val plugin = container.pluginService.list().single { it.native?.pluginId == "mobile-use" }
        require(plugin.enabled) { "Mobile Use must already be enabled" }
        container.pluginService.catalog.select(session, plugin.id, true)
        try {
            check(container.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
            if (rootMode) prepareRoot()
            com.hilex.app.eval
                .selectMobileUseForTest(session, emptySet(), wholePhone = true)
            if (rootMode) awaitStableInstaller(session, installerPackage)
            val descriptor = requireNotNull(container.toolPipeline.resolveLatest("mobile_click"))

            fun request(
                id: String,
                text: String = confirmText,
            ) = ToolDispatchRequest(
                toolCallId = "$session-$id",
                turnId = turn,
                sessionId = session,
                toolName = ToolName("mobile_click"),
                toolVersion = descriptor.version,
                args =
                    buildJsonObject {
                        put(
                            "target",
                            buildJsonObject {
                                put(
                                    "selector",
                                    buildJsonObject {
                                        put("package", installerPackage)
                                        put(
                                            "resourceId",
                                            if (rootMode) "$installerPackage:id/button1" else "android:id/button1",
                                        )
                                        put("text", text)
                                    },
                                )
                            },
                        )
                    },
                mode = AgentMode.ACT,
                profile = SafetyProfile.ADVANCED,
                executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                dataOrigin = DataOrigin.WORKSPACE,
                scope = requireNotNull(center.conversationGrant(session)).scope,
                uiToken = "chat:$turn",
            )
            container.sessionPermissionEdit.saveSessionConfig(
                session,
                SessionPermissionConfig.of(SessionPermissionMode.READ_ONLY),
                now,
            )
            val denied = container.toolPipeline.dispatcher.dispatch(request("readonly"))
            println("SHIZUKU_READ_ONLY=$denied")
            assertTrue(denied is ToolDispatchOutcome.Denied)
            assertEquals(before, packageTime())
            container.sessionPermissionEdit.saveSessionConfig(
                session,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                now + 1,
            )
            val oldScope = request("stale-grant")
            com.hilex.app.eval
                .selectMobileUseForTest(session, setOf(app.packageName), wholePhone = false)
            val stale = container.toolPipeline.dispatcher.dispatch(oldScope)
            println("SHIZUKU_STALE_SCOPE=$stale")
            assertTrue(stale !is ToolDispatchOutcome.Succeeded)
            val outside = container.toolPipeline.dispatcher.dispatch(request("outside-scope"))
            println("SHIZUKU_OUTSIDE_SCOPE=$outside")
            assertTrue(outside !is ToolDispatchOutcome.Succeeded)
            assertEquals(before, packageTime())
            com.hilex.app.eval
                .selectMobileUseForTest(session, emptySet(), wholePhone = true)
            val missing = container.toolPipeline.dispatcher.dispatch(request("missing", "HELIX_NO_SUCH_CONTROL"))
            println("SHIZUKU_MISSING_TARGET=$missing")
            assertTrue(missing is ToolDispatchOutcome.ExecutionFailed && missing.sideEffectFree)
            assertEquals("TARGET_NOT_FOUND", (missing as ToolDispatchOutcome.ExecutionFailed).detail)
            assertEquals(before, packageTime())
            val successRequest = request("update")
            val success = container.toolPipeline.dispatcher.dispatch(successRequest)
            println("SHIZUKU_PRODUCTION_CLICK=$success")
            assertTrue("$success", success is ToolDispatchOutcome.Succeeded)
            val expectedBackend = if (rootMode) "root" else "shizuku"
            assertTrue("$success", success.toString().contains("\"backend\":\"$expectedBackend\""))
            val deadline = SystemClock.elapsedRealtime() + 60_000
            while (packageTime() <= before && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(250)
            assertTrue("No new package update", packageTime() > before)
            val audit = dispatchLog(successRequest.toolCallId)
            assertEquals("SUCCESS", audit.single { it.terminal }.code)
            println("SHIZUKU_PRODUCTION_UPDATE=$before->${packageTime()};audit=${audit.map { it.event }}")
        } finally {
            if (rootMode) DeviceAccess.disconnectRoot("mobile-use")
            com.hilex.app.eval
                .deselectMobileUseForTest(session)
            container.storage.deleteSessionPermanently(session)
        }
    }

    private fun packageTime(): Long =
        try {
            app.packageManager.getPackageInfo("com.tencent.mm", 0).lastUpdateTime
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            0L
        }

    private fun prepareRoot() {
        DeviceAccess.requestRootFromUser("mobile-use")
        val deadline = SystemClock.elapsedRealtime() + 30_000
        while (DeviceAccess.root("mobile-use")?.connectedBinder() == null &&
            SystemClock.elapsedRealtime() < deadline
        ) {
            SystemClock.sleep(100)
        }
        checkNotNull(DeviceAccess.root("mobile-use")?.connectedBinder())
    }

    private fun awaitStableInstaller(
        session: String,
        installer: String,
    ) {
        val call =
            com.hilex.tools.framework.ExecutableToolCall(
                "observe-installer",
                "mobile_screen",
                "1",
                buildJsonObject { put("view", "summary") },
                ExecutionTargetType.LOCAL_ANDROID,
                java.time.Instant
                    .now()
                    .plusSeconds(30),
                com.hilex.core.model.NoCancellation,
                sessionId = session,
                authorizationScopeRef = center.conversationGrant(session)?.scope?.toScopeRef(),
            )
        val port =
            com.hilex.extensions.mobileuse.automation
                .PermissionCenterDevicePort(center)
                .forCall(call)
        val deadline = SystemClock.elapsedRealtime() + 25_000
        var previous: com.hilex.extensions.mobileuse.automation.AutomationDisplayTarget? = null
        var stable = 0
        while (stable < 6 && SystemClock.elapsedRealtime() < deadline) {
            val current = port.observe().frame?.target
            stable = if (current?.packageName == installer && current == previous) stable + 1 else 0
            previous = current
            SystemClock.sleep(500)
        }
        assertEquals("Installer must stabilize after root authorization", 6, stable)
    }
}
