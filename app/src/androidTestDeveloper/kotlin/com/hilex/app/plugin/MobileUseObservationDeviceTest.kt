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
            assertEquals("sent", output.getValue("dispatch").jsonPrimitive.content)
            assertEquals("unverified", output.getValue("effect").jsonPrimitive.content)
            assertEquals("UNSETTLED", output.getValue("observationStatus").jsonPrimitive.content)
            val observation = output.getValue("observation").jsonObject
            val node =
                observation
                    .getValue("nodes")
                    .jsonArray
                    .single()
                    .jsonObject
            assertEquals("Loading ${port.reads}", node.getValue("text").jsonPrimitive.content)
            assertFalse(
                node
                    .getValue("ref")
                    .jsonPrimitive.content
                    .isBlank(),
            )
            assertEquals(partial.toString(), observation.getValue("truncated").jsonPrimitive.content)
            assertEquals(1, port.actions)
        }
    }

    @Test fun cancellationAfterDispatchDoesNotPublishLateStateOrReplay() {
        val port = SyntheticObservationPort(false)
        port.cancelAfterDispatch = true
        val output = execute(port).output.jsonObject
        assertEquals("sent", output.getValue("dispatch").jsonPrimitive.content)
        assertEquals("SKIPPED_CANCELLED", output.getValue("observationStatus").jsonPrimitive.content)
        assertFalse(output.containsKey("observation"))
        assertEquals(1, port.actions)
        assertEquals(1, port.reads)
    }

    @Test fun packageWaitReportsVisibleWindowWithoutClaimingControlReadiness() {
        val port = SyntheticObservationPort(false, transition = true)
        val output =
            execute(
                port,
                AutomationTools.WAIT,
                """{"condition":"present","package":"synthetic.fixture"}""",
            ).output.jsonObject
        val schema = AutomationTools(port).descriptors().single { it.name.value == AutomationTools.WAIT }.outputSchema
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schema, output))
        assertEquals("FOUND", output.getValue("status").jsonPrimitive.content)
        assertEquals(
            "true",
            output
                .getValue("evidence")
                .jsonObject
                .getValue("windowVisible")
                .jsonPrimitive.content,
        )
        val observed = output.getValue("observation").jsonObject
        assertEquals("synthetic.fixture", observed.getValue("packageName").jsonPrimitive.content)
        val control =
            observed
                .getValue("nodes")
                .jsonArray
                .single()
                .jsonObject
        assertEquals("Loading 2", control.getValue("text").jsonPrimitive.content)
        assertFalse(
            control
                .getValue("ref")
                .jsonPrimitive.content
                .isBlank(),
        )
        assertFalse(output.containsKey("suggestedClickToken"))
        assertEquals(2, port.reads)
        assertEquals(0, port.actions)
    }

    @Test fun typingAtFocusDoesNotRequireASemanticReadOrSubmitAction() {
        val port = SyntheticObservationPort(false)
        val output = execute(port, AutomationTools.TYPE, """{"text":"fixture text"}""").output.jsonObject
        assertEquals("sent", output.getValue("dispatch").jsonPrimitive.content)
        assertEquals("unverified", output.getValue("effect").jsonPrimitive.content)
        assertEquals(listOf("fixture text"), port.typed)
        assertEquals(0, port.reads)
        assertEquals(0, port.actions)
    }

    private fun execute(
        port: SyntheticObservationPort,
        tool: String = AutomationTools.SET_TEXT,
        args: String = """{"target":{"selector":{"className":"EditText"}},"value":"updated","after":"snapshot"}""",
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
    val typed = mutableListOf<String>()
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
                        "EditText",
                        "Loading $reads",
                        null,
                        "list",
                        AutomationNodeBounds(0, 0, 100, 100),
                        clickable = false,
                        longClickable = false,
                        editable = true,
                        scrollable = false,
                        enabled = true,
                    ),
                ),
                actions > 0 && partial,
            ),
        )
    }

    override fun nodeAction(request: AutomationNodeActionRequest): AutomationActionResult {
        actions++
        cancelled = cancelAfterDispatch
        return AutomationActionResult(AutomationActionStatus.SUCCEEDED)
    }

    override fun typeText(text: String): AutomationActionResult {
        typed += text
        return AutomationActionResult(AutomationActionStatus.SUCCEEDED)
    }

    override fun globalAction(action: AutomationGlobalAction): AutomationActionResult =
        error("Unexpected global action")
}
