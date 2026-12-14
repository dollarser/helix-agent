package com.hilex.extensions.mobileuse.automation

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.extensions.mobileuse.config.MobileUseTestConfiguration
import com.hilex.tools.framework.ExecutableToolCall
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AutomationPrivilegedNavigationTest {
    private val records = mutableMapOf<String, List<String>>()
    private val store = MobileUseTestConfiguration({ records[it].orEmpty() }, { k, v -> records[k] = v })
    private val grant = store.authorize("chat", setOf("com.example.app"), false)
    private val call =
        ExecutableToolCall(
            "call",
            "mobile_launch",
            "1",
            JsonObject(emptyMap()),
            ExecutionTargetType.LOCAL_ANDROID,
            Instant.now().plusSeconds(60),
            NoCancellation,
            "chat",
            "turn",
            authorizationScopeRef = grant.scope.toScopeRef(),
        )
    private var revoked = false
    private var invalidations = 0
    private val host = AutomationPrivilegedNavigation({ grant.takeUnless { revoked } }, { invalidations++ })
    private val backend = Backend()

    @Test fun launchChecksScopeBeforeDispatchAndDoesNotReplayAnUnknownResult() {
        assertEquals(
            AutomationActionStatus.TARGET_NOT_ALLOWLISTED,
            host.execute(call, backend, launchPackage = "com.other.app").status,
        )
        assertTrue(backend.calls.isEmpty())
        assertEquals(
            AutomationActionStatus.ACTION_OUTCOME_UNKNOWN,
            host.execute(call, backend, launchPackage = "com.example.app").status,
        )
        assertEquals(listOf(AutomationDeviceOperation.LAUNCH), backend.calls)
        assertEquals(2, invalidations)
    }

    @Test fun fallbackRequiresAnUndispatchedRouteRefusal() {
        val safe =
            setOf(
                AutomationActionStatus.BACKGROUND_DISPLAY_UNAVAILABLE,
                AutomationActionStatus.BACKGROUND_BACKEND_UNAVAILABLE,
                AutomationActionStatus.BACKGROUND_DISPLAY_STALE,
                AutomationActionStatus.BACKGROUND_ANDROID_UNSUPPORTED,
            )
        assertEquals(safe, AutomationActionStatus.entries.filter { it.permitsDefaultLaunch() }.toSet())
    }

    @Test fun replacementTurnOrExpiredGrantCannotUseADisplayFailureToLaunch() {
        val routed = AutomationActionResult(AutomationActionStatus.BACKGROUND_DISPLAY_STALE)
        var activeTurn = "replacement"
        var launches = 0

        fun fallback() =
            defaultLaunchAfterRouteRefusal(routed, true, { activeTurn == call.turnId && !revoked }) { allowed ->
                performPlatformAutomationAction(allowed) {
                    launches++
                    true
                }
            }
        assertEquals(AutomationActionStatus.NO_ACTIVE_SESSION, fallback().status)
        activeTurn = requireNotNull(call.turnId)
        revoked = true
        assertEquals(AutomationActionStatus.NO_ACTIVE_SESSION, fallback().status)
        assertEquals(0, launches)
        revoked = false
        assertEquals(AutomationActionStatus.SUCCEEDED, fallback().status)
        assertEquals(1, launches)
    }

    @Test fun revocationDuringReadPreventsNavigationAndReleasesPhysicalCapacity() {
        backend.after = { revoked = true }
        assertEquals(
            AutomationActionStatus.ACTION_NOT_DISPATCHED,
            host.execute(call, backend, globalAction = AutomationGlobalAction.BACK).status,
        )
        assertEquals(listOf(AutomationDeviceOperation.OBSERVE), backend.calls)
        revoked = false
        backend.after = {}
        host.execute(call, backend, globalAction = AutomationGlobalAction.HOME)
        assertEquals(AutomationDeviceOperation.GLOBAL_ACTION, backend.calls.last())
    }

    @Test fun restrictedScopeCannotOpenSystemPanelsAndBackendSelectionPrecedesEffects() {
        assertEquals(
            AutomationActionStatus.TARGET_NOT_ALLOWLISTED,
            host.execute(call, backend, globalAction = AutomationGlobalAction.NOTIFICATIONS).status,
        )
        assertTrue(backend.calls.isEmpty())
        val root = Backend()
        val shizuku = Backend()
        val selection = AutomationBackendSelection(root, shizuku)
        assertEquals(root, selection.select(AutomationDeviceOperation.LAUNCH))
        root.ready = false
        assertEquals(shizuku, selection.select(AutomationDeviceOperation.GLOBAL_ACTION))
        shizuku.ready = false
        assertNull(selection.select(AutomationDeviceOperation.LAUNCH))
    }

    private class Backend : AutomationPrivilegedBackend {
        var ready = true
        var after: () -> Unit = {}
        val calls = mutableListOf<AutomationDeviceOperation>()
        override val deviceOperations = AutomationDeviceOperation.entries.toSet()

        override fun state() = if (ready) AutomationBackendState.READY else AutomationBackendState.UNAVAILABLE

        override fun click(
            selector: AutomationPrivilegedSelector,
            allowed: (Int, Int, Int) -> Boolean,
            mayFinish: () -> Boolean,
        ): AutomationActionResult = error("No click fallback")

        override fun device(
            request: AutomationDeviceRequest,
            allowed: () -> Boolean,
        ): AutomationDeviceReply {
            assertTrue(allowed())
            calls += request.operation
            after()
            return AutomationDeviceReply(
                "READY",
                target =
                    AutomationDisplayTarget(
                        "com.example.app",
                        1,
                        0,
                        100,
                        100,
                        0,
                        AutomationNodeBounds(0, 0, 100, 100),
                    ),
                action = AutomationActionResult(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN),
            )
        }
    }
}
