package com.hilex.extensions.mobileuse.tools

import com.hilex.core.model.Capability
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.VisualArtifact
import com.hilex.extensions.mobileuse.automation.AutomationActionResult
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationApp
import com.hilex.extensions.mobileuse.automation.AutomationAppListing
import com.hilex.extensions.mobileuse.automation.AutomationDeviceObservation
import com.hilex.extensions.mobileuse.automation.AutomationDevicePort
import com.hilex.extensions.mobileuse.automation.AutomationDisplayTarget
import com.hilex.extensions.mobileuse.automation.AutomationFrame
import com.hilex.extensions.mobileuse.automation.AutomationGlobalAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeActionRequest
import com.hilex.extensions.mobileuse.automation.AutomationNodeBounds
import com.hilex.extensions.mobileuse.automation.AutomationPoint
import com.hilex.extensions.mobileuse.automation.AutomationScreenshot
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotResult
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotStatus
import com.hilex.extensions.mobileuse.automation.AutomationStroke
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.PublishedToolImage
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolImagePublication
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AutomationDeviceToolsTest {
    @Test fun gestureModelKeepsPatternDurationBoundsAndRequiredStrokeShape() {
        val model = tools.descriptors().single { it.name.value == "ui_gesture" }.modelInputSchema
        val fields = model.getValue("properties").jsonObject
        val pattern =
            fields
                .getValue("pattern")
                .jsonObject
                .getValue("properties")
                .jsonObject
        assertEquals(setOf("type", "enum"), pattern.getValue("kind").jsonObject.keys)
        assertEquals(setOf("type", "minimum", "maximum"), pattern.getValue("durationMillis").jsonObject.keys)
        assertEquals(setOf("type"), pattern.getValue("fingers").jsonObject.keys)
        val strokes = fields.getValue("strokes").jsonObject
        assertEquals(setOf("type", "items"), strokes.keys)
        val stroke = strokes.getValue("items").jsonObject
        assertEquals(setOf("type", "properties", "required"), stroke.keys)
        assertEquals(
            setOf("type"),
            stroke
                .getValue("properties")
                .jsonObject
                .getValue("durationMillis")
                .jsonObject.keys,
        )
    }

    @Test fun gestureTimeSchemaUsesSemanticBoundsRatherThanStorageExtrema() {
        val schema = descriptor("ui_gesture").inputSchema
        val fields =
            schema
                .getValue("properties")
                .jsonObject
                .getValue("strokes")
                .jsonObject
                .getValue("items")
                .jsonObject
                .getValue("properties")
                .jsonObject
        assertEquals(
            "0",
            fields
                .getValue("startMillis")
                .jsonObject
                .getValue("minimum")
                .jsonPrimitive.content,
        )
        assertEquals(
            "1",
            fields
                .getValue("durationMillis")
                .jsonObject
                .getValue("minimum")
                .jsonPrimitive.content,
        )
        assertFalse(fields.getValue("startMillis").jsonObject.containsKey("maximum"))
        assertFalse(fields.getValue("durationMillis").jsonObject.containsKey("maximum"))

        fun input(
            start: Long,
            duration: Long,
        ) = json(
            """{"frame":"frame","strokes":[{"points":[{"x":1,"y":1}],
                "startMillis":$start,"durationMillis":$duration}]}""",
        )
        for ((start, duration) in listOf(0L to 1L, 0L to 60_000L, 100L to 500L)) {
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schema, input(start, duration)))
        }
        for ((start, duration) in listOf(-1L to 1L, Long.MIN_VALUE to 1L, 0L to 0L, 0L to -1L)) {
            assertTrue(ToolSchemaValidator.validate(schema, input(start, duration)) is ToolSchemaValidation.Invalid)
        }
    }

    @Test fun samplingParametersShareExactIntegerSemanticsWithTheirSchema() {
        val args = """{"count":2e0,"intervalMs":1e3}"""
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(descriptor("mobile_capture_series").inputSchema, json(args)),
        )
        port.capture = AutomationScreenshot("CAPTURE_FAILED")
        val result = execute("mobile_capture_series", args) as ToolExecutorResult.Completed
        assertEquals(
            "CAPTURE_FAILED",
            result.output.jsonObject
                .getValue("status")
                .jsonPrimitive.content,
        )
        val output = result.output.jsonObject
        assertEquals(json("""{"code":"IMAGE_UNAVAILABLE","reason":"CAPTURE_FAILED"}"""), output["error"])
        assertEquals("0", output.getValue("successfulFrames").toString())
        assertEquals("0", output.getValue("failedIndex").toString())
        assertEquals(1, port.observations)
        assertEquals(null, publishedCall)
        val schema = descriptor("mobile_capture_series").inputSchema
        assertEquals(setOf("count", "intervalMs"), schema.getValue("properties").jsonObject.keys)
        assertTrue(tools.descriptors().none { it.name.value == "ui_screenshot" })
        for (bad in listOf("0", "1", "5", "1.5", "\"2\"")) {
            assertTrue(
                ToolSchemaValidator.validate(
                    descriptor("mobile_capture_series").inputSchema,
                    json("""{"count":$bad}"""),
                ) is ToolSchemaValidation.Invalid,
            )
        }
    }

    @Test fun seriesReportsUnavailableStartingFrameAndProtectedPixelsWithoutPublication() {
        val name = "mobile_capture_series"
        val args = """{"count":2,"intervalMs":500}"""
        port.frameAvailable = false
        val unavailable = execute(name, args) as ToolExecutorResult.Completed
        assertEquals(
            json("""{"code":"IMAGE_UNAVAILABLE","reason":"UNAVAILABLE"}"""),
            unavailable.output.jsonObject["error"],
        )
        port.frameAvailable = true
        port.capture = AutomationScreenshot(SECURE_WINDOW_STATUS)
        val protected = execute(name, args) as ToolExecutorResult.Completed
        val body = protected.output.jsonObject
        assertEquals(json("""{"code":"PROTECTED_CONTENT","reason":"$SECURE_WINDOW_STATUS"}"""), body["error"])
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor(name).outputSchema, body))
        assertFalse(body.containsKey("reference"))
        assertEquals(null, publishedCall)
    }

    private val port = FakeDevicePort()
    private val actions = FakeSystemPort()
    private val visual = VisualArtifact("artifact", "a".repeat(64), "image/png", 1, 1, 1)
    private var duringPublication: () -> Unit = {}
    private var publishedCall: ExecutableToolCall? = null
    private val tools =
        AutomationDeviceTools(
            port,
            actions,
            ToolImagePublication { call, _, _ ->
                publishedCall = call
                duringPublication()
                PublishedToolImage("scope:workspace:output/phone.png", "a".repeat(64), 1, visual)
            },
            ToolOrigin.PluginOrigin("mobile-use", "0.2.0", "mobile-use"),
        )

    @Test fun gestureDiscoveryDeclaresItsFrameAndCapabilityTools() {
        val descriptors = tools.descriptors().associateBy { it.name.value }

        fun companions(name: String) =
            descriptors
                .getValue(name)
                .discoveryCompanions
                .map { it.value }
                .toSet()
        assertEquals(setOf("mobile_screen", "ui_wait", "mobile_long_press"), companions("ui_gesture"))
        assertTrue(companions("mobile_capture_series").isEmpty())
        assertTrue(companions("mobile_screen").isEmpty())
    }

    @Test fun newPrimitivesRetainCapabilityAndEffectClassification() {
        val descriptors = tools.descriptors()
        assertEquals(6, descriptors.size)
        descriptors.forEach {
            val expected = Capability.MOBILE_USE
            assertEquals(setOf(expected), it.requiredCapabilities)
        }
        assertEquals(ToolOperationClass.EXTERNAL_ACTION, descriptor("ui_gesture").operationClass)
        assertEquals(ToolOperationClass.LOCAL_MUTATION, descriptor("mobile_capture_series").operationClass)
        val screen = descriptor("mobile_screen")
        for (read in listOf("{}", """{"view":"tree"}""", """{"view":"summary"}""")) {
            assertEquals(ToolOperationClass.READ_ONLY, screen.operationClassFor(json(read)))
        }
        assertEquals(ToolOperationClass.LOCAL_MUTATION, screen.operationClassFor(json("""{"view":"image"}""")))
        assertEquals(ToolOperationClass.READ_ONLY, descriptor("ui_apps").operationClass)
        assertTrue(
            ToolSchemaValidator.validate(
                descriptor("mobile_screen").inputSchema,
                json("""{"allApplications":true}"""),
            ) is ToolSchemaValidation.Invalid,
        )
    }

    @Test fun deviceAndAppOutputsMatchTheirDeclaredSchemas() {
        for (name in listOf("mobile_screen", "ui_apps")) {
            val completed =
                execute(
                    name,
                    if (name ==
                        "mobile_screen"
                    ) {
                        """{"view":"summary"}"""
                    } else {
                        "{}"
                    },
                ) as ToolExecutorResult.Completed
            assertEquals(
                ToolSchemaValidation.Valid,
                ToolSchemaValidator.validate(descriptor(name).outputSchema, completed.output),
            )
        }
        assertEquals(1, port.observations)
    }

    @Test fun dialogWindowDoesNotChangeAbsoluteDisplayCoordinates() {
        port.windowBounds = AutomationNodeBounds(70, 1016, 1010, 1458)
        val device =
            (
                execute(
                    "mobile_screen",
                    """{"view":"summary"}""",
                ) as ToolExecutorResult.Completed
            ).output.jsonObject
        assertEquals(json("""{"left":0,"top":0,"right":1080,"bottom":2400}"""), device["screenBounds"])
        assertEquals(json("""{"left":70,"top":1016,"right":1010,"bottom":1458}"""), device["windowBounds"])
        assertEquals(1, descriptor("mobile_screen").version.value)
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(descriptor("mobile_screen").outputSchema, device),
        )
        execute(
            "ui_gesture",
            """{"frame":"frame","strokes":[
            {"points":[{"x":885,"y":1380}],"durationMillis":100}]}""",
        )
        assertEquals(
            885f,
            port.strokes
                .single()
                .points
                .single()
                .x,
        )
        assertEquals(
            1380f,
            port.strokes
                .single()
                .points
                .single()
                .y,
        )
    }

    @Test fun croppedScreenshotRetainsItsOwnMappingRatherThanWindowOrDisplayBounds() {
        port.windowBounds = AutomationNodeBounds(70, 1016, 1010, 1458)
        port.capture = AutomationScreenshot("SAVED", byteArrayOf(1), 940, 442, port.windowBounds)
        val image =
            (
                execute(
                    "mobile_screen",
                    """{"view":"image"}""",
                ) as ToolExecutorResult.Completed
            ).output.jsonObject
        assertEquals(json("""{"left":70,"top":1016,"right":1010,"bottom":1458}"""), image["screenBounds"])
        assertEquals("940", image.getValue("width").toString())
        assertEquals("1", image.getValue("imageWidth").toString())
        assertFalse(image.containsKey("windowBounds"))
    }

    @Test fun attachedPixelsMapEveryPointUsingPublishedSizeAndCaptureOrigin() {
        port.capture =
            port.capture.copy(
                screenBounds = AutomationNodeBounds(70, 100, 1010, 542),
                frame = "s-capture",
                acquisitionScopeRef = "grant",
            )
        execute("mobile_screen", """{"view":"image"}""")
        val args = """{"frame":"s-capture","strokes":[
            {"points":[{"x":0,"y":0},{"x":0.5,"y":0.5}],"startMillis":80,"durationMillis":120}]}"""
        assertTrue(execute("ui_gesture", args) is ToolExecutorResult.Completed)
        assertEquals(
            AutomationStroke(listOf(AutomationPoint(70f, 100f), AutomationPoint(540f, 321f)), 80, 120),
            port.strokes.single(),
        )
        val physical = args.replace("\"strokes\"", "\"coordinateSpace\":\"screen\",\"strokes\"")
        assertTrue(execute("ui_gesture", physical) is ToolExecutorResult.Completed)
        assertEquals(
            AutomationPoint(0.5f, 0.5f),
            port.strokes
                .single()
                .points
                .last(),
        )
        port.strokes = emptyList()
        val gesture = call("ui_gesture", json(args))
        for (invalid in listOf(
            gesture.copy(sessionId = "other"),
            gesture.copy(turnId = "other"),
            gesture.copy(authorizationScopeRef = "other"),
            gesture.copy(args = json(args.replace("s-capture", "s-unknown"))),
            gesture.copy(args = json(args.replace("0.5", "1.0"))),
        )) {
            val failure = tools.executor("ui_gesture").execute(invalid) as ToolExecutorResult.Failed
            assertTrue(failure.sideEffectFree)
            if (invalid.args
                    .getValue("frame")
                    .jsonPrimitive.content == "s-unknown"
            ) {
                assertTrue("mobile_screen" in failure.detail)
            }
            assertTrue(port.strokes.isEmpty())
        }
        assertTrue(
            ToolSchemaValidator.validate(
                descriptor("ui_gesture").inputSchema,
                json(args.replace("\"strokes\"", "\"imageWidth\":999,\"strokes\"")),
            ) is ToolSchemaValidation.Invalid,
        )
        port.capture = port.capture.copy(frame = "s-next")
        execute("mobile_screen", """{"view":"image"}""")
        assertTrue(execute("ui_gesture", args) is ToolExecutorResult.Failed)
        assertTrue(port.strokes.isEmpty())
    }

    @Test fun lateImagePublicationCannotDisplaceCurrentMapping() {
        port.capture = port.capture.copy(frame = "s-old", acquisitionScopeRef = "grant")
        duringPublication = {
            duringPublication = {}
            port.capture = port.capture.copy(frame = "s-new", screenBounds = AutomationNodeBounds(40, 60, 500, 800))
            execute("mobile_screen", """{"view":"image"}""")
        }
        execute("mobile_screen", """{"view":"image"}""")
        val args = """{"frame":"s-new","pattern":{"kind":"tap","center":{"x":0,"y":0}}}"""
        assertTrue(execute("ui_gesture", args.replace("s-new", "s-old")) is ToolExecutorResult.Failed)
        assertTrue(port.strokes.isEmpty())
        assertTrue(execute("ui_gesture", args) is ToolExecutorResult.Completed)
        assertEquals(
            AutomationPoint(40f, 60f),
            port.strokes
                .single()
                .points
                .first(),
        )
    }

    @Test fun sheetOrMissingVisualOrForeignAcquisitionCannotSupplyMapping() {
        val call = call("mobile_screen", json("""{"view":"image"}"""))
        val capture = port.capture.copy(frame = "s-capture", acquisitionScopeRef = "grant")
        assertEquals(null, ScreenshotGestureMapping.from(call, capture, visual, 2))
        assertEquals(null, ScreenshotGestureMapping.from(call, capture, null, 1))
        assertEquals(null, ScreenshotGestureMapping.from(call, capture.copy(acquisitionScopeRef = "other"), visual, 1))
    }

    @Test fun appNameQueryFindsVisiblePackagesWithoutGuessingOrChangingPresenceEvidence() {
        port.catalog =
            AutomationAppListing(
                "LISTED",
                listOf(
                    AutomationApp("com.mmbox.xbrowser", "X浏览器"),
                    AutomationApp("com.example.other", "Other"),
                ),
            )
        listOf("x浏览器", "MMBOX").forEach { query ->
            val output =
                (
                    execute(
                        "ui_apps",
                        """{"query":"$query"}""",
                    ) as ToolExecutorResult.Completed
                ).output.jsonObject
            assertEquals("LISTED", output.getValue("status").jsonPrimitive.content)
            assertEquals(query, output.getValue("query").jsonPrimitive.content)
            assertEquals(
                "com.mmbox.xbrowser",
                output
                    .getValue("apps")
                    .jsonArray
                    .single()
                    .jsonObject
                    .getValue("packageName")
                    .jsonPrimitive.content,
            )
            assertEquals(null, port.queriedPackage)
            assertFalse(output.containsKey("packageName"))
            assertEquals(
                ToolSchemaValidation.Valid,
                ToolSchemaValidator.validate(descriptor("ui_apps").outputSchema, output),
            )
        }
    }

    @Test fun appQueryKeepsAmbiguityAndTruncationInsteadOfInventingAbsence() {
        port.catalog =
            AutomationAppListing(
                "LISTED",
                listOf(
                    AutomationApp("com.example.first", "Browser"),
                    AutomationApp("com.example.second", "Browser"),
                ),
                truncated = true,
            )
        val found = (execute("ui_apps", """{"query":"browser"}""") as ToolExecutorResult.Completed).output.jsonObject
        assertEquals(2, found.getValue("apps").jsonArray.size)
        val missing = (execute("ui_apps", """{"query":"unlisted"}""") as ToolExecutorResult.Completed).output.jsonObject
        assertTrue(missing.getValue("apps").jsonArray.isEmpty())
        assertEquals("LISTED", missing.getValue("status").jsonPrimitive.content)
        assertEquals(true, missing.getValue("truncated").jsonPrimitive.boolean)
        assertTrue(
            missing
                .getValue("recoveryHint")
                .jsonPrimitive.content
                .contains("ui_apps with {}"),
        )
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(descriptor("ui_apps").outputSchema, missing),
        )
        assertFalse(found.containsKey("recoveryHint"))
    }

    @Test fun appDiscoveryHintIsLimitedToSuccessfulFilteredMisses() {
        fun lookup(args: String) = (execute("ui_apps", args) as ToolExecutorResult.Completed).output.jsonObject
        port.catalog = AutomationAppListing("LISTED")
        assertTrue(lookup("""{"query":"example"}""").containsKey("recoveryHint"))
        assertFalse(lookup("{}").containsKey("recoveryHint"))
        assertFalse(lookup("""{"packageName":"com.example.missing"}""").containsKey("recoveryHint"))
        port.catalog = AutomationAppListing("NO_ACTIVE_SESSION")
        assertFalse(lookup("""{"query":"example"}""").containsKey("recoveryHint"))
    }

    @Test fun invalidAppQueryStopsBeforeCallingThePackageCatalog() {
        listOf("""{"query":"   "}""", """{"query":"Browser","packageName":"com.example.app"}""").forEach {
            val result = execute("ui_apps", it) as ToolExecutorResult.Failed
            assertTrue(result.sideEffectFree)
        }
        assertEquals(0, port.catalogCalls)
        listOf("""{"query":12}""", """{"query":"${"x".repeat(257)}"}""").forEach {
            assertTrue(
                ToolSchemaValidator.validate(
                    descriptor("ui_apps").inputSchema,
                    json(it),
                ) is ToolSchemaValidation.Invalid,
            )
        }
    }

    @Test fun packageQueryRetainsExactTargetAndAbsenceFact() {
        val result = execute("ui_apps", """{"packageName":"com.example.missing"}""") as ToolExecutorResult.Completed
        assertEquals("com.example.missing", port.queriedPackage)
        assertEquals(
            "\"NOT_INSTALLED\"",
            result.output.jsonObject
                .getValue("status")
                .toString(),
        )
        assertEquals(
            "\"com.example.missing\"",
            result.output.jsonObject
                .getValue("packageName")
                .toString(),
        )
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(descriptor("ui_apps").outputSchema, result.output),
        )
        assertEquals(1, descriptor("ui_apps").version.value)
    }

    @Test fun launchGuidanceKeepsCompletionOnTheCurrentScreen() {
        val guidance = descriptor("ui_launch").description
        assertTrue(guidance.contains("Leave the current screen in place"))
        assertTrue(guidance.contains("bounded ui_wait"))
    }

    @Test fun unavailableTargetReportsOnlyKnownDisplayFacts() {
        port.frameAvailable = false
        for (background in listOf(true, false, null)) {
            port.backgroundDisplay = background
            val output =
                (
                    execute(
                        "mobile_screen",
                        """{"view":"summary"}""",
                    ) as ToolExecutorResult.Completed
                ).output.jsonObject
            assertEquals("UNAVAILABLE", output.getValue("status").jsonPrimitive.content)
            val expected = background?.let { if (it) "background" else "main" }
            assertEquals(expected, output["executionDisplay"]?.jsonPrimitive?.content)
            for (key in listOf("displayId", "independentFocus", "frame", "packageName")) {
                assertFalse(key in output)
            }
            assertEquals(
                ToolSchemaValidation.Valid,
                ToolSchemaValidator.validate(descriptor("mobile_screen").outputSchema, output),
            )
        }
    }

    @Test fun screenshotCannotPublishAfterDeadlineEffectFenceCloses() {
        val executor = tools.executor("mobile_screen")
        val policy = requireNotNull(executor.deadlineEffects)
        assertTrue(requireNotNull(policy.uncertainDetail).startsWith("MOBILE_USE_TIMEOUT_UNCERTAIN:"))
        val stop = ToolExecutorResult.TimedOutWithEffectTruth(policy.noEffectDetail, true, false)
        val original = call("mobile_screen", json("""{"view":"image"}"""))
        assertEquals(stop, executor.execute(original.copy(beginDeadlineEffect = { stop })))
        assertTrue(publishedCall == null)
    }

    @Test fun screenshotPublishesThroughOriginalCallAndVisionSidecar() {
        port.capture = port.capture.copy(frame = "capture-bound-frame")
        val call = call("mobile_screen", json("""{"view":"image"}"""))
        val result = tools.executor("mobile_screen").execute(call) as ToolExecutorResult.Completed
        val output = result.output.jsonObject
        assertEquals(1, output.getValue("samples").jsonArray.size)
        assertEquals("single", output.getValue("captureKind").jsonPrimitive.content)
        assertSame(call, publishedCall)
        assertSame(visual, result.visualArtifact)
        assertEquals("capture-bound-frame", output.getValue("frame").toString().trim('"'))
        assertTrue(output.getValue("actionHint").toString().contains("ui_gesture"))
        assertEquals(1, descriptor("mobile_screen").version.value)
        assertEquals("1", output.getValue("imageWidth").toString())
        assertEquals("1", output.getValue("imageHeight").toString())
        assertEquals("1080", output.getValue("width").toString())
        assertEquals("2400", output.getValue("height").toString())
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(descriptor("mobile_screen").outputSchema, result.output),
        )
        assertFalse(result.output.toString().contains("base64"))
        assertTrue(result.output.toString().contains("pixelsAttached"))
    }

    @Test fun unsupportedScreenshotNeverPublishesAnImageOrFakeArtifact() {
        port.capture = AutomationScreenshot("PLATFORM_SCREENSHOT_ERROR_6")
        val result = execute("mobile_screen", """{"view":"image"}""") as ToolExecutorResult.Completed
        assertEquals(null, publishedCall)
        assertEquals(null, result.visualArtifact)
        assertFalse(result.output.jsonObject.containsKey("reference"))
    }

    @Test fun failedCapturePreservesStatusAndExplainsFreshImageRecoveryWithoutPublishing() {
        val refresh = setOf("STALE_TOKEN", "FRAME_STALE", "STALE_FRAME", "TARGET_CHANGED", "CAPTURE_MAPPING_CHANGED")
        val scoped = "WINDOW_CAPTURE_REQUIRES_API_34_OR_WHOLE_PHONE_GRANT"
        for (status in refresh + listOf("NO_ACTIVE_SESSION", "SCOPE_DENIED", scoped, "CAPTURE_FAILED")) {
            port.capture = AutomationScreenshot(status)
            val result = execute("mobile_screen", """{"view":"image"}""") as ToolExecutorResult.Completed
            assertEquals(
                status,
                result.output.jsonObject
                    .getValue("status")
                    .jsonPrimitive.content,
            )
            val hint =
                result.output.jsonObject
                    .getValue("actionHint")
                    .jsonPrimitive.content
            assertEquals(status in refresh, "mobile_screen(view=image)" in hint)
            if (status == scoped) {
                assertTrue("mobile_screen" in hint)
                assertTrue("visual verification is unavailable" in hint)
                assertFalse("grant" in hint || "whole-phone" in hint)
            }
            assertEquals(null, publishedCall)
            assertEquals(null, result.visualArtifact)
            assertFalse(result.output.jsonObject.containsKey("reference"))
            assertEquals(
                ToolSchemaValidation.Valid,
                ToolSchemaValidator.validate(descriptor("mobile_screen").outputSchema, result.output),
            )
        }
        assertEquals(refresh.size + 4, port.observations)
    }

    @Test fun integralGestureTimingsPreserveExactRequestedDurations() {
        for (token in listOf("300", "300.0", "3e2", "3000e-1")) {
            val args = """{"frame":"frame","strokes":[
                {"points":[{"x":100,"y":200}],"startMillis":1e2,"durationMillis":$token}]}"""
            assertEquals(
                ToolSchemaValidation.Valid,
                ToolSchemaValidator.validate(descriptor("ui_gesture").inputSchema, json(args)),
            )
            assertTrue(execute("ui_gesture", args) is ToolExecutorResult.Completed)
            assertEquals(100L, port.strokes.single().startMillis)
            assertEquals(300L, port.strokes.single().durationMillis)
        }
    }

    @Test fun gesturesArePassedAsOnePhysicalBatchAndUnknownEffectsAreNotReplayable() {
        val args = """{"frame":"frame","strokes":[
            {"points":[{"x":100,"y":200},{"x":200,"y":500}],"durationMillis":300}]}"""
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(descriptor("ui_gesture").inputSchema, json(args)),
        )
        val completed = execute("ui_gesture", args) as ToolExecutorResult.Completed
        assertEquals(
            "DISPATCHED",
            completed.output.jsonObject
                .getValue("status")
                .jsonPrimitive.content,
        )
        assertEquals(
            "UNVERIFIED",
            completed.output.jsonObject
                .getValue("effectStatus")
                .jsonPrimitive.content,
        )
        assertEquals(1, port.strokes.size)
        assertTrue(
            completed.output.jsonObject
                .getValue("actionHint")
                .toString()
                .contains("observe"),
        )
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(descriptor("ui_gesture").outputSchema, completed.output),
        )
        assertEquals(
            2,
            port.strokes
                .single()
                .points.size,
        )
        port.result = AutomationActionResult(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN)
        val observations = port.observations
        val failed = execute("ui_gesture", args) as ToolExecutorResult.Failed
        assertEquals(observations + 1, port.observations)
        assertTrue(failed.detail.contains("Observed package com.example.app on display 0."))
        assertTrue("effect is unknown" in failed.detail)
        assertFalse(failed.sideEffectFree)
        assertTrue(failed.requiresReview)
    }

    @Test fun systemActionsUseExistingPortAndInvalidInputsDoNotAct() {
        execute("ui_system", """{"action":"recents"}""")
        assertEquals(listOf(AutomationGlobalAction.RECENTS), actions.performed)
        val bad = execute("ui_system", """{"action":"root"}""") as ToolExecutorResult.Failed
        assertTrue(bad.sideEffectFree)
        assertEquals(1, actions.performed.size)
    }

    @Test fun expiredCallNeverReachesTheDevicePort() {
        val expired = call("mobile_screen", json("{}")).copy(deadline = Instant.EPOCH)
        for (name in listOf("mobile_screen", "ui_apps")) {
            val result =
                tools
                    .executor(
                        name,
                    ).execute(expired.copy(toolName = name)) as ToolExecutorResult.TimedOutWithEffectTruth
            assertTrue(result.sideEffectFree)
            assertFalse(result.requiresReview)
            assertTrue(result.detail.startsWith("MOBILE_USE_TIMEOUT_READ_ONLY:"))
        }
        assertEquals(0, port.observations)
    }

    @Test fun cancelledGestureNeverDispatchesOrClaimsAnEffect() {
        val cancelled =
            call(
                "ui_gesture",
                json(
                    """{"frame":"frame","strokes":[
                {"points":[{"x":100,"y":200}],"durationMillis":100}]}""",
                ),
            ).copy(
                cancel =
                    object : com.hilex.core.model.CancelSignal {
                        override fun isCancelled() = true
                    },
            )
        val result = tools.executor("ui_gesture").execute(cancelled) as ToolExecutorResult.CancelledWithEffectTruth
        assertTrue(result.sideEffectFree)
        assertFalse(result.requiresReview)
        assertTrue(port.strokes.isEmpty())
    }

    private fun descriptor(name: String) = tools.descriptors().single { it.name.value == name }

    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject

    private fun execute(
        name: String,
        args: String,
    ) = tools.executor(name).execute(call(name, json(args)))

    @Test fun swipePatternAndRawPathParseTheSameFiniteEndpointsBeforeDispatch() {
        val start = """{"x":12.5,"y":90}"""
        val end = """{"x":3e1,"y":4.25}"""
        val expected = AutomationStroke(listOf(AutomationPoint(12.5f, 90f), AutomationPoint(30f, 4.25f)), 0, 300)
        val inputs =
            listOf(
                """{"frame":"frame","pattern":{"kind":"swipe","center":$start,"to":$end}}""",
                """{"frame":"frame","strokes":[{"points":[$start,$end],"durationMillis":300}]}""",
            )
        for (input in inputs) {
            port.strokes = emptyList()
            assertTrue(execute("ui_gesture", input) is ToolExecutorResult.Completed)
            assertEquals(listOf(expected), port.strokes)
            for (invalid in listOf(input.replace("12.5", "1e100"), input.replace("3e1", "\"30\""))) {
                port.strokes = emptyList()
                assertTrue(execute("ui_gesture", invalid) is ToolExecutorResult.Failed)
                assertTrue(port.strokes.isEmpty())
            }
        }
    }

    @Test fun patternsUseTheOriginalFrameAndRejectAmbiguousOrIncompleteInputs() {
        val args = """{"frame":"frame","pattern":
            {"kind":"pinch","center":{"x":500,"y":500},"span":100,"scale":2}}"""
        assertTrue(
            ToolSchemaValidator.validate(
                descriptor("ui_gesture").inputSchema,
                json(args),
            ) is ToolSchemaValidation.Valid,
        )
        tools.executor("ui_gesture").execute(call("ui_gesture", json(args)))
        assertEquals(2, port.strokes.size)
        assertEquals(
            450f,
            port.strokes[0]
                .points
                .first()
                .x,
        )
        assertEquals(
            400f,
            port.strokes[0]
                .points
                .last()
                .x,
        )
        for (bad in listOf(
            """{"frame":"frame"}""",
            """{"frame":"frame","strokes":[],"pattern":{"kind":"tap","center":{"x":1,"y":1}}}""",
            """{"frame":"frame","pattern":{"kind":"swipe","center":{"x":1,"y":1}}}""",
            """{"frame":"frame","pattern":{"kind":"pinch","center":{"x":1,"y":1},"span":20,"scale":0}}""",
            """{"frame":"frame","pattern":{"kind":"tap","center":{"x":1,"y":1},"scale":2}}""",
        )) {
            port.strokes = emptyList()
            assertTrue(tools.executor("ui_gesture").execute(call("ui_gesture", json(bad))) is ToolExecutorResult.Failed)
            assertTrue(port.strokes.isEmpty())
        }
    }

    private fun call(
        name: String,
        args: JsonObject,
    ) = ExecutableToolCall(
        "call",
        name,
        "1",
        args,
        ExecutionTargetType.LOCAL_ANDROID,
        Instant.now().plusSeconds(5),
        NoCancellation,
        "session",
        "turn",
        "grant",
    )
}

