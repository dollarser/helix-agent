package com.hilex.extensions.mobileuse.tools

import com.hilex.core.model.Capability
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.extensions.mobileuse.AutomationTermination
import com.hilex.extensions.mobileuse.automation.AUTOMATION_MAX_SET_TEXT
import com.hilex.extensions.mobileuse.automation.AutomationActionResult
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationFindQuery
import com.hilex.extensions.mobileuse.automation.AutomationFindResult
import com.hilex.extensions.mobileuse.automation.AutomationFindStatus
import com.hilex.extensions.mobileuse.automation.AutomationFinder
import com.hilex.extensions.mobileuse.automation.AutomationGlobalAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeActionRequest
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotNode
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotResult
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotStatus
import com.hilex.extensions.mobileuse.automation.AutomationTextMatch
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.extensions.mobileuse.automation.AutomationWaitCondition
import com.hilex.extensions.mobileuse.automation.AutomationWaitResult
import com.hilex.extensions.mobileuse.automation.AutomationWaitStatus
import com.hilex.extensions.mobileuse.automation.AutomationWaiter
import com.hilex.extensions.mobileuse.automation.SnapshotTruncationReasons
import com.hilex.extensions.mobileuse.observedWaitSource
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
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

/** Token-only Agent tools over the HXA-091..093 accepted Accessibility contracts. */
@Suppress("TooManyFunctions") // schema helpers stay beside the versioned contracts
class AutomationTools(
    private val port: AutomationToolPort,
    private val origin: ToolOrigin = ToolOrigin.BuiltInOrigin,
) {
    fun descriptors(): List<ToolDescriptor> =
        listOf(
            descriptor(SNAPSHOT, ToolOperationClass.READ_ONLY, emptyObject(), snapshotOutput()),
            descriptor(FIND, ToolOperationClass.READ_ONLY, findInput(), findOutput()),
            descriptor(
                CLICK,
                ToolOperationClass.EXTERNAL_ACTION,
                clickInput(),
                actionOutput(optionalObservation = true),
            ),
            descriptor(
                CLICK_MATCH,
                ToolOperationClass.EXTERNAL_ACTION,
                clickMatchInput(),
                actionOutput(optionalObservation = true),
            ),
            descriptor(LONG_CLICK, ToolOperationClass.EXTERNAL_ACTION, tokenInput(), actionOutput()),
            descriptor(SET_TEXT, ToolOperationClass.EXTERNAL_ACTION, textInput(), actionOutput(observeAfter = true)),
            descriptor(IME_ENTER, ToolOperationClass.EXTERNAL_ACTION, tokenInput(), actionOutput()),
            descriptor(SET_PROGRESS, ToolOperationClass.EXTERNAL_ACTION, progressInput(), actionOutput()),
            descriptor(SCROLL, ToolOperationClass.EXTERNAL_ACTION, scrollInput(), actionOutput(observeAfter = true)),
            descriptor(BACK, ToolOperationClass.EXTERNAL_ACTION, emptyObject(), actionOutput()),
            descriptor(HOME, ToolOperationClass.EXTERNAL_ACTION, emptyObject(), actionOutput()),
            descriptor(WAIT, ToolOperationClass.READ_ONLY, waitInput(), findOutput(includeObservation = true)),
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
                    setOf(SNAPSHOT, FIND, WAIT)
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
                        admitMutation = name != CLICK_MATCH,
                    )?.let { return it }
                val boundPort = port.forCall(call)
                return try {
                    val result =
                        when (name) {
                            SNAPSHOT -> {
                                ToolExecutorResult.Completed(snapshotJson(boundPort.snapshot()))
                            }

                            FIND -> {
                                ToolExecutorResult.Completed(findJson(boundPort.snapshot(), call.args))
                            }

                            CLICK -> {
                                action(boundPort.nodeAction(nodeRequest(AutomationNodeAction.CLICK, call.args)))
                            }

                            CLICK_MATCH -> {
                                clickMatch(boundPort, call)
                            }

                            LONG_CLICK -> {
                                action(boundPort.nodeAction(nodeRequest(AutomationNodeAction.LONG_CLICK, call.args)))
                            }

                            SET_TEXT -> {
                                action(boundPort.nodeAction(nodeRequest(AutomationNodeAction.SET_TEXT, call.args)))
                            }

                            IME_ENTER -> {
                                action(boundPort.nodeAction(nodeRequest(AutomationNodeAction.IME_ENTER, call.args)))
                            }

                            SET_PROGRESS -> {
                                action(
                                    boundPort.nodeAction(nodeRequest(AutomationNodeAction.SET_PROGRESS, call.args)),
                                )
                            }

                            SCROLL -> {
                                action(boundPort.nodeAction(nodeRequest(scrollAction(call.args), call.args)))
                            }

                            BACK -> {
                                action(boundPort.globalAction(AutomationGlobalAction.BACK))
                            }

                            HOME -> {
                                action(boundPort.globalAction(AutomationGlobalAction.HOME))
                            }

                            WAIT -> {
                                wait(call, boundPort)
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
            AutomationPostActionObservation(boundPort::snapshot, ::snapshotJson).attach(result, call)
        } else {
            result
        }
    }

    private fun clickMatch(
        boundPort: AutomationToolPort,
        call: ExecutableToolCall,
    ): ToolExecutorResult {
        require("backend" !in call.args) { "BACKEND_IS_HOST_SELECTED" }
        val exact =
            call.args.keys.all { it in setOf("packageName", "viewId", "text", "observeAfter") } &&
                listOf("packageName", "viewId", "text").all { it in call.args }
        val backend = boundPort.preferredClickBackend().name.lowercase()
        if (backend in setOf("root", "adb", "shizuku") && exact && !boundPort.usesBackgroundDisplay()) {
            return withClickBackend(privilegedClickMatch(boundPort, call, backend), backend)
        }
        return withClickBackend(
            AutomationClickMatchExecutor(boundPort).execute(
                call = call,
                query = query(call.args).copy(maxResults = 50),
                timeoutMillis = optionalInt(call.args, "timeoutMillis", 0),
                pollMillis = optionalInt(call.args, "pollMillis", 100),
                packageName = call.args["packageName"]?.jsonPrimitive?.contentOrNull,
            ),
            backend,
        )
    }

    private fun withClickBackend(
        result: ToolExecutorResult,
        backend: String,
    ): ToolExecutorResult =
        if (result is ToolExecutorResult.Completed) {
            result.copy(output = JsonObject((result.output as JsonObject) + ("backend" to JsonPrimitive(backend))))
        } else {
            result
        }

    @Suppress("ReturnCount") // Read-only timeout and cancellation remain distinct from condition results.
    private fun wait(call: ExecutableToolCall, boundPort: AutomationToolPort): ToolExecutorResult {
        val requested = java.time.Duration.ofMillis(optionalInt(call.args, "timeoutMillis", 2_000).toLong())
        val available = java.time.Duration.between(Instant.now(), call.deadline)
        if (available.isNegative || available.isZero) return AutomationTermination.expiredWait()
        val condition =
            AutomationWaitCondition.valueOf(
                (call.args["condition"]?.jsonPrimitive?.contentOrNull ?: "present").uppercase(java.util.Locale.ROOT),
            )
        val query = query(call.args).copy(packageName = call.args["packageName"]?.jsonPrimitive?.contentOrNull)
        val result =
            AutomationWaiter().waitFor(
                query,
                minOf(requested, available),
                java.time.Duration.ofMillis(optionalInt(call.args, "pollMillis", 100).toLong()),
                condition,
                java.time.Duration.ofMillis(optionalInt(call.args, "stableMillis", 500).toLong()),
                cancellationSource = call.cancel::observedWaitSource,
                snapshotProvider = boundPort::snapshot,
            )
        if (result.status == AutomationWaitStatus.CANCELLED) return AutomationTermination.cancelledWait(result)
        return ToolExecutorResult.Completed(
            buildJsonObject {
                val observation = result.observation
                put(
                    "status",
                    JsonPrimitive(
                        if (result.status == AutomationWaitStatus.SNAPSHOT_REFUSED) {
                            observation?.status?.name ?: result.status.name
                        } else {
                            result.status.name
                        },
                    ),
                )
                put("waitStatus", JsonPrimitive(result.status.name))
                val nodeIndex =
                    observation
                        ?.snapshot
                        ?.nodes
                        .orEmpty()
                        .associateBy { it.token }
                put("nodes", JsonArray(result.matches.map { AutomationNodeJson.full(it, nodeIndex) }))
                if (result.status == AutomationWaitStatus.TIMED_OUT) {
                    put(
                        "recoveryHint",
                        JsonPrimitive(
                            "The requested condition was not observed before the deadline. " +
                                "This does not prove the previous action failed; inspect the current state " +
                                "before selecting another action. Do not repeat unchanged waits " +
                                "or replay an uncertain effect.",
                        ),
                    )
                }
                observation?.let { recoveryJson(it, query.packageName).forEach { (key, value) -> put(key, value) } }
                waitScopeJson(result, query, nodeIndex).forEach { (key, value) -> put(key, value) }
            },
            auditDetail = waitTimeoutAudit(result, available <= requested),
        )
    }

    private fun waitTimeoutAudit(
        result: AutomationWaitResult,
        deadlineLimited: Boolean,
    ) = if (result.status == AutomationWaitStatus.TIMED_OUT) {
        AutomationTermination.waitAudit(
            if (deadlineLimited) "CALL_DEADLINE_BUDGET" else "WAIT_TIMEOUT",
            result.pollCount,
        )
    } else {
        null
    }

    private fun waitScopeJson(
        result: AutomationWaitResult,
        query: AutomationFindQuery,
        nodeIndex: Map<String, AutomationSnapshotNode>,
    ): JsonObject =
        buildJsonObject {
            val observation = result.observation
            put("returnedNodeCount", JsonPrimitive(result.matches.size))
            put("maxResults", JsonPrimitive(query.maxResults))
            observation?.snapshot?.let {
                if (query.packageName == it.packageName) put("targetPackage", JsonPrimitive(it.packageName))
                put("captureTruncated", JsonPrimitive(it.truncated))
                put("observedAtMillis", JsonPrimitive(it.createdAt.toEpochMilli()))
            }
            if (result.status == AutomationWaitStatus.FOUND && result.matchCount == null && observation != null) {
                // Package visibility is not a node match. Return usable state without taking a second snapshot.
                put("observation", snapshotJson(observation, query.maxResults, 12 * 1024))
            }
            result.matchCount?.let { count ->
                val queryTruncated = count > query.maxResults
                val truncated = observation?.snapshot?.truncated == true || queryTruncated
                put("matchCount", JsonPrimitive(count))
                put("ambiguous", JsonPrimitive(count > 1))
                put("queryTruncated", JsonPrimitive(queryTruncated))
                put("truncated", JsonPrimitive(truncated))
                if (!truncated) {
                    putClickSuggestion(result.matches, nodeIndex)?.forEach { (key, value) -> put(key, value) }
                }
                if (queryTruncated && observation?.snapshot?.truncated != true) {
                    put(
                        "recoveryHint",
                        JsonPrimitive(
                            "Returned nodes are limited by maxResults; the wait condition used all matching nodes. " +
                                "Narrow the selector with ui_find or inspect ui_snapshot for more context.",
                        ),
                    )
                }
            }
        }

    private fun find(
        result: AutomationSnapshotResult,
        query: AutomationFindQuery,
    ): AutomationFindResult =
        result.snapshot?.let { AutomationFinder.find(it, query) }
            ?: AutomationFindResult(AutomationFindStatus.NOT_FOUND)

    private fun findJson(
        result: AutomationSnapshotResult,
        args: JsonObject,
    ): JsonObject {
        val packageName = args["packageName"]?.jsonPrimitive?.content
        packageMismatch(result, packageName)?.let { return it }
        val found = find(result, query(args))
        val nodeIndex =
            result.snapshot
                ?.nodes
                .orEmpty()
                .associateBy { it.token }
        return buildJsonObject {
            put("status", JsonPrimitive(if (result.snapshot == null) result.status.name else found.status.name))
            put("nodes", JsonArray(found.nodes.map { AutomationNodeJson.full(it, nodeIndex) }))
            recoveryJson(result, packageName).forEach { (key, value) -> put(key, value) }
            put("matchCount", JsonPrimitive(found.matchCount))
            put("ambiguous", JsonPrimitive(found.matchCount > 1))
            put("truncated", JsonPrimitive(found.truncated))
            result.snapshot?.let { put("observedAtMillis", JsonPrimitive(it.createdAt.toEpochMilli())) }
            if (!found.truncated) {
                putClickSuggestion(found.nodes, nodeIndex)?.forEach { (key, value) ->
                    put(key, value)
                }
            }
        }
    }

    private fun snapshotJson(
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
                                    "Use ui_find for a specific observed label/attribute in the captured tree. " +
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
                    "If the target is missing, use ui_device then ui_screenshot. " +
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
                            "Check ui_device for an independently authorized screenshot/gesture backend. " +
                            "If available, " +
                            "use ui_screenshot and act only on a visible target with ui_gesture. " +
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
                        "Inspect the current target with ui_snapshot. A verified return to an already authorized " +
                            "target resumes automatically. A new target needs authorization; never bypass it. " +
                            "If no permitted path exists, report the incomplete work and stop.",
                    ),
                )
            }
        }

    private fun putClickSuggestion(
        nodes: List<AutomationSnapshotNode>,
        nodeIndex: Map<String, AutomationSnapshotNode>,
    ): JsonObject? {
        if (nodes.isNotEmpty() && nodes.all(::automationNodeOffscreen)) {
            return buildJsonObject {
                put(
                    "actionHint",
                    JsonPrimitive(
                        "Offscreen matches. Call ui_snapshot or ui_find(scrollable=true); scroll a fresh container " +
                            "token with ui_scroll, then observe. Check scrollDirections: forward/backward may switch " +
                            "tabs. Do not click offscreen tokens or guess coordinates.",
                    ),
                )
            }
        }
        val token =
            nodes
                .map { automationClickTargetToken(it, nodeIndex) }
                .filter(String::isNotEmpty)
                .distinct()
                .singleOrNull()
        return token?.let {
            buildJsonObject {
                put("suggestedAction", JsonPrimitive(CLICK))
                put("suggestedClickToken", JsonPrimitive(token))
                put(
                    "actionHint",
                    JsonPrimitive(
                        "If this is the intended control, call ui_click(suggestedClickToken) next. " +
                            "ui_find/ui_snapshot/ui_wait replace tokens: after another query use its fresh result. " +
                            "Never reuse the earlier token.",
                    ),
                )
            }
        }
    }

    private fun action(result: AutomationActionResult): ToolExecutorResult = result.toToolOutcome()

    private fun nodeRequest(
        action: AutomationNodeAction,
        args: JsonObject,
    ) = AutomationNodeActionRequest(
        action = action,
        token = requiredString(args, "token"),
        text = args["text"]?.jsonPrimitive?.contentOrNull,
        progress = args["value"]?.jsonPrimitive?.doubleOrNull,
        submit = args["submit"]?.jsonPrimitive?.booleanOrNull ?: false,
    )

    private fun scrollAction(args: JsonObject) =
        when (requiredString(args, "direction")) {
            "forward" -> AutomationNodeAction.SCROLL_FORWARD
            "backward" -> AutomationNodeAction.SCROLL_BACKWARD
            "up" -> AutomationNodeAction.SCROLL_UP
            "down" -> AutomationNodeAction.SCROLL_DOWN
            "left" -> AutomationNodeAction.SCROLL_LEFT
            "right" -> AutomationNodeAction.SCROLL_RIGHT
            else -> throw IllegalArgumentException("AUTOMATION_DIRECTION_INVALID")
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
        if (name in setOf(WAIT, CLICK_MATCH)) 65.seconds else 15.seconds,
        MAX_OUTPUT_BYTES,
        setOf(Capability.MOBILE_USE),
        if (operation == ToolOperationClass.READ_ONLY) Idempotency.IDEMPOTENT else Idempotency.NON_IDEMPOTENT,
        ExecutionTargetType.LOCAL_ANDROID,
        origin,
        discovery = ToolDiscoveryHints(category = "ui"),
        discoveryCompanions = setOf(SNAPSHOT, FIND, LONG_CLICK).filter { it != name }.map(::ToolName).toSet(),
    ).withModelInputShape("direction.enum", "direction.description", "submit.description")

    private fun emptyObject() = obj(emptyMap(), emptyList())

    private fun tokenInput() = obj(mapOf("token" to str(32)), listOf("token"))

    private fun clickInput() =
        obj(mapOf("token" to str(32), "observeAfter" to automationObservationInput()), listOf("token"))

    private fun textInput() =
        obj(
            mapOf(
                "token" to str(32),
                "text" to str(AUTOMATION_MAX_SET_TEXT),
                "submit" to
                    buildJsonObject {
                        put("type", JsonPrimitive("boolean"))
                        put("default", JsonPrimitive(false))
                        put(
                            "description",
                            JsonPrimitive(
                                "Omit for filling. True also invokes IME; requires observed canImeEnter=true.",
                            ),
                        )
                    },
            ),
            listOf("token", "text"),
        )

    private fun progressInput() = obj(mapOf("token" to str(32), "value" to number()), listOf("token", "value"))

    private fun scrollInput() =
        obj(
            mapOf(
                "token" to str(32),
                "direction" to
                    buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put(
                            "enum",
                            JsonArray(
                                listOf("forward", "backward", "up", "down", "left", "right")
                                    .map(::JsonPrimitive),
                            ),
                        )
                        put(
                            "description",
                            JsonPrimitive(
                                "Copy an exact value from the node's scrollDirections; never infer it from " +
                                    "finger motion. " +
                                    "For example, [forward,right] permits right/forward, not left. " +
                                    "Forward/backward follow the widget's axis and can change horizontal tabs.",
                            ),
                        )
                    },
            ),
            listOf("token", "direction"),
        )

    private fun findInput() = querySchema(includeWait = false)

    private fun waitInput() = querySchema(includeWait = true)

    private fun pollIntervalSchema() =
        JsonObject(
            integer(50, 1_000) +
                mapOf(
                    "default" to JsonPrimitive(100),
                    "description" to
                        JsonPrimitive(
                            "Normally omit; the host polls every 100 ms. If supplied, use 50..1000 ms. " +
                                "For a longer wait change timeoutMillis, not pollMillis. " +
                                "Out-of-range values are rejected.",
                        ),
                ),
        )

    private fun clickMatchInput(): JsonObject {
        val fields =
            linkedMapOf(
                "observeAfter" to automationObservationInput(),
                "packageName" to str(255),
                "text" to str(2_000),
                "contentDescription" to str(2_000),
                "viewId" to str(512),
                "className" to str(512),
                "clickable" to bool(),
                "match" to AutomationToolSchemas.textMatch,
                "checkable" to bool(),
                "checked" to bool(),
                "timeoutMillis" to integer(0, 60_000),
                "pollMillis" to pollIntervalSchema(),
            )
        return obj(fields, emptyList())
    }

    private fun querySchema(includeWait: Boolean): JsonObject {
        val fields =
            linkedMapOf(
                "text" to str(2_000),
                "contentDescription" to str(2_000),
                "viewId" to str(512),
                "className" to str(512),
                "clickable" to bool(),
                "match" to AutomationToolSchemas.textMatch,
                "checkable" to bool(),
                "checked" to bool(),
                "maxResults" to
                    JsonObject(
                        integer(1, 50) +
                            mapOf(
                                "default" to JsonPrimitive(20),
                                "description" to
                                    JsonPrimitive("Returned node limit; wait conditions use all captured matches."),
                            ),
                    ),
            )
        fields["scrollable"] = bool()
        fields["editable"] = bool()
        fields["packageName"] = str(255)
        if (includeWait) {
            fields["timeoutMillis"] = integer(1, 60_000)
            fields["packageName"] =
                JsonObject(
                    str(255) + (
                        "description" to
                            JsonPrimitive(
                                "Alone with present: wait for this package window. " +
                                    "With node selectors or other conditions: require this package on each read.",
                            )
                    ),
                )
            fields["stableMillis"] = integer(50, 60_000)
            fields["condition"] =
                buildJsonObject {
                    put("type", JsonPrimitive("string"))
                    put("enum", JsonArray(listOf("present", "absent", "changed", "stable").map(::JsonPrimitive)))
                }
            fields["pollMillis"] = pollIntervalSchema()
        }
        return obj(fields, emptyList())
    }

    private fun actionOutput(
        observeAfter: Boolean = false,
        optionalObservation: Boolean = false,
    ): JsonObject = AutomationToolSchemas.actionOutput(observeAfter, optionalObservation, snapshotOutput())

    private fun findOutput(includeObservation: Boolean = false) =
        obj(
            mapOf(
                "status" to str(64),
                "targetPackage" to str(255),
                "pauseReason" to str(64),
                "requiresAuthorization" to bool(),
                "recoveryHint" to str(512),
                "backend" to str(16),
                "nodes" to array(nodeSchema(), 50),
                "matchCount" to integer(0),
                "returnedNodeCount" to integer(0),
                "maxResults" to integer(1, 50),
                "captureTruncated" to bool(),
                "queryTruncated" to bool(),
                "ambiguous" to bool(),
                "observedAtMillis" to integer(0),
                "capturedNodeCount" to integer(0),
                "truncated" to bool(),
                "truncationReasons" to array(str(32), SnapshotTruncationReasons.all.size),
                "waitStatus" to str(64),
                "suggestedAction" to str(32),
                "suggestedClickToken" to str(32),
                "actionHint" to str(256),
            ) + if (includeObservation) mapOf("observation" to snapshotOutput()) else emptyMap(),
            listOf("status", "nodes"),
        )

    private fun snapshotOutput() =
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
                "nodes" to array(nodeSchema(compact = true), AutomationSnapshotProjection.MAX_NODES),
            ),
            listOf("status"),
        )

    companion object {
        private const val PROTECTED_HINT =
            "Protected fields are redacted. Use only exposed non-redacted controls. " +
                "If the required control is missing, ask the user to handle this screen, then observe again. " +
                "Do not bypass protection with screenshots, coordinates or another backend. " +
                "Do not finish with a promise to take a screenshot without a tool call."

        const val SNAPSHOT = "ui_snapshot"
        const val FIND = "ui_find"
        const val CLICK = "ui_click"
        const val CLICK_MATCH = "ui_click_match"
        const val LONG_CLICK = "ui_long_click"
        const val SET_TEXT = "ui_set_text"
        const val IME_ENTER = "ui_ime_enter"
        const val SET_PROGRESS = "ui_set_progress"
        const val SCROLL = "ui_scroll"
        const val BACK = "ui_back"
        const val HOME = "ui_home"
        const val WAIT = "ui_wait"
        const val MAX_OUTPUT_BYTES = 512L * 1024L
    }
}

