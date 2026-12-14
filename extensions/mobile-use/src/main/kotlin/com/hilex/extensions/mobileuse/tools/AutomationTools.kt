package com.hilex.extensions.mobileuse.tools

import com.hilex.core.model.Capability
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.extensions.mobileuse.AutomationTermination
import com.hilex.extensions.mobileuse.automation.AUTOMATION_MAX_SET_TEXT
import com.hilex.extensions.mobileuse.automation.AutomationDevicePort
import com.hilex.extensions.mobileuse.automation.AutomationNodeAction
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotResult
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotStatus
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.extensions.mobileuse.automation.SnapshotTruncationReasons
import com.hilex.extensions.mobileuse.tools.AutomationToolSchemas.array
import com.hilex.extensions.mobileuse.tools.AutomationToolSchemas.bool
import com.hilex.extensions.mobileuse.tools.AutomationToolSchemas.integer
import com.hilex.extensions.mobileuse.tools.AutomationToolSchemas.nodeSchema
import com.hilex.extensions.mobileuse.tools.AutomationToolSchemas.number
import com.hilex.extensions.mobileuse.tools.AutomationToolSchemas.obj
import com.hilex.extensions.mobileuse.tools.AutomationToolSchemas.str
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolJsonNumbers
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration.Companion.seconds

