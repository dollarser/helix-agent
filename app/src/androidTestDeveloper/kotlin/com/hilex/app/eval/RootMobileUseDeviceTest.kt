package com.hilex.app.eval

import android.content.ComponentName
import android.content.Intent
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

/** Registered plugin + Dispatcher, optionally recording Root/Shizuku short presses on our fixture. */
@Suppress("TooManyFunctions") // One device fixture shares observation/dispatch helpers across both privileged backends.
class RootMobileUseDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val container get() = app.appContainer
    private val center get() = AutomationPermissionCenter(app)
    private val target get() = "${app.packageName}.test"
    private val session = "root-mobile-${System.nanoTime()}"
    private val turn = "$session-turn"

    @Test
    @Suppress("LongMethod") // Keep setup, verification and restoration in one bounded device lifecycle.
    fun autoUsesGrantedRootThenAccessibilityAfterExplicitLoss() {
        val option = InstrumentationRegistry.getArguments().getString("helixRootMobileUse")
        assumeTrue(option != null)
        require(option == "true")
        val touchBackend = InstrumentationRegistry.getArguments().getString("helixTouchBackend")
        require(touchBackend == null || touchBackend in setOf("root", "shizuku"))
        val rootMode = touchBackend != "shizuku"
        app.startActivity(Intent(app, com.hilex.app.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        println("ROOT_WAITING_ACCESSIBILITY_REBIND")
        await { center.serviceState() == AutomationServiceState.CONNECTED }

        val now = System.currentTimeMillis()
        container.storage.sessions.create(session, "Root Mobile Use fixture", null, null, now)
        container.storage.turns.start(turn, session, now)
        val globals = MobileUseGlobalScopeFixture(app)
        val plugin = container.pluginService.list().single { it.native?.pluginId == "mobile-use" }
        require(plugin.enabled)
        container.pluginService.catalog.select(session, plugin.id, true)
        try {
            check(container.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
            com.hilex.app.eval
                .selectMobileUseForTest(session, emptySet(), wholePhone = true)
            app.startActivity(
                Intent(app, com.hilex.app.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            await { snapshot()?.packageName == app.packageName }
            if (rootMode) {
                DeviceAccess.requestRootFromUser("mobile-use")
                await { DeviceAccess.root("mobile-use")?.cachedAppGrant == true }
                DeviceAccess.connectRoot("mobile-use")
                await { DeviceAccess.root("mobile-use")?.connectedBinder() != null }
            }
            app.startActivity(
                Intent()
                    .setComponent(ComponentName(target, AutomationEvaluationActivity::class.java.name))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    .putExtra("recordClicks", true)
                    .putExtra("recordTouches", touchBackend != null),
            )
            await { snapshot()?.packageName == target }
            if (rootMode) assertTrue(DeviceAccess.root("mobile-use")?.connectedBinder() != null)
            permission(SessionPermissionMode.READ_ONLY)
            assertTrue(dispatch("readonly") is ToolDispatchOutcome.Denied)
            permission(SessionPermissionMode.FULL_ACCESS)
            rejectStaleAndOutsideScopes(globals)
            awaitStableFixture()
            val missing = dispatch("missing", text = "HELIX_ABSENT") as ToolDispatchOutcome.ExecutionFailed
            assertEquals("TARGET_NOT_FOUND", missing.detail)
            assertTrue(missing.sideEffectFree)
            if (touchBackend != null) {
                verifyShortPresses(touchBackend)
                return
            }
            val root = dispatch("root")
            assertTrue("$root", root is ToolDispatchOutcome.Succeeded)
            assertTrue("$root", root.toString().contains("\"backend\":\"root\""))
            awaitClicks(1)
            assertEquals(
                "SUCCESS",
                dispatchLog("$session-root").single { it.terminal }.code,
            )
            verifyLossAndFreshFallback()
            println("ROOT_MOBILE_USE_PASSED=root->accessibility;clicks=2;root=$root")
        } finally {
            globals.close()
            DeviceAccess.disconnectRoot("mobile-use")
            com.hilex.app.eval
                .deselectMobileUseForTest(session)
            container.storage.deleteSessionPermanently(session)
        }
    }

    private fun verifyShortPresses(backend: String) {
        val cancelled =
            request("cancelled").copy(
                cancel =
                    object : com.hilex.core.model.CancelSignal {
                        override fun isCancelled() = true
                    },
            )
        assertEquals(ToolDispatchOutcome.Cancelled, container.toolPipeline.dispatcher.dispatch(cancelled))
        for (count in 1..3) {
            awaitStableFixture()
            var targetText: String? = null
            await {
                targetText = snapshot()?.nodes?.singleOrNull { it.viewId == "android:id/button1" }?.text
                targetText != null
            }
            val outcome = dispatch("press-$count", requireNotNull(targetText))
            assertTrue("$outcome", outcome is ToolDispatchOutcome.Succeeded)
            assertTrue("$outcome", outcome.toString().contains("\"backend\":\"$backend\""))
            awaitClicks(count)
            var touch: String? = null
            await {
                touch =
                    snapshot()?.nodes?.mapNotNull { it.text }?.singleOrNull { it.startsWith("TOUCH:$count:$count:") }
                touch != null
            }
            val fields = requireNotNull(touch).split(':')
            assertEquals(count, fields[1].toInt())
            assertEquals(count, fields[2].toInt())
            // The request is 60..120 ms; event processing can extend it on a loaded emulator.
            assertTrue("Unexpected measured duration: $touch", fields[3].toLong() in 60L..250L)
            assertEquals("true", fields[4])
            assertEquals(
                "SUCCESS",
                dispatchLog("$session-press-$count").single { it.terminal }.code,
            )
            reportTouch("TOUCH_PRESS_RESULT=$backend;$touch;clicks=$count")
        }
        SystemClock.sleep(300)
        awaitClicks(3)
        reportTouch(
            "TOUCH_PRESS_PASSED=$backend;clicks=3;pre-cancelled=refused;readonly=denied;stale=refused;outside=refused",
        )
    }

    private fun reportTouch(message: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(
            2,
            android.os.Bundle().apply { putString("stream", "$message\n") },
        )
    }

    private fun awaitStableFixture() =
        await {
            val before = snapshot()
            SystemClock.sleep(300)
            val after = snapshot()
            before?.packageName == target && after?.packageName == target && before.generation == after.generation
        }

    private fun verifyLossAndFreshFallback() {
        val oldBinder = requireNotNull(DeviceAccess.root("mobile-use")?.connectedBinder())
        DeviceAccess.disconnectRoot("mobile-use")
        await { DeviceAccess.root("mobile-use")?.connectedBinder() == null }
        await { !oldBinder.pingBinder() }
        val refused =
            com.hilex.extensions.mobileuse.automation.backend
                .RootAutomationBackend {
                    DeviceAccess.root("mobile-use")
                }.click(
                    com.hilex.extensions.mobileuse.automation.AutomationPrivilegedSelector(
                        target,
                        "android:id/button1",
                        "Fixture click",
                    ),
                    { _, _, _ -> true },
                    {
                        true
                    },
                )
        assertEquals(com.hilex.extensions.mobileuse.automation.AutomationActionStatus.ROOT_UNAVAILABLE, refused.status)
        await {
            val before = snapshot()
            SystemClock.sleep(300)
            val after = snapshot()
            before?.packageName == target && after?.packageName == target && before.generation == after.generation
        }
        val fallback = dispatch("fallback")
        assertTrue("$fallback", fallback is ToolDispatchOutcome.Succeeded)
        assertTrue("$fallback", fallback.toString().contains("\"backend\":\"accessibility\""))
        awaitClicks(2)
    }

    private fun rejectStaleAndOutsideScopes(globals: MobileUseGlobalScopeFixture) {
        val old = request("stale")
        globals.configure(setOf(app.packageName), false)
        com.hilex.app.eval
            .selectMobileUseForTest(session, setOf(app.packageName), wholePhone = false)
        assertTrue(container.toolPipeline.dispatcher.dispatch(old) !is ToolDispatchOutcome.Succeeded)
        val outside = dispatch("outside") as ToolDispatchOutcome.ExecutionFailed
        assertEquals("TARGET_NOT_ALLOWLISTED", outside.detail)
        globals.configure(emptySet(), true)
        com.hilex.app.eval
            .selectMobileUseForTest(session, emptySet(), wholePhone = true)
    }

    private fun permission(mode: SessionPermissionMode) {
        container.sessionPermissionEdit.saveSessionConfig(
            session,
            SessionPermissionConfig.of(mode),
            System.currentTimeMillis(),
        )
    }

    private fun dispatch(
        id: String,
        text: String = "Fixture click",
    ) = container.toolPipeline.dispatcher.dispatch(request(id, text))

    private fun request(
        id: String,
        text: String = "Fixture click",
    ) = ToolDispatchRequest(
        toolCallId = "$session-$id",
        turnId = turn,
        sessionId = session,
        toolName = ToolName("mobile_click"),
        toolVersion = requireNotNull(container.toolPipeline.resolveLatest("mobile_click")).version,
        args =
            buildJsonObject {
                put(
                    "target",
                    buildJsonObject {
                        put(
                            "selector",
                            buildJsonObject {
                                put("package", target)
                                put("resourceId", "android:id/button1")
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

    private fun callForObservation() =
        com.hilex.tools.framework.ExecutableToolCall(
            "observe",
            "mobile_screen",
            "1",
            buildJsonObject {},
            ExecutionTargetType.LOCAL_ANDROID,
            java.time.Instant
                .now()
                .plusSeconds(30),
            com.hilex.core.model.NoCancellation,
            sessionId = session,
            authorizationScopeRef = center.conversationGrant(session)?.scope?.toScopeRef(),
        )

    private fun awaitClicks(count: Int) =
        await {
            snapshot()?.nodes?.any { it.contentDescription == "fixture-click-count:$count" } == true
        }

    private fun snapshot() =
        com.hilex.extensions.mobileuse.automation
            .PermissionCenterAutomationToolPort(center)
            .forCall(callForObservation())
            .snapshot()
            .snapshot

    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        throw AssertionError("Condition timed out")
    }
}
