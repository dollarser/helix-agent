package com.hilex.extensions.mobileuse.tools

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.ToolOperationClass
import com.hilex.extensions.mobileuse.automation.AutomationActionResult
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationClickBackend
import com.hilex.extensions.mobileuse.automation.AutomationDisplayTarget
import com.hilex.extensions.mobileuse.automation.AutomationGlobalAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeActionRequest
import com.hilex.extensions.mobileuse.automation.AutomationNodeBounds
import com.hilex.extensions.mobileuse.automation.AutomationPrivilegedSelector
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotResult
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotStatus
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.extensions.mobileuse.automation.privilegedPointInside
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AutomationShizukuContractTest {
    @Test fun privilegedPointMustRemainInsideTheObservedWindowAndRotation() {
        val target =
            AutomationDisplayTarget(
                "com.example.installer",
                1,
                0,
                1000,
                2000,
                0,
                AutomationNodeBounds(100, 200, 900, 1800),
            )
        assertTrue(privilegedPointInside(target, 500, 1000, 0))
        for ((x, y, rotation) in listOf(
            Triple(99, 1000, 0),
            Triple(900, 1000, 0),
            Triple(500, 1800, 0),
            Triple(500, 199, 0),
            Triple(500, 1000, 1),
        )) {
            assertFalse(privilegedPointInside(target, x, y, rotation))
        }
    }

    private val port = ShizukuPortFixture()
    private val tools = AutomationTools(port)
    private val fields =
        mapOf(
            "package" to "com.example.installer",
            "resourceId" to "android:id/button1",
            "text" to "Update",
        )

    @Test fun exactClickUsesBoundOriginalCallAndKeepsExternalActionPolicy() {
        val descriptor = tools.descriptors().single { it.name.value == AutomationTools.CLICK }
        assertEquals(ToolOperationClass.EXTERNAL_ACTION, descriptor.operationClass)
        val input = json(fields)
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.inputSchema, input))
        assertTrue(execute(input) is ToolExecutorResult.Completed)
        assertEquals("original-conversation", port.call?.sessionId)
        assertEquals("original-scope", port.call?.authorizationScopeRef)
        assertEquals(1, port.clicks)
        assertEquals(0, port.snapshots)
    }

    @Test fun ambiguousOrIgnoredFiltersAreRejectedWithoutDispatch() {
        for (extra in listOf("match", "timeoutMillis", "className", "checked", "contentDescription")) {
            assertTrue(execute(json(fields + (extra to "anything"))) is ToolExecutorResult.Failed)
        }
        assertEquals(0, port.clicks)
    }

    @Test fun missingOrMalformedSelectorIsRejected() {
        for (key in listOf("package", "resourceId", "text")) {
            assertTrue(execute(json(fields - key)) is ToolExecutorResult.Failed)
        }
        assertTrue(execute(json(fields + ("package" to "com.bad;id"))) is ToolExecutorResult.Failed)
        assertTrue(execute(json(fields + ("text" to ""))) is ToolExecutorResult.Failed)
        assertEquals(0, port.clicks)
    }

    @Test fun unknownBackendDoesNotFallBackToAccessibility() {
        assertTrue(execute(json(fields + ("backend" to "invalid"))) is ToolExecutorResult.Failed)
        assertEquals(0, port.clicks)
        assertEquals(0, port.snapshots)
    }

    @Test fun unavailableBackendAndUnknownOutcomeRemainDifferent() {
        port.status = AutomationActionStatus.SHIZUKU_UNAVAILABLE
        val missing = execute(json(fields)) as ToolExecutorResult.Failed
        assertTrue(missing.sideEffectFree)
        port.status = AutomationActionStatus.ACTION_OUTCOME_UNKNOWN
        val unknown = execute(json(fields)) as ToolExecutorResult.Failed
        assertFalse(unknown.sideEffectFree)
        assertTrue(unknown.requiresReview)
        assertEquals(2, port.clicks)
    }

    private fun execute(args: JsonObject) =
        tools.executor(AutomationTools.CLICK).execute(
            ExecutableToolCall(
                "call",
                AutomationTools.CLICK,
                "1",
                args,
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(60),
                NoCancellation,
                sessionId = "original-conversation",
                authorizationScopeRef = "original-scope",
            ),
        )

    private fun json(values: Map<String, String>) =
        JsonObject(
            mapOf(
                "target" to JsonObject(mapOf("selector" to JsonObject(values.mapValues { JsonPrimitive(it.value) }))),
            ),
        )
}

private class ShizukuPortFixture : AutomationToolPort {
    override fun preferredClickBackend() = AutomationClickBackend.SHIZUKU

    var call: ExecutableToolCall? = null
    var clicks = 0
    var snapshots = 0
    var status = AutomationActionStatus.SUCCEEDED

    override fun forCall(call: ExecutableToolCall): AutomationToolPort = this.also { this.call = call }

    override fun shizukuClick(selector: AutomationPrivilegedSelector): AutomationActionResult {
        clicks++
        return AutomationActionResult(status)
    }

    override fun snapshot(): AutomationSnapshotResult {
        snapshots++
        return AutomationSnapshotResult(AutomationSnapshotStatus.NO_ACTIVE_SESSION)
    }

    override fun nodeAction(request: AutomationNodeActionRequest): AutomationActionResult =
        error("Unexpected Accessibility action")

    override fun globalAction(action: AutomationGlobalAction): AutomationActionResult =
        error("Unexpected global action")
}