/** Token-only Agent tools over the HXA-091..093 accepted Accessibility contracts. */
@Suppress("TooManyFunctions") // schema helpers stay beside the versioned contracts
class AutomationTools(
    private val port: AutomationToolPort,
    private val origin: ToolOrigin = ToolOrigin.BuiltInOrigin,
    private val devicePort: AutomationDevicePort? = null,
) {
    fun descriptors(): List<ToolDescriptor> =
        listOf(
            descriptor(FIND, ToolOperationClass.READ_ONLY, AutomationSelectors.findInput(), findOutput()),
            descriptor(
                CLICK,
                ToolOperationClass.EXTERNAL_ACTION,
                AutomationSelectors.clickInput(),
                actionOutput(optionalObservation = true),
            ),
            descriptor(
                LONG_PRESS,
                ToolOperationClass.EXTERNAL_ACTION,
                AutomationSelectors.clickInput(),
                actionOutput(optionalObservation = true),
            ),
            descriptor(
                TYPE,
                ToolOperationClass.EXTERNAL_ACTION,
                obj(mapOf("text" to str(AUTOMATION_MAX_SET_TEXT)), listOf("text")),
                actionOutput(),
            ),
            descriptor(
                SET_TEXT,
                ToolOperationClass.EXTERNAL_ACTION,
                AutomationSelectors.nodeInput(str(AUTOMATION_MAX_SET_TEXT)),
                fieldOutput(SET_TEXT),
            ),
            descriptor(
                IME_ACTION,
                ToolOperationClass.EXTERNAL_ACTION,
                AutomationSelectors.nodeInput(),
                actionOutput(optionalObservation = true),
            ),
            descriptor(
                SET_VALUE,
                ToolOperationClass.EXTERNAL_ACTION,
                AutomationSelectors.nodeInput(number()),
                fieldOutput(SET_VALUE),
            ),
            descriptor(SCROLL, ToolOperationClass.EXTERNAL_ACTION, MobileScroll.input(), MobileScroll.output()),
            descriptor(
                WAIT,
                ToolOperationClass.READ_ONLY,
                MobileWait.input(),
                MobileWait.output(snapshotOutput(withRefs = true)),
            ),
        )

    fun register(registry: ToolRegistry) {
        descriptors().forEach { descriptor ->

            registry.register(descriptor, executor(descriptor.name.value))
        }
    }

    fun executor(name: String): ToolExecutor =
        object : ToolExecutor {
            override val deadlineEffects =
                if (name in
                    setOf(FIND, WAIT)
                ) {
                    AutomationTermination.readOnly
                } else {
                    AutomationTermination.mutation
                }

            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                AutomationTermination
                    .beforeDispatch(
                        call,
                        deadlineEffects,
                        admitMutation =
                            name != SCROLL && name !in setOf(CLICK, LONG_PRESS, TYPE, SET_TEXT, IME_ACTION, SET_VALUE),
                    )?.let { return it }
                val boundPort = port.forCall(call)
                return try {
                    val result =
                        when (name) {
                            FIND -> {
                                ToolExecutorResult.Completed(findJson(boundPort, call))
                            }

                            CLICK, LONG_PRESS -> {
                                AutomationPressExecutor(
                                    boundPort,
                                    devicePort,
                                    call,
                                    if (name == CLICK) AutomationNodeAction.CLICK else AutomationNodeAction.LONG_CLICK,
                                ).execute()
                            }

                            TYPE, SET_TEXT, IME_ACTION, SET_VALUE -> {
                                AutomationFieldActions.execute(name, boundPort, call)
                            }

                            SCROLL -> {
                                MobileScroll(call, boundPort).execute()
                            }

                            WAIT -> {
                                MobileWait.execute(call, boundPort) { snapshotWithRefs(it, call) }
                            }

                            else -> {
                                ToolExecutorResult.Failed("AUTOMATION_TOOL_UNKNOWN", sideEffectFree = true)
                            }
                        }
                    observeResult(name, call, boundPort, result)
                } catch (error: IllegalArgumentException) {
                    ToolExecutorResult.Failed(error.message ?: "AUTOMATION_ARGUMENT_INVALID", sideEffectFree = true)
                }
            }
        }

    private fun observeResult(
        name: String,
        call: ExecutableToolCall,
        boundPort: AutomationToolPort,
        result: ToolExecutorResult,
    ): ToolExecutorResult {
        val uncertain = result is ToolExecutorResult.Failed && result.requiresReview
        return if (uncertain || shouldObserveAfter(name, call.args)) {
            AutomationPostActionObservation(boundPort::snapshot, { read ->
                if (uncertain) snapshotJson(read) else snapshotWithRefs(read, call)
            }).attach(result, call)
        } else {
            result
        }
    }

    private fun findJson(
        port: AutomationToolPort,
        call: ExecutableToolCall,
    ): JsonObject {
        val selector =
            AutomationSelectors.parse(
                requireNotNull(call.args["selector"] as? JsonObject) {
                    "INVALID_SELECTOR"
                },
                call,
            )
        val limit = optionalInt(call.args, "limit", 20)
        require(limit in 1..50) { "INVALID_LIMIT" }
        val result = port.snapshot()
        val snapshot = result.snapshot
        val matches = snapshot?.let(selector::matches).orEmpty()
        val nodes = snapshot?.let { AutomationNodeRefs.publish(call, it, matches.take(limit)) }.orEmpty()
        return buildJsonObject {
            recoveryJson(result, selector.attributes["package"]).forEach { (key, value) -> put(key, value) }
            put(
                "status",
                JsonPrimitive(
                    if (snapshot ==
                        null
                    ) {
                        result.status.name
                    } else if (matches.isEmpty()) {
                        "NOT_FOUND"
                    } else {
                        "FOUND"
                    },
                ),
            )
            put("nodes", JsonArray(nodes))
            put("observedMatches", JsonPrimitive(matches.size))
            put("captureComplete", JsonPrimitive(snapshot != null && !snapshot.truncated))
            put("hasMoreResults", JsonPrimitive(nodes.size < matches.size))
        }
    }

    internal fun snapshotWithRefs(
        result: AutomationSnapshotResult,
        call: ExecutableToolCall,
    ): JsonObject {
        val body = snapshotJson(result, 32, 12 * 1024)
        val snapshot = result.snapshot ?: return body
        val index = snapshot.nodes.associateBy { it.token }
        val selected =
            (body["nodes"] as JsonArray).mapNotNull {
                index[
                    (it as JsonObject)["token"]
                        ?.jsonPrimitive
                        ?.content,
                ]
            }
        val nodes = AutomationNodeRefs.publish(call, snapshot, selected, 12 * 1024)
        return buildJsonObject {
            body.forEach { (key, value) -> put(key, value) }
            put("nodes", JsonArray(nodes))
            put("returnedNodeCount", JsonPrimitive(nodes.size))
            if (nodes.size < selected.size) {
                put("truncated", JsonPrimitive(true))
                put("truncationReasons", JsonArray((snapshot.truncationReasons + "OUTPUT_LIMIT").map(::JsonPrimitive)))
            }
        }
    }

    internal fun snapshotJson(
        result: AutomationSnapshotResult,
        maxNodes: Int = AutomationSnapshotProjection.MAX_NODES,
        maxBytes: Int = AutomationSnapshotProjection.MAX_BYTES,
    ): JsonObject =
        buildJsonObject {
            put("status", JsonPrimitive(result.status.name))
            recoveryJson(result).forEach { (key, value) -> put(key, value) }
            result.snapshot?.let { snapshot ->
                put("packageName", JsonPrimitive(snapshot.packageName))
                put("windowId", JsonPrimitive(snapshot.windowId))
                put("generation", JsonPrimitive(snapshot.generation))
                put("observedAtMillis", JsonPrimitive(snapshot.createdAt.toEpochMilli()))
                val projection = AutomationSnapshotProjection(snapshot, maxNodes, maxBytes)
                put("nodes", JsonArray(projection.nodes))
                put("returnedNodeCount", JsonPrimitive(projection.nodes.size))
                if (projection.limited) {
                    put("truncated", JsonPrimitive(true))
                    put(
                        "truncationReasons",
                        JsonArray((snapshot.truncationReasons + "OUTPUT_LIMIT").map(::JsonPrimitive)),
                    )
                    if (!snapshot.truncated && snapshot.nodes.none { it.redacted }) {
                        put(
                            "recoveryHint",
                            JsonPrimitive(
                                "Model output is limited to $maxNodes nodes and ${maxBytes / 1024} KiB. " +
                                    "Use mobile_find for a specific observed label/attribute in the captured tree. " +
                                    "OUTPUT_LIMIT is separate from collection limits; " +
                                    "do not assume omitted controls are absent.",
                            ),
                        )
                    }
                }
            }
        }

    private fun snapshotRecoveryHint(
        snapshot: com.hilex.extensions.mobileuse.automation.AutomationSnapshot,
        backend: String?,
    ): String? =
        when {
            snapshot.nodes.any { it.redacted } -> {
                PROTECTED_HINT
            }

            snapshot.truncated -> {
                "The captured tree is incomplete; result pages cannot recover omitted nodes. " +
                    "If the target is missing, use mobile_screen(view=image). " +
                    "Perform the next permitted tool call; do not end with a plan to do it."
            }

            backend == "accessibility" && snapshot.packageName.endsWith(".packageinstaller") -> {
                "Android may hide installer confirmation and filter ordinary Accessibility touches. " +
                    "If the required control is missing, do not repeat equivalent semantic queries. " +
                    "A permitted screenshot can locate controls but cannot remove touch " +
                    "filtering. If an observed action has no effect, " +
                    "request the manual confirmation. Never report installation without verification."
            }

            else -> {
                null
            }
        }

    private fun recoveryJson(
        result: AutomationSnapshotResult,
        packageName: String? = null,
    ): JsonObject =
        buildJsonObject {
            missingTargetHint(result.status.name, result.backend == "task_display", result.targetEvidence)?.let {
                put("recoveryHint", JsonPrimitive(it))
            }
            result.snapshot?.let { snapshot ->
                put("truncated", JsonPrimitive(snapshot.truncated))
                put("capturedNodeCount", JsonPrimitive(snapshot.nodes.size))
                put("truncationReasons", JsonArray(snapshot.truncationReasons.map(::JsonPrimitive)))
                snapshotRecoveryHint(snapshot, result.backend)?.let { put("recoveryHint", JsonPrimitive(it)) }
            }
            result.backend?.let { put("backend", JsonPrimitive(it)) }
            if (result.pauseReason == null && result.status in
                setOf(
                    AutomationSnapshotStatus.NO_ACTIVE_SESSION,
                    AutomationSnapshotStatus.UNSUPPORTED_UI,
                )
            ) {
                put(
                    "recoveryHint",
                    JsonPrimitive(
                        "Semantic observation is unavailable; " +
                            "this does not establish that the screen has no controls. " +
                            "Check mobile_screen(view=summary) for an independently authorized " +
                            "screenshot/gesture backend. " +
                            "If available, " +
                            "use mobile_screen(view=image) and click the visible target with mobile_click. " +
                            "Do not repeat equivalent semantic queries or bypass authorization; " +
                            "otherwise report the limitation.",
                    ),
                )
            }
            if (packageName == null || packageName == result.targetPackage) {
                result.targetPackage?.let { put("targetPackage", JsonPrimitive(it)) }
            }
            result.pauseReason?.let { put("pauseReason", JsonPrimitive(it.name)) }
            if (result.pauseReason != null || result.status == AutomationSnapshotStatus.TARGET_NOT_ALLOWLISTED) {
                put(
                    "requiresAuthorization",
                    JsonPrimitive(result.status == AutomationSnapshotStatus.TARGET_NOT_ALLOWLISTED),
                )
                put(
                    "recoveryHint",
                    JsonPrimitive(
                        "Inspect the current target with mobile_screen. A verified return to an already authorized " +
                            "target resumes automatically. A new target needs authorization; never bypass it. " +
                            "If no permitted path exists, report the incomplete work and stop.",
                    ),
                )
            }
        }

    private fun descriptor(
        name: String,
        operation: ToolOperationClass,
        input: JsonObject,
        output: JsonObject,
    ) = ToolDescriptor(
        ToolName(name),
        ToolVersion(1),
        AutomationToolDescriptions.description(name),
        input,
        output,
        operation,
        if (name in setOf(WAIT, SCROLL, CLICK, LONG_PRESS)) 65.seconds else 15.seconds,
        MAX_OUTPUT_BYTES,
        setOf(Capability.MOBILE_USE),
        if (operation == ToolOperationClass.READ_ONLY) Idempotency.IDEMPOTENT else Idempotency.NON_IDEMPOTENT,
        ExecutionTargetType.LOCAL_ANDROID,
        origin,
        discovery = ToolDiscoveryHints(category = "ui"),
        discoveryCompanions = setOf("mobile_screen", FIND, LONG_PRESS).filter { it != name }.map(::ToolName).toSet(),
    ).let { descriptor ->
        if (name in setOf(SET_TEXT, SET_VALUE, IME_ACTION)) {
            descriptor.withModelInputShape(
                "target.minProperties",
                "target.maxProperties",
                "target.selector.minProperties",
                "target.selector.match.enum",
                "target.selector.within.minProperties",
                "target.selector.within.maxProperties",
                "after.enum",
            )
        } else {
            descriptor.withModelInputShape(
                "direction.enum",
                "condition.enum",
                "container.minProperties",
                "container.maxProperties",
                "direction.description",
            )
        }
    }

    private fun fieldOutput(name: String): JsonObject {
        val base = actionOutput(optionalObservation = true)
        val facts =
            if (name ==
                SET_TEXT
            ) {
                mapOf("valueMatches" to bool())
            } else {
                listOf("observedValue", "min", "max").associateWith { number() }
            }
        return JsonObject(base + ("properties" to JsonObject((base.getValue("properties") as JsonObject) + facts)))
    }

    private fun actionOutput(
        observeAfter: Boolean = false,
        optionalObservation: Boolean = false,
    ): JsonObject =
        AutomationToolSchemas.actionOutput(observeAfter, optionalObservation, snapshotOutput(withRefs = true))

    private fun findOutput() =
        obj(
            mapOf(
                "status" to str(64),
                "targetPackage" to str(255),
                "pauseReason" to str(64),
                "requiresAuthorization" to bool(),
                "recoveryHint" to str(512),
                "backend" to str(16),
                "nodes" to array(AutomationNodeRefs.schema(), 50),
                "observedMatches" to integer(0),
                "captureComplete" to bool(),
                "hasMoreResults" to bool(),
                "capturedNodeCount" to integer(0),
                "truncated" to bool(),
                "truncationReasons" to array(str(32), SnapshotTruncationReasons.all.size),
                "suggestedAction" to str(32),
                "actionHint" to str(256),
            ),
            listOf("status", "nodes"),
        )

    internal fun snapshotOutput(withRefs: Boolean = false) =
        obj(
            mapOf(
                "status" to str(64),
                "targetPackage" to str(255),
                "pauseReason" to str(64),
                "requiresAuthorization" to bool(),
                "recoveryHint" to str(512),
                "backend" to str(16),
                "packageName" to str(255),
                "windowId" to integer(0),
                "generation" to integer(0),
                "capturedNodeCount" to integer(0),
                "returnedNodeCount" to integer(0),
                "observedAtMillis" to integer(0),
                "truncated" to bool(),
                "truncationReasons" to array(str(32), SnapshotTruncationReasons.all.size),
                "nodes" to
                    array(
                        if (withRefs) AutomationNodeRefs.schema() else nodeSchema(compact = true),
                        AutomationSnapshotProjection.MAX_NODES,
                    ),
            ),
            listOf("status"),
        )

    companion object {
        private const val PROTECTED_HINT =
            "Protected fields are redacted. Use only exposed non-redacted controls. " +
                "If the required control is missing, ask the user to handle this screen, then observe again. " +
                "Do not bypass protection with screenshots, coordinates or another backend. " +
                "Do not finish with a promise to take a screenshot without a tool call."

        const val FIND = "mobile_find"
        const val CLICK = "mobile_click"
        const val LONG_PRESS = "mobile_long_press"
        const val TYPE = "mobile_type"
        const val SET_TEXT = "mobile_set_text"
        const val IME_ACTION = "mobile_ime_action"
        const val SET_VALUE = "mobile_set_value"
        const val SCROLL = "mobile_scroll"
        const val WAIT = "mobile_wait"
        const val MAX_OUTPUT_BYTES = 512L * 1024L
    }
}

private fun optionalInt(
    args: JsonObject,
    key: String,
    default: Int,
) = if (key !in
    args
) {
    default
} else {
    requireNotNull(ToolJsonNumbers.intOrNull(args[key])) { "AUTOMATION_ARGUMENT_INVALID_$key" }
}