internal class FakeDevicePort : AutomationDevicePort {
    var backgroundDisplay: Boolean? = false
    var frameAvailable = true
    var windowBounds = AutomationNodeBounds(0, 0, 1080, 2400)
    var observations = 0
    var result = AutomationActionResult(AutomationActionStatus.SUCCEEDED)
    var strokes = emptyList<AutomationStroke>()
    var capture = AutomationScreenshot("SAVED", byteArrayOf(1), 1080, 2400, AutomationNodeBounds(0, 0, 1080, 2400))

    override fun ownsFrame(token: String) = capture.frame == token

    override fun observe(): AutomationDeviceObservation {
        observations++
        return AutomationDeviceObservation(
            if (frameAvailable) "READY" else "UNAVAILABLE",
            AutomationFrame(
                "frame",
                "grant",
                AutomationDisplayTarget(
                    "com.example.app",
                    3,
                    0,
                    1080,
                    2400,
                    0,
                    windowBounds,
                ),
            ).takeIf { frameAvailable },
            setOf(AutomationGlobalAction.RECENTS),
            true,
            true,
            true,
            backgroundDisplay = backgroundDisplay,
        )
    }

    var catalog =
        AutomationAppListing(
            "LISTED",
            listOf(AutomationApp("com.helix.agent", "Helix"), AutomationApp("com.helix.agent.developer", "Helix")),
        )
    var catalogCalls = 0
    var queriedPackage: String? = null

