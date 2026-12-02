package com.helix.extensions.mobileuse.tools

import com.helix.extensions.mobileuse.AutomationTermination
import com.helix.extensions.mobileuse.automation.AutomationActionResult
import com.helix.extensions.mobileuse.automation.AutomationActionStatus
import com.helix.extensions.mobileuse.automation.AutomationFindQuery
import com.helix.extensions.mobileuse.automation.AutomationFinder
import com.helix.extensions.mobileuse.automation.AutomationNodeAction
import com.helix.extensions.mobileuse.automation.AutomationNodeActionRequest
import com.helix.extensions.mobileuse.automation.AutomationSnapshot
import com.helix.extensions.mobileuse.automation.AutomationSnapshotResult
import com.helix.extensions.mobileuse.automation.AutomationToolPort
import com.helix.extensions.mobileuse.automation.AutomationWaitCondition
import com.helix.extensions.mobileuse.automation.AutomationWaitResult
import com.helix.extensions.mobileuse.automation.AutomationWaitStatus
import com.helix.extensions.mobileuse.automation.AutomationWaiter
import com.helix.tools.framework.ExecutableToolCall
import com.helix.tools.framework.ToolExecutorResult
import java.time.Duration
import java.time.Instant

internal class AutomationClickMatchExecutor(
    private val port: AutomationToolPort,
) {
    fun execute(
        call: ExecutableToolCall,
        query: AutomationFindQuery,
        timeoutMillis: Int,
        pollMillis: Int,
        packageName: String? = null,
    ): ToolExecutorResult {
        val initial = interruption(call)
        if (initial != null) return initial
        val preparation = prepareObservation(call, query, timeoutMillis, pollMillis)
        val observation = preparation.observation
        val snapshot = observation?.snapshot
        return interruption(call) ?: when {
            preparation.terminal != null -> {
                preparation.terminal
            }

            observation == null -> {
                clickMatchRefusal("TARGET_NOT_FOUND")
            }

            snapshot == null -> {
                clickMatchRefusal(observation.status.name)
            }

            packageName != null && snapshot.packageName != packageName -> {
                AutomationActionResult(AutomationActionStatus.TARGET_CHANGED).toToolOutcome()
            }

            else -> {
                val result = clickUnique(snapshot, query)
                if (result is ToolExecutorResult.Completed) {
                    val output = result.output as kotlinx.serialization.json.JsonObject
                    val pkg = kotlinx.serialization.json.JsonPrimitive(snapshot.packageName)
                    result.copy(output = kotlinx.serialization.json.JsonObject(output + ("actionPackage" to pkg)))
                } else {
                    result
                }
            }
        }
    }

    private fun interruption(call: ExecutableToolCall): ToolExecutorResult? =
        when {
            call.cancel.isCancelled() -> AutomationTermination.observationCancelled
            !Instant.now().isBefore(call.deadline) -> AutomationTermination.observationTimedOut
            else -> null
        }

    private fun prepareObservation(
        call: ExecutableToolCall,
        query: AutomationFindQuery,
        timeoutMillis: Int,
        pollMillis: Int,
    ): Preparation =
        if (timeoutMillis <= 0) {
            Preparation(observation = port.snapshot())
        } else {
            waitForObservation(call, query, timeoutMillis, pollMillis)
        }

    private fun waitForObservation(
        call: ExecutableToolCall,
        query: AutomationFindQuery,
        timeoutMillis: Int,
        pollMillis: Int,
    ): Preparation {
        val available = Duration.between(Instant.now(), call.deadline)
        if (available.isNegative || available.isZero) {
            return Preparation(terminal = AutomationTermination.observationTimedOut)
        }
        val waited =
            AutomationWaiter().waitFor(
                query = query,
                timeout = minOf(Duration.ofMillis(timeoutMillis.toLong()), available),
                pollInterval = Duration.ofMillis(pollMillis.toLong()),
                condition = AutomationWaitCondition.PRESENT,
                cancelled = { call.cancel.isCancelled() },
                snapshotProvider = port::snapshot,
            )
        return Preparation(
            observation = waited.observation,
            terminal = waitFailure(waited),
        )
    }

    private fun waitFailure(waited: AutomationWaitResult): ToolExecutorResult? =
        when (waited.status) {
            AutomationWaitStatus.CANCELLED -> {
                AutomationTermination.observationCancelled
            }

            AutomationWaitStatus.INVALID_ARGUMENT -> {
                ToolExecutorResult.Failed("AUTOMATION_ARGUMENT_INVALID", sideEffectFree = true)
            }

            AutomationWaitStatus.SNAPSHOT_REFUSED -> {
                clickMatchRefusal(waited.observation?.status?.name ?: waited.status.name)
            }

            AutomationWaitStatus.TIMED_OUT -> {
                clickMatchRefusal("TARGET_NOT_FOUND")
            }

            else -> {
                null
            }
        }

    private fun clickUnique(
        snapshot: AutomationSnapshot,
        query: AutomationFindQuery,
    ): ToolExecutorResult {
        val matches = AutomationFinder.findAll(snapshot, query)
        val failure =
            when {
                matches == null -> {
                    "INVALID_QUERY"
                }

                matches.isEmpty() -> {
                    "TARGET_NOT_FOUND"
                }

                matches.all(::automationNodeOffscreen) -> {
                    "TARGET_OFFSCREEN: scroll a fresh scrollable container with ui_scroll, " +
                        "then observe again before clicking; do not guess coordinates."
                }

                else -> {
                    null
                }
            }
        if (failure != null) return clickMatchRefusal(failure)

        val nodeIndex = snapshot.nodes.associateBy { it.token }
        val targets =
            requireNotNull(matches)
                .map { automationClickTargetToken(it, nodeIndex) }
                .filter(String::isNotEmpty)
                .distinct()
        val background = port.usesBackgroundDisplay()
        return when {
            targets.size == 1 -> clickResolvedTarget(targets.single(), background)
            background -> observedClickRefusal(matches, targets.map(nodeIndex::getValue))
            targets.isEmpty() -> clickMatchRefusal("TARGET_NOT_CLICKABLE")
            else -> clickMatchRefusal("TARGET_AMBIGUOUS")
        }
    }

    private fun clickResolvedTarget(
        token: String,
        background: Boolean,
    ): ToolExecutorResult {
        val result = port.nodeAction(AutomationNodeActionRequest(AutomationNodeAction.CLICK, token))
        val tokenRefused =
            result.status == AutomationActionStatus.STALE_TOKEN || result.status == AutomationActionStatus.TOKEN_UNKNOWN
        return if (background && tokenRefused) {
            clickMatchRefusal(result.status.name)
        } else {
            result.toToolOutcome()
        }
    }

    private data class Preparation(
        val observation: AutomationSnapshotResult? = null,
        val terminal: ToolExecutorResult? = null,
    )
}
