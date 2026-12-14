package com.hilex.extensions.mobileuse.tools

import com.hilex.core.model.Capability
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.extensions.mobileuse.AutomationTermination
import com.hilex.extensions.mobileuse.automation.AndroidPackageName
import com.hilex.extensions.mobileuse.automation.AutomationActionResult
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationAppListing
import com.hilex.extensions.mobileuse.automation.AutomationDeviceObservation
import com.hilex.extensions.mobileuse.automation.AutomationDevicePort
import com.hilex.extensions.mobileuse.automation.AutomationGlobalAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeBounds
import com.hilex.extensions.mobileuse.automation.AutomationStroke
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolImagePublication
import com.hilex.tools.framework.ToolJsonNumbers
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

/** Phone primitives share the existing dispatcher and image pipeline, not another task engine. */
@Suppress("TooManyFunctions") // Versioned JSON contracts and their executors remain together.
class AutomationDeviceTools(
    private val port: AutomationDevicePort,
    private val actions: AutomationToolPort,
    private val images: ToolImagePublication,
    private val origin: ToolOrigin,
) {
    private val screen = AutomationScreen(port, actions, origin, ::deviceJson, ::screenshot)

    private val trees = AutomationTools(actions, origin)
    private val navigation = DeviceNavigation(port, actions, trees)
    private val after = choices(listOf("none", "snapshot"))

    @Volatile private var imageMapping: ScreenshotGestureMapping? = null

    @Suppress("LongMethod") // Keep the six public device contracts and their capability descriptions together.
    fun descriptors(): List<ToolDescriptor> =
        listOf(
            descriptor(
                SCREEN,
                ToolOperationClass.LOCAL_MUTATION,
                screen.input(),
                screen.output(deviceOutput(), screenshotOutput()),
                "Observe the selected screen. tree (default) returns bounded semantic nodes and refs; " +
                    "limit is only valid with tree. summary reports the window, systemActions, and available " +
                    "capabilities. For visual-only sessions use mobile_screen({\"view\":\"image\"}) directly. " +
                    "image captures one authorized screenshot through shared vision; use only attached pixels. " +
                    "Never silently switch displays or bypass protected content.",
            ),
            descriptor(
                APPS,
                ToolOperationClass.READ_ONLY,
                obj(mapOf("package" to str(255), "query" to appQueryInput())),
                appsOutput(),
                "Find visible launchable apps by label or package substring with query; do " +
                    "not guess package IDs from app names. " +
                    "Use query or package, not both. A filtered list is discovery, never proof of absence. " +
                    "Verify installation/uninstallation with the discovered exact package: " +
                    "returns installed, not_installed, or unknown " +
                    "for the current Android user. Use the target app package, " +
                    "not the installer or download source package. " +
                    "unknown is not proof of absence. " +
                    "Without package, list visible launchable apps only; missing entries do not prove uninstall.",
            ),
            descriptor(
                LAUNCH,
                ToolOperationClass.EXTERNAL_ACTION,
                obj(mapOf("package" to str(255), "after" to after), "package"),
                navigationOutput(),
                "Open an authorized app by its known package name. After dispatch the first read may still " +
                    "show the previous screen. Use after=snapshot for a bounded read, then verify " +
                    "the expected control. Do not repeat a dispatched launch to wait for it. " +
                    "Leave the current screen in place on completion in both display modes.",
            ),
            descriptor(
                SYSTEM,
                ToolOperationClass.EXTERNAL_ACTION,
                obj(
                    mapOf("action" to choices(AutomationGlobalAction.entries.map(::actionName)), "after" to after),
                    "action",
                ),
                AutomationToolSchemas.actionOutput(false, true, trees.snapshotOutput(withRefs = true)),
                "Run only a listed mobile_screen(view=summary).systemActions entry. The schema includes actions " +
                    "that some devices do not support. To close the notification/quick-settings shade, " +
                    "use back if dismiss_notification_shade is not listed. Back/home can leave a paused screen. " +
                    "Use after=snapshot for a bounded read. Other system controls need system/whole-phone scope. " +
                    "headset_hook can answer/end a call; lock_screen pauses execution without revoking " +
                    "the conversation grant. After unlocking, obtain fresh observations before acting.",
            ),
            descriptor(
                SWIPE,
                ToolOperationClass.EXTERNAL_ACTION,
                obj(
                    mapOf(
                        "from" to AutomationGesturePatternInput.point,
                        "to" to AutomationGesturePatternInput.point,
                        "frame" to str(64),
                    ),
                    "from",
                    "to",
                ),
                actionOutput(),
                "Swipe once from one screen pixel to another. " + COORDINATE_GUIDANCE,
            ),
            descriptor(
                GESTURE,
                ToolOperationClass.EXTERNAL_ACTION,
                obj(mapOf("gesture" to AutomationGesturePatternInput.schema(), "frame" to str(64)), "gesture"),
                actionOutput(),
                "Choose one kind: double_tap(center); drag(from,to,durationMs[,holdMs]); " +
                    "pinch(center,span,scale,durationMs); rotate(center,span,degrees,durationMs); paths(strokes). " +
                    "span is initial finger separation; positive degrees rotate clockwise (up to +/-360). " +
                    "Each stroke has startMs,durationMs,points (1..512); overlapping strokes are multiple fingers. " +
                    "Named movements allow up to 10s including hold. A positive drag hold requires Root/ADB/Shizuku. " +
                    "These backends allow 10 strokes/10s; Accessibility allows platform limits up to 20 strokes/60s. " +
                    COORDINATE_GUIDANCE,
            ),
            descriptor(
                CAPTURE_SERIES,
                ToolOperationClass.LOCAL_MUTATION,
                obj(
                    mapOf(
                        "count" to boundedInteger(2, 4),
                        "intervalMs" to boundedInteger(500, 3000),
                    ),
                    "count",
                ),
                screenshotOutput(),
                "Capture a screenshot series of 2..4 frames on-device from the current authorized screen. " +
                    "intervalMs (500..3000, default 1000) separates requests, within 15s. " +
                    "The indexed sheet has no gesture mapping and cannot recover earlier video or audio. " +
                    "For one image use mobile_screen(view=image).",
            ),
        )

    fun executor(name: String): ToolExecutor =
        object : ToolExecutor {
            override val deadlineEffects =
                if (name == APPS) AutomationTermination.readOnly else AutomationTermination.mutation

            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                val effects =
                    if (name == SCREEN && call.args["view"] != JsonPrimitive("image")) {
                        AutomationTermination.readOnly
                    } else {
                        deadlineEffects
                    }
                AutomationTermination
                    .beforeDispatch(
                        call,
                        effects,
                        admitMutation = name !in setOf(SCREEN, CAPTURE_SERIES),
                    )?.let {
                        return if (name ==
                            CAPTURE_SERIES
                        ) {
                            it.withCaptureProgress(JsonArray(emptyList()), complete = false)
                        } else {
                            it
                        }
                    }
                return try {
                    val result = dispatch(name, call)
                    if (result is ToolExecutorResult.Failed && result.requiresReview &&
                        name in setOf(LAUNCH, SYSTEM, SWIPE, GESTURE)
                    ) {
                        inspectUnknownDeviceAction(result, call)
                    } else {
                        result
                    }
                } catch (_: IllegalArgumentException) {
                    ToolExecutorResult.Failed(
                        "AUTOMATION_ARGUMENT_INVALID",
                        sideEffectFree =
                            name !in setOf(SCREEN, CAPTURE_SERIES),
                    )
                }
            }
        }

    private fun dispatch(
        name: String,
        call: ExecutableToolCall,
    ): ToolExecutorResult =
        when (name) {
            SCREEN -> {
                screen.execute(call)
            }

            APPS -> {
                appListing(call.args, port.forCall(call))
            }

            LAUNCH, SYSTEM -> {
                navigation.execute(name, call)
            }

            SWIPE, GESTURE -> {
                gesture(name, call)
            }

            CAPTURE_SERIES -> {
                val count = requireNotNull(ToolJsonNumbers.intOrNull(call.args["count"]))
                require(count in 2..4)
                screenshot(call, null, count)
            }

            else -> {
                ToolExecutorResult.Failed("AUTOMATION_TOOL_UNKNOWN", sideEffectFree = true)
            }
        }

    private fun navigationOutput(): JsonObject {
        val base = AutomationToolSchemas.actionOutput(false, true, trees.snapshotOutput(withRefs = true))
        val extra =
            mapOf(
                "placement" to choices(listOf("unknown", "observed")),
                "requestedDisplay" to integer(),
                "actualDisplay" to integer(),
                "actualPackage" to str(255),
            )
        return JsonObject(base + ("properties" to JsonObject(base.getValue("properties").jsonObject + extra)))
    }

    private fun inspectUnknownDeviceAction(
        failure: ToolExecutorResult.Failed,
        call: ExecutableToolCall,
    ): ToolExecutorResult.Failed {
        if (AutomationTermination.beforeDispatch(call) != null) return failure
        val observed =
            try {
                port.forCall(call).observe()
            } catch (_: RuntimeException) {
                null
            }
        val target = observed?.takeIf { it.status == "READY" }?.frame?.target
        val fact =
            when {
                target == null -> "Current target unavailable (${observed?.status ?: "UNAVAILABLE"})."
                call.args["package"] == JsonPrimitive(target.packageName) -> "The requested package is visible."
                else -> "Observed package ${target.packageName} on display ${target.displayId}."
            }
        return if (AutomationTermination.beforeDispatch(call) == null) {
            failure.copy(detail = "${failure.detail} Read-only observation: $fact")
        } else {
            failure
        }
    }

    // Failed capture and cancelled pre-publication calls do not create artifacts.
    @Suppress("ReturnCount", "CyclomaticComplexMethod")
    private fun screenshot(
        call: ExecutableToolCall,
        frame: String?,
        count: Int,
    ): ToolExecutorResult {
        val interval = call.args["intervalMs"]?.let { requireNotNull(ToolJsonNumbers.longOrNull(it)) } ?: 1000
        val sequence = AutomationScreenshotSequence(port).capture(call, frame, count, interval)
        sequence.termination?.let { return it }
        val capture = sequence.capture

        fun captureProgress(result: ToolExecutorResult): ToolExecutorResult =
            if (count > 1) result.withCaptureProgress(sequence.samples, sequence.samples.size == count) else result

        AutomationTermination.beforeDispatch(call)?.let { return captureProgress(it) }
        val bytes = capture.png ?: return refusedCapture(capture.status, sequence.samples, count)
        call.beginDeadlineEffect?.invoke()?.let { return captureProgress(it) }
        val published = images.publish(call, bytes, capture.acquisitionScopeRef)
        val mapping = ScreenshotGestureMapping.from(call, capture, published.visual, count)
        if (mapping != null) rememberIfCurrent(call, requireNotNull(capture.frame), mapping)
        val output =
            buildJsonObject {
                put("status", JsonPrimitive("SAVED"))
                if (count == 1) capture.frame?.let { put("frame", JsonPrimitive(it)) }
                put("captureKind", JsonPrimitive(if (count == 1) "single" else "contact_sheet"))
                put("samples", sequence.samples)
                put("timingBasis", JsonPrimitive("capture_request_interval"))
                put("reference", JsonPrimitive(published.reference))
                put("sha256", JsonPrimitive(published.sha256))
                put("sizeBytes", JsonPrimitive(published.sizeBytes))
                put("width", JsonPrimitive(capture.width))
                put("height", JsonPrimitive(capture.height))
                put("imageWidth", JsonPrimitive(published.visual?.width ?: capture.width))
                put("imageHeight", JsonPrimitive(published.visual?.height ?: capture.height))
                put("pixelsAttached", JsonPrimitive(published.visual != null))
                put("actionHint", JsonPrimitive(screenshotActionHint(published.visual != null, count)))
                capture.screenBounds?.let { put("screenBounds", boundsJson(it)) }
                put("note", JsonPrimitive(published.note))
            }
        return ToolExecutorResult.Completed(output, visualArtifact = published.visual)
    }

    // Normalization can finish out of order. Check the issuer inside the same lock as installation;
    // a late publisher must never displace the mapping of a newer frame. No lock during publication or input.
    @Synchronized
    private fun rememberIfCurrent(
        call: ExecutableToolCall,
        token: String,
        mapping: ScreenshotGestureMapping,
    ) {
        if (port.forCall(call).ownsFrame(token)) imageMapping = mapping
    }

    private fun refusedCapture(
        status: String,
        samples: JsonArray,
        count: Int,
    ): ToolExecutorResult =
        ToolExecutorResult.Completed(
            buildJsonObject {
                put("status", JsonPrimitive(status))
                if (count > 1) {
                    val code =
                        when {
                            status == SECURE_WINDOW_STATUS -> "PROTECTED_CONTENT"
                            samples.isEmpty() -> "IMAGE_UNAVAILABLE"
                            else -> "CAPTURE_INTERRUPTED"
                        }
                    put(
                        "error",
                        buildJsonObject {
                            put("code", JsonPrimitive(code))
                            put("reason", JsonPrimitive(status))
                        },
                    )
                    put("successfulFrames", JsonPrimitive(samples.size))
                    put("failedIndex", JsonPrimitive(samples.size))
                    put("samples", samples)
                }
                put(
                    "actionHint",
                    JsonPrimitive(screenshotFailureHint(status)),
                )
            },
        )

    private fun gesture(
        name: String,
        call: ExecutableToolCall,
    ): ToolExecutorResult {
        val strokes = AutomationGesturePatternInput.parse(name, call.args)
        val device = port.forCall(call)
        val frame = call.args["frame"]?.jsonPrimitive?.content
        if (frame == null) {
            val observed = device.observe()
            val token = observed.frame?.takeIf { observed.status == "READY" }?.token
            return token?.let { dispatchGesture(device, it, strokes, call) } ?: refused(observed.status)
        }
        return try {
            val physical = imageMapping?.resolve(call, frame, strokes)
            physical?.let { dispatchGesture(device, frame, it, call) }
                ?: refused("STALE_FRAME: inspect a fresh mobile_screen(view=image).")
        } catch (_: IllegalArgumentException) {
            refused("POINT_OUT_OF_BOUNDS")
        }
    }

    private fun dispatchGesture(
        device: AutomationDevicePort,
        token: String,
        physical: List<AutomationStroke>,
        call: ExecutableToolCall,
    ): ToolExecutorResult =
        try {
            gestureOutcome(device.gesture(token, physical, call))
        } catch (error: IllegalArgumentException) {
            when (error.message) {
                "GESTURE_OUTSIDE_DISPLAY", "GESTURE_OUTSIDE_AUTHORIZED_WINDOW", "GESTURE_COORDINATE_INVALID" -> {
                    refused("POINT_OUT_OF_BOUNDS")
                }

                "GESTURE_STROKES_INVALID", "GESTURE_TIME_INVALID" -> {
                    refused("GESTURE_UNSUPPORTED")
                }

                else -> {
                    AutomationActionResult(
                        AutomationActionStatus.ACTION_OUTCOME_UNKNOWN,
                    ).toToolOutcome(coordinateAction = true)
                }
            }
        }

    private fun gestureOutcome(result: AutomationActionResult): ToolExecutorResult {
        val outcome = result.toToolOutcome(coordinateAction = true)
        if (outcome !is ToolExecutorResult.Failed) return outcome
        val detail =
            when (result.status) {
                AutomationActionStatus.STALE_TOKEN -> {
                    "STALE_FRAME: no gesture dispatched. Use fresh mobile_screen(view=image) or current screen pixels."
                }

                AutomationActionStatus.GESTURE_OCCLUDED -> {
                    "TARGET_OCCLUDED: no gesture dispatched. Observe the window before choosing another action."
                }

                AutomationActionStatus.ACTION_NOT_SUPPORTED -> {
                    "GESTURE_UNSUPPORTED: this backend cannot dispatch the requested gesture or timing."
                }

                AutomationActionStatus.ACTION_OUTCOME_UNKNOWN -> {
                    "OUTCOME_UNKNOWN: ${outcome.detail}"
                }

                else -> {
                    outcome.detail
                }
            }
        return outcome.copy(detail = detail)
    }

    private fun deviceJson(observation: AutomationDeviceObservation) =
        buildJsonObject {
            put("status", JsonPrimitive(observation.status))
            put("shizukuState", JsonPrimitive(observation.shizukuState.name))
            put("rootState", JsonPrimitive(observation.rootState.name))
            put("clickMatchBackend", JsonPrimitive(observation.clickMatchBackend.name.lowercase()))
            put("allApplications", JsonPrimitive(observation.allApplications))
            put("screenshotSupported", JsonPrimitive(observation.screenshotSupported))
            put("gestureSupported", JsonPrimitive(observation.gestureSupported))
            put("semanticSupported", JsonPrimitive(observation.semanticSupported))
            put("backendReady", JsonPrimitive(observation.backendReady))
            put("targetAvailable", JsonPrimitive(observation.targetAvailable))
            put("semanticAvailable", JsonPrimitive(observation.semanticAvailable))
            missingTargetHint(
                observation.status,
                observation.backgroundDisplay == true,
                observation.targetEvidence,
            )?.let {
                put("recoveryHint", JsonPrimitive(it))
            }
            put("systemActions", JsonArray(observation.systemActions.map { JsonPrimitive(actionName(it)) }))
            observation.backgroundDisplay?.let { background ->
                put("executionDisplay", JsonPrimitive(if (background) "background" else "main"))
            }
            observation.frame?.let { frame ->
                put("frame", JsonPrimitive(frame.token))
                put("packageName", JsonPrimitive(frame.target.packageName))
                put("windowId", JsonPrimitive(frame.target.windowId))
                put("displayId", JsonPrimitive(frame.target.displayId))
                put("independentFocus", JsonPrimitive(frame.target.independentFocus))
                put("width", JsonPrimitive(frame.target.width))
                put("height", JsonPrimitive(frame.target.height))
                put("rotation", JsonPrimitive(frame.target.rotation))
                put("screenBounds", boundsJson(AutomationNodeBounds(0, 0, frame.target.width, frame.target.height)))
                put("targetBasis", JsonPrimitive(targetBasis(frame.target)))
                if (frame.target.windowId >= 0) put("windowBounds", boundsJson(frame.target.bounds))
            }
        }

    private fun targetBasis(target: com.hilex.extensions.mobileuse.automation.AutomationDisplayTarget) =
        when {
            target.windowId < 0 -> "task_metadata"
            target.semanticAvailable -> "semantic_window"
            else -> "window_metadata"
        }

    private fun actionName(action: AutomationGlobalAction): String = action.name.lowercase(Locale.ROOT)

    private fun descriptor(
        name: String,
        operation: ToolOperationClass,
        input: JsonObject,
        output: JsonObject,
        help: String,
    ) = ToolDescriptor(
        ToolName(name),
        ToolVersion(1),
        help,
        input,
        output,
        operation,
        75.seconds,
        512L * 1024L,
        setOf(Capability.MOBILE_USE),
        if (operation == ToolOperationClass.READ_ONLY) Idempotency.IDEMPOTENT else Idempotency.NON_IDEMPOTENT,
        ExecutionTargetType.LOCAL_ANDROID,
        origin,
        discovery = ToolDiscoveryHints(category = "ui"),
        discoveryCompanions =
            when (name) {
                SCREEN, CAPTURE_SERIES -> {
                    emptySet()
                }

                SWIPE, GESTURE -> {
                    setOf(
                        ToolName(SCREEN),
                        ToolName(AutomationTools.WAIT),
                        ToolName(AutomationTools.LONG_PRESS),
                    )
                }

                else -> {
                    setOf(ToolName(SCREEN), ToolName(AutomationTools.FIND))
                }
            },
    ).withModelInputShape(
        "view.enum",
        "view.default",
        "limit.minimum",
        "limit.maximum",
        "action.enum",
        "after.enum",
        "gesture.kind.enum",
        "gesture.durationMs.minimum",
        "gesture.durationMs.maximum",
    )

    private fun deviceOutput() =
        obj(
            mapOf(
                "status" to str(128),
                "shizukuState" to str(32),
                "rootState" to str(32),
                "clickMatchBackend" to str(32),
                "frame" to str(64),
                "allApplications" to bool(),
                "screenshotSupported" to bool(),
                "semanticSupported" to bool(),
                "targetAvailable" to bool(),
                "backendReady" to bool(),
                "semanticAvailable" to bool(),
                "recoveryHint" to str(512),
                "gestureSupported" to bool(),
                "systemActions" to array(str(64), 32),
                "packageName" to str(255),
                "windowId" to integer(),
                "targetBasis" to str(32),
                "displayId" to integer(),
                "executionDisplay" to str(16),
                "independentFocus" to bool(),
                "width" to integer(),
                "height" to integer(),
                "rotation" to integer(),
                "screenBounds" to boundsSchema(),
                "windowBounds" to boundsSchema(),
            ),
            "status",
        )

    private fun appQueryInput() =
        buildJsonObject {
            put("type", JsonPrimitive("string"))
            put("minLength", JsonPrimitive(1))
            put("maxLength", JsonPrimitive(256))
            put(
                "description",
                JsonPrimitive(
                    "Filter visible authorized launcher apps by label or package substring, ignoring case. " +
                        "Use this when only the app name is known. Omit package.",
                ),
            )
        }

    private fun appsOutput(): JsonObject {
        val entry = obj(mapOf("package" to str(255), "label" to str(256)), "package", "label")
        return obj(
            mapOf(
                "truncated" to bool(),
                "status" to choices(listOf("listed", "installed", "not_installed", "unknown")),
                "package" to str(255),
                "query" to str(256),
                "apps" to array(entry, 1_000),
                "recoveryHint" to str(512),
            ),
            "status",
            "apps",
        )
    }

    private fun screenshotOutput() =
        obj(
            mapOf(
                "status" to str(128),
                "frame" to str(64),
                "reference" to str(1024),
                "sha256" to str(64),
                "sizeBytes" to integer(),
                "width" to integer(),
                "height" to integer(),
                "imageWidth" to integer(),
                "imageHeight" to integer(),
                "pixelsAttached" to bool(),
                "successfulFrames" to integer(),
                "failedIndex" to integer(),
                "error" to obj(mapOf("code" to str(128), "reason" to str(128)), "code", "reason"),
                "captureKind" to choices(listOf("single", "contact_sheet")),
                "timingBasis" to choices(listOf("capture_request_interval")),
                "samples" to
                    array(
                        obj(
                            mapOf(
                                "index" to integer(),
                                "requestStartedAt" to str(64),
                                "requestFinishedAt" to str(64),
                                "offsetMillis" to integer(),
                                "durationMillis" to integer(),
                            ),
                            "index",
                            "requestStartedAt",
                            "requestFinishedAt",
                            "offsetMillis",
                            "durationMillis",
                        ),
                        4,
                    ),
                "screenBounds" to boundsSchema(),
                "note" to str(512),
                "actionHint" to str(768),
            ),
            "status",
        )

    private fun actionOutput() = automationActionOutputSchema()

    private fun boundsSchema() =
        obj(
            mapOf("left" to integer(), "top" to integer(), "right" to integer(), "bottom" to integer()),
        )

    private fun boundsJson(bounds: AutomationNodeBounds) =
        buildJsonObject {
            put("left", JsonPrimitive(bounds.left))
            put("top", JsonPrimitive(bounds.top))
            put("right", JsonPrimitive(bounds.right))
            put("bottom", JsonPrimitive(bounds.bottom))
        }

    private fun str(max: Int) =
        buildJsonObject {
            put("type", JsonPrimitive("string"))
            put("maxLength", JsonPrimitive(max))
        }

    private fun bool() = buildJsonObject { put("type", JsonPrimitive("boolean")) }

    private fun integer() = buildJsonObject { put("type", JsonPrimitive("integer")) }

    private fun boundedInteger(
        minimum: Int,
        maximum: Int,
    ) = buildJsonObject {
        put("type", JsonPrimitive("integer"))
        put("minimum", JsonPrimitive(minimum))
        put("maximum", JsonPrimitive(maximum))
    }

    private fun choices(values: List<String>) =
        buildJsonObject {
            put("type", JsonPrimitive("string"))
            put("enum", JsonArray(values.map(::JsonPrimitive)))
        }

    private fun array(
        item: JsonObject,
        max: Int,
    ) = buildJsonObject {
        put("type", JsonPrimitive("array"))
        put("items", item)
        put("maxItems", JsonPrimitive(max))
    }

    private fun obj(
        fields: Map<String, JsonObject> = emptyMap(),
        vararg required: String,
    ) = buildJsonObject {
        put("type", JsonPrimitive("object"))
        put("properties", JsonObject(fields))
        if (required.isNotEmpty()) put("required", JsonArray(required.map(::JsonPrimitive)))
        put("additionalProperties", JsonPrimitive(false))
    }

    companion object {
        const val SCREEN = "mobile_screen"
        const val APPS = "mobile_apps"
        const val LAUNCH = "mobile_launch"
        const val SYSTEM = "mobile_system"
        const val SWIPE = "mobile_swipe"
        const val GESTURE = "mobile_gesture"
        private const val COORDINATE_GUIDANCE =
            "Without frame use screen pixels. For points in an attached single image, " +
                "supply its returned frame; never use a series. DISPATCHED is input only: " +
                "observe the effect, never replay."
        const val CAPTURE_SERIES = "mobile_capture_series"
    }
}

