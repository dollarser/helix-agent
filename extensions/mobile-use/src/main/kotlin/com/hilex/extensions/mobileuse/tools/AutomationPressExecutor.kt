package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.AutomationTermination
import com.hilex.extensions.mobileuse.automation.AutomationActionResult
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationDevicePort
import com.hilex.extensions.mobileuse.automation.AutomationNodeAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeActionRequest
import com.hilex.extensions.mobileuse.automation.AutomationPoint
import com.hilex.extensions.mobileuse.automation.AutomationPrivilegedSelector
import com.hilex.extensions.mobileuse.automation.AutomationSnapshot
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotNode
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotResult
import com.hilex.extensions.mobileuse.automation.AutomationStroke
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolJsonNumbers
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Duration
import java.time.Instant

/** Resolve before opening the original attempt's effect fence; dispatch at most once, on one path. */
internal class AutomationPressExecutor(
    private val port: AutomationToolPort,
    private val devicePort: AutomationDevicePort?,
    private val call: ExecutableToolCall,
    private val action: AutomationNodeAction,
) {
    fun execute(): ToolExecutorResult {
        val target = call.args["target"] as? JsonObject
        require(
            target != null && target.size == 1 &&
                call.args.keys.all {
                    it in setOf("target", "after", "timeoutMs")
                },
        ) { "INVALID_TARGET" }
        require("timeoutMs" !in call.args || "selector" in target) { "INVALID_TARGET: only a selector may wait" }
        return when (target.keys.single()) {
            "ref" -> {
                val binding = AutomationNodeRefs.resolve(call, (target["ref"] as? JsonPrimitive)?.content.orEmpty())
                refAction(binding)
            }

            "point" -> {
                point(requireNotNull(target["point"] as? JsonObject) { "INVALID_POINT" })
            }

            "selector" -> {
                selector(requireNotNull(target["selector"] as? JsonObject) { "INVALID_SELECTOR" })
            }

            else -> {
                refusal("INVALID_TARGET")
            }
        }
    }

    private fun refAction(binding: AutomationNodeRefs.Binding): ToolExecutorResult {
        val handler = binding.target(action)
        return when {
            binding.offscreen -> {
                refusal("TARGET_OFFSCREEN: use mobile_scroll before selecting this item")
            }

            handler.isEmpty() || handler == binding.token -> {
                nodeAction(handler)
            }

            else -> {
                val read = port.snapshot()
                val snapshot = read.snapshot
                if (snapshot == null) {
                    refusal(read.status.name)
                } else {
                    val index = snapshot.nodes.associateBy { it.token }
                    val label = index[snapshot.refAliases[binding.token] ?: binding.token]
                    val actual = label?.let { action.handlerToken(it, index) }.orEmpty()
                    if (actual.isNotEmpty() && actual == (snapshot.refAliases[handler] ?: handler)) {
                        nodeAction(actual)
                    } else {
                        refusal("STALE_REF: observe the selected screen again with mobile_find or mobile_screen")
                    }
                }
            }
        }
    }

    @Suppress("ReturnCount") // Preserve pre-dispatch refusals separately from uncertain backend effects.
    private fun point(point: JsonObject): ToolExecutorResult {
        val x = requireNotNull(ToolJsonNumbers.intOrNull(point["x"])) { "INVALID_POINT" }
        val y = requireNotNull(ToolJsonNumbers.intOrNull(point["y"])) { "INVALID_POINT" }
        val bound = devicePort?.forCall(call) ?: return refusal("GESTURE_UNSUPPORTED")
        val duration = if (action == AutomationNodeAction.CLICK) 60L else 750L
        val stroke = AutomationStroke(listOf(AutomationPoint(x.toFloat(), y.toFloat())), 0, duration)
        call.fence()?.let { return it }
        val (result, packageName) =
            try {
                bound.press(stroke, call)
            } catch (_: IllegalArgumentException) {
                return AutomationActionResult(
                    AutomationActionStatus.ACTION_OUTCOME_UNKNOWN,
                ).toToolOutcome(coordinateAction = true)
            }
        val receipt =
            if (result.status == AutomationActionStatus.STALE_TOKEN) {
                result.copy(status = AutomationActionStatus.TARGET_CHANGED)
            } else {
                result
            }
        val outcome = receipt.toToolOutcome(coordinateAction = true)
        return if (outcome is ToolExecutorResult.Completed && packageName != null) {
            outcome.withActionOutput(
                JsonObject((outcome.output as JsonObject) + ("actionPackage" to JsonPrimitive(packageName))),
            )
        } else {
            outcome
        }
    }

    private fun selector(input: JsonObject): ToolExecutorResult {
        val query = AutomationSelectors.parse(input, call)
        val timeout =
            call.args["timeoutMs"]?.let {
                requireNotNull(
                    ToolJsonNumbers.intOrNull(it)?.takeIf { ms ->
                        ms in 0..60_000
                    },
                ) { "INVALID_TIMEOUT" }
            }
                ?: 0
        val backend = port.preferredClickBackend().name.lowercase()
        val exactClick =
            action == AutomationNodeAction.CLICK && timeout == 0 &&
                input.keys == setOf("package", "resourceId", "text")
        val result =
            if (exactClick && backend in setOf("root", "adb", "shizuku") && !port.usesBackgroundDisplay()) {
                privilegedClick(query, backend)
            } else {
                poll(query, timeout)
            }
        return if (result is ToolExecutorResult.Completed) {
            result.withActionOutput(
                JsonObject((result.output as JsonObject) + ("backend" to JsonPrimitive(backend))),
            )
        } else {
            result
        }
    }

    private fun privilegedClick(
        query: AutomationSelectors.Selector,
        backend: String,
    ): ToolExecutorResult {
        val exact =
            AutomationPrivilegedSelector(
                query.attributes.getValue("package"),
                query.attributes.getValue("resourceId"),
                query.attributes.getValue("text"),
            )
        return call.fence() ?: dispatch {
            when (backend) {
                "root" -> port.rootClick(exact)
                "adb" -> port.adbClick(exact)
                else -> port.shizukuClick(exact)
            }
        }.let {
            when (it.status) {
                AutomationActionStatus.TARGET_NOT_FOUND -> {
                    clickMatchMiss()
                }

                AutomationActionStatus.TARGET_AMBIGUOUS -> {
                    refusal(
                        "AMBIGUOUS_TARGET: use mobile_find or mobile_screen to identify a unique target",
                    )
                }

                else -> {
                    it.toToolOutcome()
                }
            }
        }
    }

    private fun poll(
        query: AutomationSelectors.Selector,
        timeout: Int,
    ): ToolExecutorResult {
        val end = minOf(Instant.now().plusMillis(timeout.toLong()), call.deadline)
        var polls = 0
        var outcome: ToolExecutorResult? = null
        while (outcome == null) {
            outcome = AutomationTermination.beforeDispatch(call) ?: run {
                val observation = port.snapshot()
                polls++
                AutomationTermination.beforeDispatch(call) ?: resolveObservation(query, timeout, observation)
                    ?: waitForNextPoll(end, timeout, polls, observation.snapshot?.truncated)
            }
        }
        return outcome
    }

    private fun resolveObservation(
        query: AutomationSelectors.Selector,
        timeout: Int,
        observation: AutomationSnapshotResult,
    ): ToolExecutorResult? {
        val snapshot = observation.snapshot
        return if (snapshot != null && observation.pauseReason == null) {
            val matches = query.matches(snapshot)
            if (matches.isNotEmpty() || (snapshot.truncated && timeout == 0)) unique(snapshot, matches) else null
        } else if (timeout == 0 || observation.status.name != "UNSUPPORTED_UI" || observation.pauseReason != null) {
            refusal(observation.status.name + (missingTargetHint(observation.status.name)?.let { ": $it" } ?: ""))
        } else {
            null
        }
    }

    private fun unique(
        snapshot: AutomationSnapshot,
        matches: List<AutomationSnapshotNode>,
    ): ToolExecutorResult {
        val index = snapshot.nodes.associateBy { it.token }
        val targets = matches.map { action.handlerToken(it, index) }.filter(String::isNotEmpty).distinct()
        val error =
            when {
                targets.size > 1 -> "AMBIGUOUS_TARGET"
                snapshot.truncated -> "INCOMPLETE_OBSERVATION"
                matches.all(::automationNodeOffscreen) -> "TARGET_OFFSCREEN"
                targets.isEmpty() -> "ACTION_UNSUPPORTED"
                else -> null
            }
        if (error != null) {
            val candidates = candidateDetails(call, snapshot, matches)
            val hint =
                when (error) {
                    "TARGET_OFFSCREEN" -> "Use mobile_scroll on a visible scrollable container."
                    "ACTION_UNSUPPORTED" -> "No enabled visible actionable match or ancestor resolved."
                    else -> "Use mobile_find or mobile_screen to identify a unique visible target."
                }
            return refusal("$error: observedMatches=${matches.size}; candidates=${JsonArray(candidates)}. $hint")
        }
        val result = nodeAction(targets.single(), resolvedInternally = true)
        return if (result is ToolExecutorResult.Completed) {
            result.withActionOutput(
                JsonObject((result.output as JsonObject) + ("actionPackage" to JsonPrimitive(snapshot.packageName))),
            )
        } else {
            result
        }
    }

    private fun nodeAction(
        token: String,
        resolvedInternally: Boolean = false,
    ): ToolExecutorResult {
        val blocked = if (token.isEmpty()) refusal("ACTION_UNSUPPORTED") else call.fence()
        if (blocked != null) return blocked
        val result = dispatch { port.nodeAction(AutomationNodeActionRequest(action, token)) }
        return if (result.status in setOf(AutomationActionStatus.TOKEN_UNKNOWN, AutomationActionStatus.STALE_TOKEN)) {
            val source = if (resolvedInternally) "selector target resolved internally" else "supplied ref"
            refusal("STALE_REF: $source changed; observe again with mobile_find or mobile_screen")
                .copy(auditDetail = result.clickAuditDetail)
        } else {
            result.toToolOutcome()
        }
    }
}

