package com.hilex.extensions.mobileuse.tools

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.extensions.mobileuse.automation.AutomationActionResult
import com.hilex.extensions.mobileuse.automation.AutomationGlobalAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeActionRequest
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotResult
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotStatus
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AutomationTerminationTest {
    private val port = ObservationPort()
    private val tools = AutomationTools(port)

    @Test fun boundSnapshotOnlyRefreshesObservationAndClickRequiresEffectAdmission() {
        val snapshot = testScreen(port).executor(AutomationDeviceTools.SCREEN)
        val click = tools.executor(AutomationTools.CLICK)
        val snapshotCall =
            call(
                AutomationDeviceTools.SCREEN,
                Instant.now().plusSeconds(5),
            ).copy(args = buildJsonObject {})
        assertTrue(requireNotNull(snapshot.deadlineEffects).uncertainDetail != null)
        assertTrue(
            snapshot.execute(snapshotCall.copy(beginDeadlineEffect = { error("read crossed effect fence") }))
                is ToolExecutorResult.Completed,
        )
        val policy = requireNotNull(click.deadlineEffects)
        assertTrue(requireNotNull(policy.uncertainDetail).startsWith("MOBILE_USE_TIMEOUT_UNCERTAIN:"))
        val stop = ToolExecutorResult.TimedOutWithEffectTruth(policy.noEffectDetail, true, false)
        // Classification is bound to the executor, never to call.toolName or its arguments.
        assertEquals(
            stop,
            click.execute(snapshotCall.copy(args = refArgs(snapshotCall), beginDeadlineEffect = { stop })),
        )
        assertEquals(1, port.snapshots)
    }

    @Test fun clickEntersUncertainStageBeforeCallingNodeAction() {
        var admitted = false
        var dispatched = false
        val binding =
            object : AutomationToolPort by port {
                override fun forCall(call: ExecutableToolCall) = this

                override fun nodeAction(request: AutomationNodeActionRequest): AutomationActionResult {
                    assertTrue(admitted)
                    dispatched = true
                    return AutomationActionResult(
                        com.hilex.extensions.mobileuse.automation.AutomationActionStatus.SUCCEEDED,
                    )
                }
            }
        val executor = AutomationTools(binding).executor(AutomationTools.CLICK)
        val click =
            call(AutomationTools.CLICK, Instant.now().plusSeconds(5)).copy(
                args = refArgs(call(AutomationTools.CLICK, Instant.now().plusSeconds(5))),
                beginDeadlineEffect = {
                    admitted = true
                    null
                },
            )
        assertTrue(executor.execute(click) is ToolExecutorResult.Completed)
        assertTrue(dispatched)
        assertTrue(
            requireNotNull(executor.deadlineEffects?.uncertainDetail).startsWith("MOBILE_USE_TIMEOUT_UNCERTAIN:"),
        )
    }

    @Test fun cancellationBeforeEntryDoesNotBindOrOperateAnySemanticTool() {
        for (descriptor in tools.descriptors()) {
            val result =
                execute(descriptor.name.value, cancelled = { true }) as ToolExecutorResult.CancelledWithEffectTruth
            assertTrue(result.sideEffectFree)
            assertFalse(result.requiresReview)
            assertEquals("AUTOMATION_CANCELLED_BEFORE_DISPATCH", result.detail)
        }
        assertEquals(0, port.bindings)
        assertEquals(0, port.snapshots)
    }

    @Test fun expiredCallNeverBindsOrOperatesAnySemanticTool() {
        for (descriptor in tools.descriptors()) {
            val result = execute(descriptor.name.value, Instant.EPOCH) as ToolExecutorResult.TimedOutWithEffectTruth
            assertTrue(result.sideEffectFree)
            assertFalse(result.requiresReview)
            val pure =
                descriptor.name.value in setOf(AutomationTools.FIND, AutomationTools.WAIT)
            val prefix = if (pure) "MOBILE_USE_TIMEOUT_READ_ONLY:" else "MOBILE_USE_TIMEOUT_BEFORE_DISPATCH:"
            assertTrue(result.detail.startsWith(prefix))
            if (descriptor.name.value == AutomationTools.WAIT) {
                val audit = requireNotNull(result.auditDetail)
                assertEquals("DEADLINE_BEFORE_DISPATCH", audit.getValue("cancelSource").jsonPrimitive.content)
                assertEquals(0L, audit.getValue("pollCount").jsonPrimitive.long)
            }
        }
        assertEquals(0, port.bindings)
        assertEquals(0, port.snapshots)
    }

    @Test fun waitRecordsObservedSignalWithoutSelectorOrInferredOrigin() {
        val result =
            execute(AutomationTools.WAIT, cancelled = { port.snapshots > 0 }) as
                ToolExecutorResult.CancelledWithEffectTruth
        assertWaitFact(result, "CANCEL_SIGNAL")
    }

    @Test fun interruptedWaitIsNotASignalOrUserStop() {
        Thread.currentThread().interrupt()
        try {
            val result = execute(AutomationTools.WAIT) as ToolExecutorResult.CancelledWithEffectTruth
            assertTrue(Thread.currentThread().isInterrupted)
            assertWaitFact(result, "THREAD_INTERRUPTED")
        } finally {
            Thread.interrupted()
        }
    }

    private fun assertWaitFact(
        result: ToolExecutorResult.CancelledWithEffectTruth,
        source: String,
    ) {
        val detail = requireNotNull(result.auditDetail)
        assertEquals(setOf("cancelSource", "observedAtEpochMillis", "pollCount"), detail.keys)
        assertEquals(source, detail.getValue("cancelSource").jsonPrimitive.content)
        assertEquals(1L, detail.getValue("pollCount").jsonPrimitive.long)
        assertTrue(detail.getValue("observedAtEpochMillis").jsonPrimitive.long > 0L)
    }

    @Test fun cancellationDuringClickMatchObservationDoesNotClaimAnUnknownClick() {
        val result =
            execute(AutomationTools.CLICK, cancelled = { port.snapshots > 0 }) as
                ToolExecutorResult.CancelledWithEffectTruth
        assertTrue(result.sideEffectFree)
        assertFalse(result.requiresReview)
        assertEquals("AUTOMATION_CANCELLED_BEFORE_DISPATCH", result.detail)
        assertEquals(1, port.snapshots)
    }

    @Test fun deadlineBeforeClickMatchObservationIsConfirmedWithoutAnAction() {
        val result =
            execute(AutomationTools.CLICK, Instant.EPOCH) as ToolExecutorResult.TimedOutWithEffectTruth
        assertTrue(result.sideEffectFree)
        assertFalse(result.requiresReview)
        assertEquals(0, port.snapshots)
    }

    private fun execute(
        name: String,
        deadline: Instant = Instant.now().plusSeconds(10),
        cancelled: (() -> Boolean)? = null,
    ): ToolExecutorResult =
        tools.executor(name).execute(
            call(name, deadline).copy(
                cancel =
                    cancelled?.let { signal ->
                        object : CancelSignal {
                            override fun isCancelled() = signal()
                        }
                    } ?: NoCancellation,
            ),
        )

    private fun call(
        name: String,
        deadline: Instant,
    ) = ExecutableToolCall(
        "original-call",
        name,
        "1",
        buildJsonObject {
            if (name == AutomationTools.CLICK) {
                put("target", buildJsonObject { put("selector", buildJsonObject { put("text", "Continue") }) })
                put("timeoutMs", 1_000)
            } else {
                put("condition", "present")
                put("selector", buildJsonObject { put("text", "Continue") })
                put("timeoutMs", 1_000)
            }
        },
        ExecutionTargetType.LOCAL_ANDROID,
        deadline,
        NoCancellation,
    )

    private class ObservationPort : AutomationToolPort {
        var bindings = 0
        var snapshots = 0

        override fun forCall(call: ExecutableToolCall): AutomationToolPort {
            bindings++
            return this
        }

        override fun snapshot(): AutomationSnapshotResult {
            snapshots++
            return AutomationSnapshotResult(AutomationSnapshotStatus.UNSUPPORTED_UI)
        }

        override fun nodeAction(request: AutomationNodeActionRequest): AutomationActionResult =
            error("No node action may run after cancellation or timeout")

        override fun globalAction(action: AutomationGlobalAction): AutomationActionResult =
            error("No global action may run after cancellation or timeout")
    }
}