    override fun apps(packageName: String?): AutomationAppListing {
        queriedPackage = packageName
        catalogCalls++
        return if (packageName == null) {
            catalog
        } else {
            AutomationAppListing("NOT_INSTALLED", queriedPackage = packageName)
        }
    }

    override fun launch(
        packageName: String,
        call: ExecutableToolCall,
    ) = result

    override fun press(
        stroke: AutomationStroke,
        call: ExecutableToolCall,
    ): Pair<AutomationActionResult, String?> {
        strokes = listOf(stroke)
        return result to "com.example.app"
    }

    override fun gesture(
        frame: String,
        strokes: List<AutomationStroke>,
        call: ExecutableToolCall,
    ): AutomationActionResult {
        this.strokes = strokes
        return result
    }

    override fun screenshot(
        frame: String,
        call: ExecutableToolCall,
    ) = capture
}

private class FakeSystemPort : AutomationToolPort {
    val performed = mutableListOf<AutomationGlobalAction>()

    override fun snapshot() = AutomationSnapshotResult(AutomationSnapshotStatus.UNSUPPORTED_UI)

    override fun nodeAction(request: AutomationNodeActionRequest) =
        AutomationActionResult(AutomationActionStatus.SUCCEEDED)

    override fun globalAction(action: AutomationGlobalAction): AutomationActionResult {
        performed += action
        return AutomationActionResult(AutomationActionStatus.SUCCEEDED)
    }
}

internal fun testScreen(port: AutomationToolPort) =
    AutomationDeviceTools(
        FakeDevicePort(),
        port,
        ToolImagePublication {
            _,
            _,
            _,
            ->
            error("Tree observations must not publish images")
        },
        ToolOrigin.PluginOrigin("mobile-use", "0.2.0", "mobile-use"),
    )