private fun waitForNextPoll(
    end: Instant,
    timeout: Int,
    polls: Int,
    truncated: Boolean?,
): ToolExecutorResult? {
    val remaining = Duration.between(Instant.now(), end).toMillis()
    if (remaining <= 0) return clickMatchMiss(timeout > 0, polls, truncated)
    return try {
        Thread.sleep(minOf(100L, remaining))
        null
    } catch (interrupted: InterruptedException) {
        Thread.currentThread().interrupt()
        AutomationTermination.observationCancelled
    }
}

private fun candidateDetails(
    call: ExecutableToolCall,
    snapshot: AutomationSnapshot,
    matches: List<AutomationSnapshotNode>,
) = AutomationNodeRefs.publish(call, snapshot, matches.take(8), maxBytes = 8 * 1024).map { item ->
    JsonObject(
        item.filter { (key, value) ->
            key == "ref" || key == "actions" ||
                (
                    key == "resourceId" &&
                        (value as? JsonPrimitive)?.content?.matches(Regex("[A-Za-z0-9_.:/]{1,96}")) ==
                        true
                ) ||
                key == "context"
        },
    )
}

private inline fun dispatch(action: () -> AutomationActionResult): AutomationActionResult =
    try {
        action()
    } catch (_: IllegalArgumentException) {
        // A backend exception after the effect fence is not proof that execution did not happen.
        AutomationActionResult(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN)
    }

private fun refusal(detail: String) =
    ToolExecutorResult.Failed("$detail; dispatch=none; effect=unverified", sideEffectFree = true)

private fun AutomationNodeAction.handlerToken(
    node: AutomationSnapshotNode,
    index: Map<String, AutomationSnapshotNode>,
) = if (this ==
    AutomationNodeAction.CLICK
) {
    automationClickTargetToken(node, index)
} else {
    automationLongClickTargetToken(node, index)
}

private fun ExecutableToolCall.fence() =
    AutomationTermination.beforeDispatch(this, AutomationTermination.mutation, admitMutation = true)
