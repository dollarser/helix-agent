package com.hilex.extensions.mobileuse.tools

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.extensions.mobileuse.automation.AutomationActionResult
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationGlobalAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeActionRequest
import com.hilex.extensions.mobileuse.automation.AutomationNodeBounds
import com.hilex.extensions.mobileuse.automation.AutomationSnapshot
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotNode
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotResult
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotStatus
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MobilePressSelectorTest {
    private val row =
        AutomationSnapshotNode(
            "row",
            null,
            0,
            "Row",
            null,
            null,
            "app:id/row",
            AutomationNodeBounds(10, 10, 100, 100),
            true,
            true,
            false,
            false,
            true,
            selected = true,
        )
    private val label =
        row.copy(
            token = "label",
            parentToken = "row",
            depth = 1,
            text = "Report.pdf",
            className = "Text",
            viewId = "app:id/name",
            clickable = false,
            longClickable = false,
        )
    private var snapshot = AutomationSnapshot("app", 1, 2, Instant.now(), listOf(row, label), false)
    private val calls = mutableListOf<AutomationNodeActionRequest>()
    private val semantic =
        object : AutomationToolPort {
            override fun snapshot() = AutomationSnapshotResult(AutomationSnapshotStatus.SUCCESS, snapshot)

            override fun nodeAction(request: AutomationNodeActionRequest): AutomationActionResult {
                calls += request
                return AutomationActionResult(AutomationActionStatus.SUCCEEDED)
            }

            override fun globalAction(action: AutomationGlobalAction): AutomationActionResult =
                error("unexpected navigation")
        }
    private val tools = AutomationTools(semantic)

    private fun call(
        name: String,
        input: String,
    ) = ExecutableToolCall(
        "call-$name",
        name,
        "1",
        Json.parseToJsonElement(input).jsonObject,
        ExecutionTargetType.LOCAL_ANDROID,
        Instant.now().plusSeconds(5),
        NoCancellation,
        "session",
        "turn",
        "scope",
    )

    private fun run(
        name: String,
        input: String,
    ) = tools.executor(name).execute(call(name, input))

    private fun find(input: String) =
        (run(AutomationTools.FIND, input) as ToolExecutorResult.Completed).output.jsonObject

    @Test fun containerRefLimitsSearchAndReplacementCannotRetarget() {
        val ref =
            find(
                """{"selector":{"state":{"selected":true},"resourceId":"app:id/row"}}""",
            ).getValue("nodes").jsonArray.single().jsonObject.getValue("ref").jsonPrimitive.content
        val body = find("""{"selector":{"text":"port","match":"contains","within":{"ref":"$ref"}},"limit":1}""")
        assertEquals("1", body.getValue("observedMatches").toString())
        val labelRef =
            body
                .getValue("nodes")
                .jsonArray
                .single()
                .jsonObject
                .getValue("ref")
                .jsonPrimitive.content
        val press = """{"target":{"ref":"$labelRef"}}"""
        val wrong = call(AutomationTools.LONG_PRESS, press).copy(authorizationScopeRef = "other")
        assertTrue(tools.executor(wrong.toolName).execute(wrong) is ToolExecutorResult.Failed)
        assertTrue(run(AutomationTools.LONG_PRESS, """{"target":{"ref":"$ref"}}""") is ToolExecutorResult.Failed)
        assertTrue(run(AutomationTools.LONG_PRESS, press) is ToolExecutorResult.Completed)
        assertEquals(listOf(AutomationNodeActionRequest(AutomationNodeAction.LONG_CLICK, row.token)), calls)
    }

    @Test fun containsNeverWeakensClassOrResourceAndIncompleteCaptureCannotProveUniqueness() {
        assertEquals(
            "0",
            find(
                """{"selector":{"text":"port","match":"contains","resourceId":"name"}}""",
            ).getValue("observedMatches").toString(),
        )
        snapshot = snapshot.copy(truncated = true)
        val result =
            run(
                AutomationTools.CLICK,
                """{"target":{"selector":{"text":"Report.pdf","within":{"selector":{"className":"Row"}}}}}""",
            ) as ToolExecutorResult.Failed
        assertTrue(result.detail.startsWith("INCOMPLETE_OBSERVATION"))
        assertTrue(calls.isEmpty())
    }

    @Test fun pointDestinationChangeDoesNotAskForAnObservationToken() {
        val device = FakeDevicePort().apply { result = AutomationActionResult(AutomationActionStatus.STALE_TOKEN) }
        val pointTools = AutomationTools(semantic, devicePort = device)
        for (name in listOf(AutomationTools.CLICK, AutomationTools.LONG_PRESS)) {
            val input = call(name, """{"target":{"point":{"x":23,"y":57}}}""")
            val failure = pointTools.executor(name).execute(input) as ToolExecutorResult.Failed
            assertTrue(failure.sideEffectFree)
            assertTrue(failure.detail.startsWith("TARGET_CHANGED:"))
            assertTrue(!failure.detail.contains("frame"))
        }
        assertEquals(0, device.observations)
    }

    @Test fun directPointDispatchesOnceWithoutObtainingAFrame() {
        val fake = FakeDevicePort()
        val original = call(AutomationTools.LONG_PRESS, """{"target":{"point":{"x":23,"y":57}}}""")
        var dispatches = 0
        val guarded =
            object : com.hilex.extensions.mobileuse.automation.AutomationDevicePort by fake {
                override fun forCall(call: ExecutableToolCall) = this.also { assertSame(original, call) }

                override fun observe() = error("Direct points do not acquire observation tokens")

                override fun press(
                    stroke: com.hilex.extensions.mobileuse.automation.AutomationStroke,
                    call: ExecutableToolCall,
                ): Pair<AutomationActionResult, String?> {
                    assertSame(original, call)
                    dispatches++
                    return fake.press(stroke, call)
                }
            }
        val result = AutomationTools(semantic, devicePort = guarded).executor(original.toolName).execute(original)
        assertTrue(result is ToolExecutorResult.Completed)
        assertEquals(1, dispatches)
        assertTrue(calls.isEmpty())
        assertEquals(
            23f,
            fake.strokes
                .single()
                .points
                .single()
                .x,
        )
        assertTrue(fake.strokes.single().durationMillis >= 500)
    }
}