private class DeviceNavigation(
    private val port: AutomationDevicePort,
    private val actions: AutomationToolPort,
    private val trees: AutomationTools,
) {
    fun execute(
        name: String,
        call: ExecutableToolCall,
    ): ToolExecutorResult {
        val launch = name == AutomationDeviceTools.LAUNCH
        val key = if (launch) "package" else "action"
        val value = navigationValue(call.args, key) ?: return refused("INVALID_ARGUMENT")
        val device = port.forCall(call)
        val bound = actions.forCall(call)
        val outcome = if (launch) launch(device, call, value) else system(device, bound, call, value)
        return if (outcome is ToolExecutorResult.Completed && call.args["after"] == JsonPrimitive("snapshot")) {
            AutomationPostActionObservation(bound::snapshot, { trees.snapshotWithRefs(it, call) }).attach(outcome, call)
        } else {
            outcome
        }
    }

    private fun navigationValue(
        args: JsonObject,
        key: String,
    ): String? {
        val valid =
            args.keys.all { it == key || it == "after" } &&
                args["after"] in setOf(null, JsonPrimitive("none"), JsonPrimitive("snapshot"))
        return (args[key] as? JsonPrimitive)?.takeIf { valid && it.isString }?.content
    }

    private fun launch(
        device: AutomationDevicePort,
        call: ExecutableToolCall,
        value: String,
    ): ToolExecutorResult {
        if (!AndroidPackageName.isValid(value)) return refused("INVALID_ARGUMENT")
        val result = device.launch(value, call)
        val outcome = navigationOutcome(result, "APP_NOT_LAUNCHABLE")
        return if (outcome is ToolExecutorResult.Completed) {
            val route = result.navigation
            outcome.withActionOutput(
                buildJsonObject {
                    outcome.output.jsonObject.forEach { (key, item) -> put(key, item) }
                    val placement = if (route?.observedDisplayId == null) "unknown" else "observed"
                    put("placement", JsonPrimitive(placement))
                    route?.let { put("requestedDisplay", JsonPrimitive(it.requestedDisplayId)) }
                    route?.observedDisplayId?.let {
                        put("actualDisplay", JsonPrimitive(it))
                        put("actualPackage", JsonPrimitive(value))
                    }
                },
            )
        } else {
            outcome
        }
    }

    private fun system(
        device: AutomationDevicePort,
        bound: AutomationToolPort,
        call: ExecutableToolCall,
        value: String,
    ): ToolExecutorResult {
        val requested =
            AutomationGlobalAction.entries.singleOrNull { it.name.lowercase(Locale.ROOT) == value }
                ?: return refused("INVALID_ARGUMENT")
        val observation = device.observe()
        val basic = requested in setOf(AutomationGlobalAction.BACK, AutomationGlobalAction.HOME)
        return when {
            !basic && observation.systemScopeAllowed == false -> {
                refused("SCOPE_DENIED: system controls not authorized")
            }

            requested !in observation.systemActions -> {
                refused("SYSTEM_ACTION_UNAVAILABLE: not advertised")
            }

            else -> {
                AutomationTermination.beforeDispatch(call)
                    ?: navigationOutcome(bound.globalAction(requested), "SYSTEM_ACTION_UNAVAILABLE")
            }
        }
    }

    private fun navigationOutcome(
        action: AutomationActionResult,
        unsupported: String,
    ): ToolExecutorResult {
        val outcome = action.toToolOutcome()
        if (outcome !is ToolExecutorResult.Failed) return outcome
        val code =
            when {
                outcome.requiresReview -> "OUTCOME_UNKNOWN"
                action.status == AutomationActionStatus.TARGET_NOT_ALLOWLISTED -> "SCOPE_DENIED"
                action.status == AutomationActionStatus.ACTION_NOT_SUPPORTED -> unsupported
                action.status.name.startsWith("BACKGROUND_") -> "DISPLAY_UNAVAILABLE"
                else -> null
            }
        return code?.let { outcome.copy(detail = "$it: ${outcome.detail}") } ?: outcome
    }
}

