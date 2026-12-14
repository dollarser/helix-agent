package com.hilex.extensions.mobileuse

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.extensions.mobileuse.automation.AutomationPoint
import com.hilex.extensions.mobileuse.automation.AutomationRuntimePresentation
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MobileUsePresentedExecutorTest {
    private val call =
        ExecutableToolCall(
            "call",
            "mobile_screen",
            "1",
            JsonObject(emptyMap()),
            ExecutionTargetType.LOCAL_ANDROID,
            Instant.now().plusSeconds(10),
            NoCancellation,
            "chat",
            "turn",
        )
    private val surface = Surface()
    private val resource =
        com.hilex.extensions.plugin.NativeResource<AutomationRuntimePresentation>(
            surface,
        ) { it.close() }
    private val completed = ToolExecutorResult.Completed(JsonObject(emptyMap()))
    private var calls = 0
    private var authorized = true
    private val delegate =
        object : ToolExecutor {
            override val deadlineEffects = AutomationTermination.mutation

            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                assertTrue(surface.hidden)
                calls++
                surface.allowed = false
                assertTrue(call.cancel.isCancelled())
                return completed
            }
        }
    private val executor =
        MobileUsePresentedExecutor(
            delegate,
            { resource.borrow() },
        ) { if (authorized) null else "MOBILE_USE_AUTHORIZATION_UNAVAILABLE" }

    @Test fun everyBackendHidesBeforeExecutionAndForwardsTakeoverWithoutChangingIdentity() {
        assertSame(delegate.deadlineEffects, executor.deadlineEffects)
        assertEquals(completed, executor.execute(call))
        assertEquals(call, surface.bound)
        assertFalse(surface.hidden)
        assertEquals(1, calls)
    }

    @Test fun onlyBarePointPressesUseInputWindowClearance() {
        val args = Json.parseToJsonElement("""{"target":{"point":{"x":13,"y":24}}}""") as JsonObject
        val point = AutomationPoint(13f, 24f)
        for (name in listOf("mobile_click", "mobile_long_press")) {
            assertEquals(point, call.copy(toolName = name, args = args).overlayPressPoint())
            assertNull(call.copy(toolName = name).overlayPressPoint())
        }
        assertNull(call.copy(args = args).overlayPressPoint())
    }

    @Test fun missingGrantNeverBindsOrExecutes() {
        authorized = false
        val failure = executor.execute(call) as ToolExecutorResult.Failed
        assertTrue(failure.sideEffectFree)
        assertEquals("MOBILE_USE_AUTHORIZATION_UNAVAILABLE", failure.detail)
        assertNull(surface.bound)
        assertEquals(0, calls)
    }

    @Test fun takeoverAfterHideRefusesAndReleasesWindow() {
        surface.afterHide = { surface.allowed = false }
        assertCleanCancellation(executor.execute(call))
        assertFalse(surface.hidden)
        assertEquals(0, calls)
    }

    @Test fun waitDoesNotAttributeADisallowedPresentationToAUserStop() {
        surface.afterHide = { surface.allowed = false }
        assertWaitSource("PRESENTATION_EXECUTION_NOT_ALLOWED")
    }

    @Test fun waitIdentifiesRetiredLeaseWithoutGuessingWhyItClosed() {
        surface.afterHide = { resource.close() }
        assertWaitSource("PRESENTATION_LEASE_RETIRED")
    }

    private fun assertWaitSource(source: String) {
        val result =
            executor.execute(
                call.copy(toolName = "mobile_wait"),
            ) as ToolExecutorResult.CancelledWithEffectTruth
        assertEquals(source, requireNotNull(result.auditDetail).getValue("cancelSource").jsonPrimitive.content)
        assertEquals(0, calls)
    }

    @Test fun backendFailureNeverBindsAndIsNotReportedAsTaskStopped() {
        val unavailable =
            MobileUsePresentedExecutor(delegate, { resource.borrow() }) { "MOBILE_USE_BACKEND_UNAVAILABLE" }
        assertEquals("MOBILE_USE_BACKEND_UNAVAILABLE", (unavailable.execute(call) as ToolExecutorResult.Failed).detail)
        assertNull(surface.bound)
        assertEquals(0, calls)
    }

    @Test fun hideFailureOrRevocationNeverExecutes() {
        surface.canHide = false
        assertTrue((executor.execute(call) as ToolExecutorResult.Failed).sideEffectFree)
        surface.canHide = true
        surface.afterHide = { authorized = false }
        assertTrue((executor.execute(call) as ToolExecutorResult.Failed).sideEffectFree)
        assertFalse(surface.hidden)
        assertEquals(0, calls)
    }

    @Test fun delegateFailureReleasesSuppressionWithoutInventingSuccess() {
        val failing =
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult = error("failure")
            }
        assertThrows(IllegalStateException::class.java) {
            MobileUsePresentedExecutor(failing, { resource.borrow() }) { null }.execute(call)
        }
        assertFalse(surface.hidden)
    }

    @Test fun registeredObservationsKeepControlsAndPreserveTakeoverCancellation() {
        for (name in listOf("mobile_screen", "mobile_find", "mobile_wait", "mobile_apps")) {
            assertTrue(retainsMobileUseOverlay(name, call.args))
        }
        assertFalse(
            retainsMobileUseOverlay(
                "mobile_screen",
                kotlinx.serialization.json.buildJsonObject {
                    put("view", kotlinx.serialization.json.JsonPrimitive("image"))
                },
            ),
        )
        for (name in listOf(
            "mobile_capture_series",
            "mobile_gesture",
            "mobile_swipe",
            "mobile_click",
            "mobile_set_text",
            "mobile_type",
            "mobile_launch",
            "future.read",
        )) {
            assertFalse(retainsMobileUseOverlay(name, call.args))
        }
        val observing =
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    assertFalse(surface.hidden)
                    assertEquals("chat", call.sessionId)
                    assertEquals("turn", call.turnId)
                    surface.allowed = false
                    assertTrue(call.cancel.isCancelled())
                    calls++
                    return completed
                }
            }
        assertEquals(
            completed,
            MobileUsePresentedExecutor(observing, { resource.borrow() }, { true }) { null }.execute(call),
        )
        assertEquals(1, calls)
    }

    @Test fun retainedObservationsStillRejectRevocationAndPreCancellation() {
        val observing =
            MobileUsePresentedExecutor(
                delegate,
                { resource.borrow() },
                { true },
            ) { if (authorized) null else "REVOKED" }
        authorized = false
        assertEquals("REVOKED", (observing.execute(call) as ToolExecutorResult.Failed).detail)
        authorized = true
        surface.allowed = false
        assertTrue(observing.execute(call) is ToolExecutorResult.Failed)
        surface.allowed = true
        val cancelled =
            call.copy(
                cancel =
                    object : com.hilex.core.model.CancelSignal {
                        override fun isCancelled() = true
                    },
            )
        assertCleanCancellation(observing.execute(cancelled))
        assertEquals(0, calls)
    }

    @Test fun cancelledOrExpiredDuringHideNeverLooksLikeOverlayFailure() {
        var cancelled = false
        val cancellable =
            call.copy(
                cancel =
                    object : com.hilex.core.model.CancelSignal {
                        override fun isCancelled() = cancelled
                    },
            )
        surface.afterHide = { cancelled = true }
        assertCleanCancellation(executor.execute(cancellable))
        assertFalse(surface.hidden)
        assertEquals(0, calls)
        cancelled = false
        surface.afterHide = { Thread.sleep(30) }
        val timeout =
            executor.execute(
                call.copy(
                    args = JsonObject(mapOf("view" to kotlinx.serialization.json.JsonPrimitive("image"))),
                    deadline = Instant.now().plusMillis(10),
                ),
            ) as
                ToolExecutorResult.TimedOutWithEffectTruth
        assertTrue(timeout.sideEffectFree)
        assertFalse(timeout.requiresReview)
        assertTrue(timeout.detail.startsWith("MOBILE_USE_TIMEOUT_BEFORE_DISPATCH:"))
        val pure =
            object : ToolExecutor by delegate {
                override val deadlineEffects = AutomationTermination.readOnly
            }
        val presented = MobileUsePresentedExecutor(pure, { resource.borrow() }) { null }
        val expired =
            presented.execute(
                call.copy(deadline = Instant.EPOCH),
            ) as ToolExecutorResult.TimedOutWithEffectTruth
        assertTrue(expired.detail.startsWith("MOBILE_USE_TIMEOUT_READ_ONLY:"))
        assertFalse(surface.hidden)
        assertEquals(0, calls)
    }

    @Test fun removalFailureReportsNoDispatchAndRefusesUnchangedRetry() {
        surface.canHide = false
        val result = executor.execute(call) as ToolExecutorResult.Failed
        assertTrue(result.sideEffectFree)
        assertTrue(result.detail.startsWith("OVERLAY_HIDE_NOT_CONFIRMED:"))
        assertTrue(result.detail.contains("No action was dispatched"))
        assertTrue(result.detail.contains("do not repeat unchanged requests"))
        assertEquals(0, calls)
    }

    @Test fun cancellationAfterDelegateEntryPreservesUnknownEffects() {
        val unknown =
            object : ToolExecutor {
                override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                    calls++
                    surface.allowed = false
                    return ToolExecutorResult.Cancelled
                }
            }
        assertEquals(
            ToolExecutorResult.Cancelled,
            MobileUsePresentedExecutor(unknown, { resource.borrow() }) { null }.execute(call),
        )
        assertEquals(1, calls)
        assertFalse(surface.hidden)
    }

    private fun assertCleanCancellation(result: ToolExecutorResult) {
        val cancelled = result as ToolExecutorResult.CancelledWithEffectTruth
        assertTrue(cancelled.sideEffectFree)
        assertFalse(cancelled.requiresReview)
        assertEquals("AUTOMATION_CANCELLED_BEFORE_DISPATCH", cancelled.detail)
    }

    private class Surface : AutomationRuntimePresentation {
        var bound: ExecutableToolCall? = null
        var hidden = false
        var allowed = true
        var canHide = true
        var afterHide: () -> Unit = {}

        override fun bind(call: ExecutableToolCall): Boolean {
            bound = call
            return allowed
        }

        override fun stopBoundTask(task: com.hilex.extensions.plugin.PluginTaskIdentity) {
            allowed = false
        }

        override fun executionAllowed() = allowed

        override fun ownsWindow(windowId: Int) = false

        override fun hideForOperation(call: ExecutableToolCall): AutoCloseable? {
            if (!canHide) return null
            hidden = true
            afterHide()
            return AutoCloseable { hidden = false }
        }

        override fun hide() = Unit

        override fun close() = Unit
    }
}
