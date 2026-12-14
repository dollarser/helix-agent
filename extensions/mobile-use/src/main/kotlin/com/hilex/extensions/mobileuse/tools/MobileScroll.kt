package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.AutomationTermination
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationNodeAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeActionRequest
import com.hilex.extensions.mobileuse.automation.AutomationScrollDirection
import com.hilex.extensions.mobileuse.automation.AutomationSnapshot
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotNode
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotResult
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotStatus
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.Instant

internal class MobileScroll(
    private val call: ExecutableToolCall,
    private val port: AutomationToolPort,
) {
    private val args = call.args
    private val until = (args["until"] as? JsonObject)?.let { AutomationSelectors.parse(it, call) }
    private val target =
        (args["container"] as? JsonObject)?.also {
            require(it.keys.singleOrNull() in setOf("ref", "selector")) { "INVALID_TARGET: container" }
        }
    private val selector = (target?.get("selector") as? JsonObject)?.let { AutomationSelectors.parse(it, call) }
    private val refToken = target?.get("ref")?.let { AutomationNodeRefs.resolve(call, it.jsonPrimitive.content).token }
    private val direction =
        requireNotNull(
            AutomationScrollDirection.entries.singleOrNull {
                it.name.lowercase() ==
                    args["direction"]?.jsonPrimitive?.content
            },
        ) { "INVALID_DIRECTION" }
    private val limit = args.bound("maxSteps", 10, 1..50)
    private val end = Instant.now().plusMillis(args.bound("timeoutMs", 5000, 1..60_000).toLong())
    private var steps = 0
    private var window: Triple<String?, String, Int>? = null
    private var containerPath: List<Any?>? = null
    private var previousContent: List<AutomationSnapshotNode>? = null

    fun execute(): ToolExecutorResult {
        require(
            until != null ||
                args.keys.none {
                    it == "maxSteps" || it == "timeoutMs"
                },
        ) { "INVALID_ARGUMENT: limits require until" }
        var stopped: ToolExecutorResult? = null
        while (stopped == null) {
            stopped =
                try {
                    fence(false) ?: port.snapshot().let { read -> fence(false) ?: inspectRead(read) }
                } catch (error: IllegalArgumentException) {
                    failure(error.message ?: "INVALID_ARGUMENT")
                }
        }
        return stopped
    }

    private fun inspectRead(read: AutomationSnapshotResult): ToolExecutorResult? {
        val shot = read.snapshot
        return when {
            read.status != AutomationSnapshotStatus.SUCCESS -> {
                failure(scopeStatus(read.status.name, steps))
            }

            shot == null || read.pauseReason != null -> {
                failure("INCOMPLETE_OBSERVATION")
            }

            else -> {
                val current = Triple(read.backend, shot.packageName, shot.windowId)
                if (window != null && window != current) {
                    failure("TARGET_CHANGED")
                } else {
                    window = current
                    inspect(shot)
                }
            }
        }
    }

    private fun inspect(shot: AutomationSnapshot): ToolExecutorResult? {
        val matches = until?.matches(shot).orEmpty().filterNot(::automationNodeOffscreen)
        if (target == null && containerPath == null &&
            matches.isNotEmpty()
        ) {
            return receipt("target_found", shot, matches)
        }
        val index = shot.nodes.associateBy { it.token }
        val anchored = containers(shot, index)
        val container = anchored.singleOrNull()
        return when {
            steps > 0 && anchored.size != 1 && !shot.truncated -> {
                failure("TARGET_CHANGED")
            }

            anchored.size > 1 -> {
                receipt("AMBIGUOUS_TARGET", shot, anchored, failed = true)
            }

            shot.truncated && (refToken == null || steps > 0) -> {
                receipt("INCOMPLETE_OBSERVATION", shot, anchored, failed = true)
            }

            container == null || !container.usableForScroll() -> {
                failure("NOT_SCROLLABLE")
            }

            else -> {
                containerPath = anchor(container, index)
                val subtree = visibleSubtree(shot, index, container)
                inspectContent(shot, container, subtree, matches)
            }
        }
    }

    private fun containers(
        shot: AutomationSnapshot,
        index: Map<String, AutomationSnapshotNode>,
    ): List<AutomationSnapshotNode> {
        val candidates =
            when {
                refToken != null && steps == 0 -> {
                    listOfNotNull(index[shot.refAliases[refToken] ?: refToken]).also {
                        require(it.isNotEmpty()) { "STALE_REF" }
                    }
                }

                selector != null -> {
                    selector.matches(shot)
                }

                else -> {
                    shot.nodes.filter { it.scrollable && !it.redacted }
                }
            }.filterNot(::automationNodeOffscreen)
        return containerPath?.let { path -> candidates.filter { anchor(it, index) == path } } ?: candidates
    }

    private fun inspectContent(
        shot: AutomationSnapshot,
        container: AutomationSnapshotNode,
        subtree: List<AutomationSnapshotNode>,
        matches: List<AutomationSnapshotNode>,
    ): ToolExecutorResult? {
        val tokens = subtree.mapTo(mutableSetOf()) { it.token }
        val found = matches.filter { it.token in tokens }
        val content = subtree.map { it.copy(token = "", parentToken = null) }
        return when {
            found.isNotEmpty() -> {
                receipt("target_found", shot, found)
            }

            until != null && shot.truncated -> {
                receipt("INCOMPLETE_OBSERVATION", shot, found, failed = true)
            }

            direction !in container.scrollDirections -> {
                if (steps >
                    0
                ) {
                    receipt("edge_reached")
                } else {
                    receipt("DIRECTION_UNAVAILABLE", shot, listOf(container), failed = true)
                }
            }

            previousContent == content -> {
                receipt("no_progress")
            }

            steps >= limit || (until != null && !Instant.now().isBefore(end)) -> {
                receipt("limit_reached")
            }

            else -> {
                previousContent = content
                fence(true) ?: dispatch(container)
            }
        }
    }

    private fun dispatch(container: AutomationSnapshotNode): ToolExecutorResult? {
        val request =
            AutomationNodeActionRequest(AutomationNodeAction.valueOf("SCROLL_${direction.name}"), container.token)
        val action =
            try {
                port.nodeAction(request)
            } catch (_: RuntimeException) {
                return unknown()
            }
        return if (action.status == AutomationActionStatus.SUCCEEDED) {
            steps++
            if (until ==
                null
            ) {
                receipt("step_completed")
            } else {
                awaitViewport(minOf(end, call.deadline, Instant.now().plusMillis(300)), steps) { fence(false) }
            }
        } else {
            val outcome = action.toToolOutcome() as ToolExecutorResult.Failed
            if (outcome.requiresReview ||
                !outcome.sideEffectFree
            ) {
                unknown()
            } else {
                failure(scopeStatus(action.status.name, steps))
            }
        }
    }

    private fun fence(mutate: Boolean): ToolExecutorResult? {
        val result =
            AutomationTermination.beforeDispatch(call, AutomationTermination.mutation, admitMutation = mutate)

        if (result == null || steps == 0) return result
        val detail = "steps=$steps; dispatch=sent; effect=partial"
        return when (result) {
            is ToolExecutorResult.CancelledWithEffectTruth -> {
                result.copy(
                    detail = "CANCELLED; $detail",
                    sideEffectFree = false,
                )
            }

            is ToolExecutorResult.TimedOutWithEffectTruth -> {
                result.copy(
                    detail = "TIMEOUT; $detail",
                    sideEffectFree = false,
                )
            }

            else -> {
                failure("DISPATCH_STOPPED")
            }
        }
    }

    private fun unknown() =
        ToolExecutorResult.Failed(
            "OUTCOME_UNKNOWN; steps=$steps; dispatch=unknown; effect=unknown; inspect current state without replay",
            requiresReview = true,
        )

    private fun failure(status: String) = receipt(status, failed = true)

    private fun receipt(
        reason: String,
        shot: AutomationSnapshot? = null,
        nodes: List<AutomationSnapshotNode> = emptyList(),
        failed: Boolean = false,
    ): ToolExecutorResult {
        val candidates = shot?.let { AutomationNodeRefs.publish(call, it, nodes.take(50)) }.orEmpty()
        val body =
            buildJsonObject {
                put("ok", !failed)
                put("steps", steps)
                put("dispatch", if (steps == 0) "none" else "sent")
                put(
                    "effect",
                    if (steps > 0 && failed) "partial" else "unverified",
                )
                put(if (failed) "status" else "stopReason", reason)
                put("candidates", JsonArray(candidates))
                put("observedMatches", nodes.size)
                put("hasMoreResults", nodes.size > candidates.size)
                if (failed) {
                    put(
                        "error",
                        buildJsonObject {
                            put("code", reason.substringBefore(":"))
                            put("message", "Scroll stopped at $steps completed steps: $reason")
                            put(
                                "recovery",
                                recovery(reason),
                            )
                        },
                    )
                }
                shot?.let { put("captureComplete", !it.truncated) }
            }
        return if (failed) ToolExecutorResult.FailedWithOutput(body) else ToolExecutorResult.Completed(body)
    }

    companion object {
        fun input() =
            with(AutomationToolSchemas) {
                obj(
                    mapOf(
                        "direction" to
                            choices(AutomationScrollDirection.entries.map { it.name.lowercase() }),
                        "container" to AutomationSelectors.nodeTargetSchema(),
                        "until" to AutomationSelectors.selectorSchema(),
                        "maxSteps" to integer(1, 50),
                        "timeoutMs" to integer(1, 60_000),
                    ),
                    listOf("direction"),
                )
            }

        fun output() =
            with(AutomationToolSchemas) {
                obj(
                    mapOf(
                        "ok" to bool(),
                        "dispatch" to str(8),
                        "effect" to str(16),
                        "steps" to integer(0, 50),
                        "stopReason" to str(32),
                        "status" to str(128),
                        "error" to
                            obj(
                                mapOf("code" to str(128), "message" to str(256), "recovery" to str(256)),
                                listOf("code", "message", "recovery"),
                            ),
                        "observedMatches" to integer(0),
                        "hasMoreResults" to bool(),
                        "captureComplete" to bool(),
                        "candidates" to array(AutomationNodeRefs.schema(), 50),
                    ),
                    listOf("ok", "steps", "dispatch", "effect", "candidates", "observedMatches"),
                )
            }
    }
}

