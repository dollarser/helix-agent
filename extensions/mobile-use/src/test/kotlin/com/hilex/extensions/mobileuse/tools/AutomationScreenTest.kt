package com.hilex.extensions.mobileuse.tools

import com.hilex.core.model.AgentMode
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.ToolOperationClass
import com.hilex.extensions.mobileuse.automation.AutomationDeviceObservation
import com.hilex.extensions.mobileuse.automation.AutomationDevicePort
import com.hilex.extensions.mobileuse.automation.AutomationDisplayTarget
import com.hilex.extensions.mobileuse.automation.AutomationFrame
import com.hilex.extensions.mobileuse.automation.AutomationGlobalAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeActionRequest
import com.hilex.extensions.mobileuse.automation.AutomationNodeBounds
import com.hilex.extensions.mobileuse.automation.AutomationScreenshot
import com.hilex.extensions.mobileuse.automation.AutomationSnapshot
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotNode
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotResult
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotStatus
import com.hilex.extensions.mobileuse.automation.AutomationStroke
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolImagePublication
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AutomationScreenTest {
    private val bounds = AutomationNodeBounds(0, 0, 80, 100)
    private val frame =
        AutomationFrame("current", "grant", AutomationDisplayTarget("example.app", 3, 0, 80, 100, 0, bounds))
    private var observed = 0
    private var treeReads = 0
    private var imageReads = 0
    private var imageStatus = "SCREEN_SHARING_NOT_AUTHORIZED"
    private val device =
        object : AutomationDevicePort {
            override fun observe(): AutomationDeviceObservation {
                observed++
                return AutomationDeviceObservation("READY", frame, semanticSupported = true, screenshotSupported = true)
            }

            override fun screenshot(
                frame: String,
                call: ExecutableToolCall,
            ): AutomationScreenshot {
                imageReads++
                assertEquals("current", frame)
                assertEquals("mobile_screen", call.toolName)
                assertEquals("grant", call.authorizationScopeRef)
                return AutomationScreenshot(imageStatus)
            }

            override fun ownsFrame(token: String) = false

            override fun apps(packageName: String?) = error("unexpected")

            override fun launch(
                packageName: String,
                call: ExecutableToolCall,
            ) = error("unexpected")

            override fun press(
                stroke: AutomationStroke,
                call: ExecutableToolCall,
            ) = error("Unexpected point input")

            override fun gesture(
                frame: String,
                strokes: List<AutomationStroke>,
                call: ExecutableToolCall,
            ) = error("unexpected")
        }
    private val semantic =
        object : AutomationToolPort {
            override fun snapshot(): AutomationSnapshotResult {
                treeReads++
                val node =
                    AutomationSnapshotNode(
                        "a",
                        null,
                        0,
                        "Button",
                        "One",
                        null,
                        null,
                        bounds,
                        true,
                        false,
                        false,
                        false,
                        true,
                    )
                val snapshot =
                    AutomationSnapshot(
                        "example.app",
                        3,
                        1,
                        Instant.EPOCH,
                        listOf(node, node.copy(token = "b", text = "Two")),
                        false,
                    )
                return AutomationSnapshotResult(AutomationSnapshotStatus.SUCCESS, snapshot)
            }

            override fun nodeAction(request: AutomationNodeActionRequest) = error("unexpected")

            override fun globalAction(action: AutomationGlobalAction) = error("unexpected")
        }
    private val tools =
        AutomationDeviceTools(
            device,
            semantic,
            ToolImagePublication {
                _,
                _,
                _,
                ->
                error("unexpected publication")
            },
            ToolOrigin.PluginOrigin("mobile-use", "0.2.0", "mobile-use"),
        )
    private val descriptor = tools.descriptors().single { it.name.value == AutomationDeviceTools.SCREEN }

    @Test fun treeLimitDoesNotMisrepresentCaptureAndPublishesOnlyShownRefs() {
        val output = completed("""{"limit":1}""")
        assertEquals(JsonPrimitive("tree"), output["view"])
        assertEquals(JsonPrimitive(true), output["captureComplete"])
        assertEquals(JsonPrimitive(true), output["hasMoreResults"])
        assertEquals(JsonPrimitive("example.app"), output["package"])
        val node =
            output
                .getValue("nodes")
                .jsonArray
                .single()
                .jsonObject
        assertEquals(JsonPrimitive("One"), node["text"])
        assertTrue(
            node
                .getValue("ref")
                .jsonPrimitive.content
                .isNotBlank(),
        )
        assertEquals(1, treeReads)
        assertEquals(0, imageReads)
    }

    @Test fun summaryDoesNotCaptureAndRefusedImageNeverPublishes() {
        val summary = completed("""{"view":"summary"}""")
        assertEquals(JsonPrimitive("current"), summary["frame"])
        assertEquals(0, imageReads)
        assertEquals(0, treeReads)
        val refused = completed("""{"view":"image"}""")
        assertEquals(JsonPrimitive("SCREEN_SHARING_NOT_AUTHORIZED"), refused["status"])
        assertFalse("frame" in refused)
        assertEquals(1, imageReads)
        assertEquals(0, treeReads)
    }

    @Test fun descriptorKeepsReadViewsDistinctFromArtifactPublication() {
        assertEquals(ToolOperationClass.READ_ONLY, descriptor.discoveryOperationClass)
        for (readArgs in listOf("{}", """{"view":"tree"}""", """{"view":"summary"}""")) {
            assertEquals(
                ToolOperationClass.READ_ONLY,
                descriptor.operationClassFor(Json.parseToJsonElement(readArgs).jsonObject),
            )
        }
        assertEquals(
            ToolOperationClass.LOCAL_MUTATION,
            descriptor.operationClassFor(Json.parseToJsonElement("""{"view":"image"}""").jsonObject),
        )
    }

    @Test fun genericCaptureFailureIsNotClaimedAsProtectedContent() {
        for ((reason, code) in listOf(
            "PLATFORM_SCREENSHOT_ERROR_6" to "PROTECTED_CONTENT",
            "CAPTURE_FAILED" to "IMAGE_UNAVAILABLE",
        )) {
            imageStatus = reason
            val failure = completed("""{"view":"image"}""").getValue("error").jsonObject
            assertEquals(JsonPrimitive(code), failure["code"])
            assertEquals(JsonPrimitive(reason), failure["reason"])
        }
    }

    @Test fun invalidViewOrLimitDoesNotTouchDevice() {
        listOf(
            """{"view":"image","limit":1}""",
            """{"limit":0}""",
            """{"view":"single"}""",
            """{"view":"image","frame":"stale"}""",
        ).forEach {
            assertTrue(execute(it) is ToolExecutorResult.Failed)
        }
        assertEquals(0, observed)
    }

    @Test fun reviewModesNeverAcquireOrPublishPixels() {
        for (mode in listOf(AgentMode.PLAN, AgentMode.CHAT)) {
            assertTrue(execute("""{"view":"image"}""", mode) is ToolExecutorResult.Failed)
        }
        assertEquals(0, observed)
        assertEquals(0, imageReads)
    }

    private fun completed(args: String): JsonObject {
        val result = execute(args) as ToolExecutorResult.Completed
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.outputSchema, result.output))
        assertEquals(result.output, result.modelContent)
        return result.output.jsonObject
    }

    private fun execute(
        args: String,
        mode: AgentMode = AgentMode.ACT,
    ): ToolExecutorResult {
        val call =
            ExecutableToolCall(
                "call",
                descriptor.name.value,
                "1",
                Json.parseToJsonElement(args).jsonObject,
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(5),
                NoCancellation,
                "session",
                "turn",
                "grant",
                agentMode = mode,
            )
        return tools.executor(descriptor.name.value).execute(call)
    }
}