private fun refused(detail: String) = ToolExecutorResult.Failed(detail, sideEffectFree = true)

private fun appListing(
    args: JsonObject,
    device: AutomationDevicePort,
): ToolExecutorResult {
    val packageName = (args["package"] as? JsonPrimitive)?.content
    val query = (args["query"] as? JsonPrimitive)?.content?.trim()
    val validFields =
        args.size <= 1 &&
            args.all { (key, value) ->
                key in setOf("package", "query") && value is JsonPrimitive && value.isString
            }
    if (!validFields || packageName?.let(AndroidPackageName::isValid) == false || query?.isEmpty() == true) {
        return refused("INVALID_ARGUMENT: Use package or a nonblank query, not both.")
    }
    return try {
        val listing = device.apps(packageName)
        when (listing.status) {
            "LISTED", "INSTALLED", "NOT_INSTALLED", "UNKNOWN" -> appListingOutput(listing, query)
            "OUT_OF_SCOPE" -> refused("SCOPE_DENIED: ${listing.status}")
            else -> refused("PACKAGE_QUERY_UNAVAILABLE: ${listing.status}")
        }
    } catch (_: SecurityException) {
        refused("PACKAGE_QUERY_UNAVAILABLE")
    }
}

private fun appListingOutput(
    listing: AutomationAppListing,
    query: String?,
): ToolExecutorResult {
    val matches =
        listing.apps.filter { app ->
            query == null || app.label.contains(query, ignoreCase = true) ||
                app.packageName.contains(query, ignoreCase = true)
        }
    val items =
        matches.map { app ->
            buildJsonObject {
                put("package", JsonPrimitive(app.packageName))
                put("label", JsonPrimitive(app.label))
            }
        }
    return ToolExecutorResult.Completed(
        buildJsonObject {
            put("status", JsonPrimitive(listing.status.lowercase(Locale.ROOT)))
            put("truncated", JsonPrimitive(listing.truncated))
            listing.queriedPackage?.let { put("package", JsonPrimitive(it)) }
            query?.let { put("query", JsonPrimitive(it)) }
            put("apps", JsonArray(items))
            if (query != null && listing.status == "LISTED" && items.isEmpty()) {
                put(
                    "recoveryHint",
                    JsonPrimitive(
                        "No label or package in the returned list matched this substring. " +
                            "Call mobile_apps with {} to see visible authorized launcher apps and packages.",
                    ),
                )
            }
        },
    )
}

private fun screenshotActionHint(
    pixelsAttached: Boolean,
    count: Int,
): String =
    if (pixelsAttached && count > 1) {
        "Read indexed frames in order. Times bracket real capture requests, not video " +
            "presentation timestamps; gaps may omit content. The sheet has no phone " +
            "coordinate mapping or gesture frame. Obtain a fresh single screenshot " +
            "before acting. Sampling cannot recover content that ended before this call."
    } else if (pixelsAttached) {
        "Pixels are attached. If this screenshot was taken because semantic targeting failed " +
            "and the intended visual target is now clear, you may use mobile_gesture with this same " +
            "returned frame and the point you see in the image. " +
            "This frame replaces its input. " +
            "Content may change; execute one action, then observe its result. " +
            "Do not repeat equivalent semantic searches " +
            "or end with a future-intent statement. Missing nodes have " +
            "unknown cause; pixels do not prove touch acceptance. If an" +
            " observed attempt has no effect, reassess instead of " +
            "repeating the same gesture. Accessibility touches may be " +
            "filtered on sensitive controls; request a manual step when" +
            " needed."
    } else {
        "Pixels were not attached. Do not infer image content or guess coordinates."
    }