// ScrollView acknowledges before its animated viewport and accessibility tree change.
// Only defer the next read. The observed tree still decides whether another step is allowed.
private fun awaitViewport(
    budget: Instant,
    steps: Int,
    stop: () -> ToolExecutorResult?,
): ToolExecutorResult? =
    try {
        var stopped = stop()
        while (stopped == null) {
            val remaining =
                java.time.Duration
                    .between(Instant.now(), budget)
                    .toMillis()
            if (remaining <= 0) break
            Thread.sleep(minOf(remaining, 25L))
            stopped = stop()
        }
        stopped
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        ToolExecutorResult.CancelledWithEffectTruth(
            "CANCELLED; steps=$steps; dispatch=sent; effect=partial",
            false,
            false,
        )
    }

// Tokens rotate across reads. Pin the selected window and container ancestry, not the first list on each page.
private fun ancestors(
    node: AutomationSnapshotNode,
    index: Map<String, AutomationSnapshotNode>,
) = generateSequence(node) { it.parentToken?.let(index::get) }.take(node.depth.coerceAtLeast(0) + 1)

private fun anchor(
    node: AutomationSnapshotNode,
    index: Map<String, AutomationSnapshotNode>,
): List<Any?> =
    ancestors(node, index)
        .flatMap {
            sequenceOf(it.className, it.viewId, it.bounds, it.contentDescription, it.text)
        }.toList()