private fun packageMismatch(
    result: AutomationSnapshotResult,
    packageName: String?,
): JsonObject? {
    val snapshot = result.snapshot
    if (snapshot == null || packageName == null || snapshot.packageName == packageName) return null
    return buildJsonObject {
        put("status", JsonPrimitive("PACKAGE_MISMATCH"))
        put("nodes", JsonArray(emptyList()))
    }
}

private fun query(args: JsonObject) =
    AutomationFindQuery(
        text = args["text"]?.jsonPrimitive?.contentOrNull,
        contentDescription = args["contentDescription"]?.jsonPrimitive?.contentOrNull,
        viewId = args["viewId"]?.jsonPrimitive?.contentOrNull,
        className = args["className"]?.jsonPrimitive?.contentOrNull,
        clickable = args["clickable"]?.jsonPrimitive?.booleanOrNull,
        checkable = args["checkable"]?.jsonPrimitive?.booleanOrNull,
        checked = args["checked"]?.jsonPrimitive?.booleanOrNull,
        scrollable = args["scrollable"]?.jsonPrimitive?.booleanOrNull,
        editable = args["editable"]?.jsonPrimitive?.booleanOrNull,
        match =
            if (args["match"]?.jsonPrimitive?.contentOrNull ==
                "contains"
            ) {
                AutomationTextMatch.CONTAINS
            } else {
                AutomationTextMatch.EXACT
            },
        maxResults = optionalInt(args, "maxResults", 20),
    )

private fun requiredString(
    args: JsonObject,
    key: String,
) = requireNotNull(args[key]?.jsonPrimitive?.contentOrNull) {
    "AUTOMATION_ARGUMENT_MISSING_$key"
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
