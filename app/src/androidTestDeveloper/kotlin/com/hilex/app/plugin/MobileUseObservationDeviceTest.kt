package com.hilex.app.plugin

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.extensions.mobileuse.automation.AutomationActionResult
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationGlobalAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeActionRequest
import com.hilex.extensions.mobileuse.automation.AutomationNodeBounds
import com.hilex.extensions.mobileuse.automation.AutomationSnapshot
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotNode
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotResult
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotStatus
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.extensions.mobileuse.tools.AutomationTools
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.time.Instant

/** Synthetic tool-boundary checks in the packaged Android runtime; no OS grants or external UI actions. */
class MobileUseObservationDeviceTest {
    @Test fun changingAndPartialPagesReturnFreshUnsettledState() {
        for (partial in listOf(false, true)) {
            val port = SyntheticObservationPort(partial)
            val output = execute(port).output.jsonObject
            assertEquals("DISPATCHED", output.getValue("status").jsonPrimitive.content)
            assertEquals("UNVERIFIED", output.getValue("effectStatus").jsonPrimitive.content)
            assertEquals("UNSETTLED", output.getValue("observationStatus").jsonPrimitive.content)
            val observation = output.getValue("observation").jsonObject
            val node =
                observation
                    .getValue("nodes")
                    .jsonArray
                    .single()
                    .jsonObject
            assertEquals("fresh-${port.reads}", node.getValue("token").jsonPrimitive.content)
            assertEquals(partial.toString(), observation.getValue("truncated").jsonPrimitive.content)
            assertEquals(1, port.actions)
        }
    }

    @Test fun cancellationAfterDispatchDoesNotPublishLateStateOrReplay() {
        val port = SyntheticObservationPort(false)
        port.cancelAfterDispatch = true
        val output = execute(port).output.jsonObject
        assertEquals("DISPATCHED", output.getValue("status").jsonPrimitive.content)
        assertEquals("SKIPPED_CANCELLED", output.getValue("observationStatus").jsonPrimitive.content)
        assertFalse(output.containsKey("observation"))
        assertEquals(1, port.actions)
        assertEquals(0, port.reads)
    }

    @Test fun packageWaitReportsVisibleWindowWithoutClaimingControlReadiness() {
        val port = SyntheticObservationPort(false, transition = true)
        val output = execute(port, AutomationTools.WAIT, """{"packageName":"synthetic.fixture"}""").output.jsonObject
        val schema = AutomationTools(port).descriptors().single { it.name.value == AutomationTools.WAIT }.outputSchema
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schema, output))
        assertEquals("FOUND", output.getValue("waitStatus").jsonPrimitive.content)
        assertEquals("synthetic.fixture", output.getValue("targetPackage").jsonPrimitive.content)
        assertEquals(0, output.getValue("nodes").jsonArray.size)
        assertFalse(output.containsKey("matchCount"))
        val observed = output.getValue("observation").jsonObject
        assertEquals("synthetic.fixture", observed.getValue("packageName").jsonPrimitive.content)
        val control =
            observed
                .getValue("nodes")
                .jsonArray
                .single()
                .jsonObject
        assertEquals("fresh-2", control.getValue("token").jsonPrimitive.content)
        assertFalse(output.containsKey("suggestedClickToken"))
        assertEquals(2, port.reads)
        assertEquals(0, port.actions)
    }

    private fun execute(
        port: SyntheticObservationPort,
        tool: String = AutomationTools.SCROLL,
        args: String = """{"token":"original","direction":"forward"}""",
    ): ToolExecutorResult.Completed {
        val call =
            ExecutableToolCall(
                "synthetic-observation",
                tool,
                "1",
                Json.parseToJsonElement(args).jsonObject,
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(30),
                object : CancelSignal {
                    override fun isCancelled() = port.cancelled
                },
            )
        return AutomationTools(port).executor(call.toolName).execute(call) as ToolExecutorResult.Completed
    }
}

private class SyntheticObservationPort(
    private val partial: Boolean,
    private val transition: Boolean = false,
) : AutomationToolPort {
    var reads = 0
    var actions = 0
    var cancelled = false
    var cancelAfterDispatch = false

    override fun snapshot(): AutomationSnapshotResult {
        reads++
        if (transition && reads == 1) return AutomationSnapshotResult(AutomationSnapshotStatus.TARGET_UNAVAILABLE)
        return AutomationSnapshotResult(
            AutomationSnapshotStatus.SUCCESS,
            AutomationSnapshot(
                "synthetic.fixture",
                1,
                reads.toLong(),
                Instant.now(),
                listOf(
                    AutomationSnapshotNode(
                        "fresh-$reads",
                        null,
                        0,
                        "ScrollView",
                        "Loading $reads",
                        null,
                        "list",
                        AutomationNodeBounds(0, 0, 100, 100),
                        false,
                        false,
                        false,
                        true,
                        true,
                    ),
                ),
                partial,
            ),
        )
    }

    override fun nodeAction(request: AutomationNodeActionRequest): AutomationActionResult {
        actions++
        cancelled = cancelAfterDispatch
        return AutomationActionResult(AutomationActionStatus.SUCCEEDED)
    }

    override fun globalAction(action: AutomationGlobalAction): AutomationActionResult =
        error("Unexpected global action")
}