private fun recovery(reason: String) =
    when (reason) {
        "DIRECTION_UNAVAILABLE" -> "Choose one of the directions advertised by the container."
        "AMBIGUOUS_TARGET" -> "Choose a container using a candidate ref or a narrower selector."
        "INCOMPLETE_OBSERVATION" -> "The capture cannot establish uniqueness or absence; inspect the visible screen."
        "SCOPE_REVOKED" -> "Check the session authorization before requesting another action."
        else -> "Observe the selected screen again before choosing a new action."
    }

private fun AutomationSnapshotNode.usableForScroll() = scrollable && !redacted && enabled

private fun scopeStatus(
    status: String,
    steps: Int,
) = when (status) {
    "TARGET_NOT_ALLOWLISTED", "NO_ACTIVE_SESSION", "SESSION_PAUSED" -> {
        if (steps >
            0
        ) {
            "SCOPE_REVOKED"
        } else {
            status
        }
    }

    "STALE_TOKEN", "TOKEN_UNKNOWN" -> {
        if (steps > 0) "TARGET_CHANGED" else "STALE_REF"
    }

    else -> {
        status
    }
}

private fun visibleSubtree(
    shot: AutomationSnapshot,
    index: Map<String, AutomationSnapshotNode>,
    container: AutomationSnapshotNode,
) = shot.nodes.filter { node ->
    ancestors(node, index).any { it.token == container.token } && !automationNodeOffscreen(node)
}
