package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.AutomationTermination
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationFindQuery
import com.hilex.extensions.mobileuse.automation.AutomationFinder
import com.hilex.extensions.mobileuse.automation.AutomationNodeAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeActionRequest
import com.hilex.extensions.mobileuse.automation.AutomationPrivilegedSelector
import com.hilex.extensions.mobileuse.automation.AutomationSnapshot
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotResult
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.extensions.mobileuse.automation.AutomationWaitCondition
import com.hilex.extensions.mobileuse.automation.AutomationWaitResult
import com.hilex.extensions.mobileuse.automation.AutomationWaitStatus
import com.hilex.extensions.mobileuse.automation.AutomationWaiter
import com.hilex.extensions.mobileuse.observedWaitSource
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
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
                ToolExecutorResult.Failed(
                    "TARGET_CHANGED: The observed package differs from the requested packageName. " +
                        "No click dispatched. Inspect the current display before choosing another action.",
                    sideEffectFree = true,
                )
            }

            else -> {
                val result = clickUnique(call, snapshot, query, preparation.pollCount)
                if (result is ToolExecutorResult.Completed) {
                    val output = result.output as kotlinx.serialization.json.JsonObject
                    val pkg = kotlinx.serialization.json.JsonPrimitive(snapshot.packageName)
                    result.withActionOutput(kotlinx.serialization.json.JsonObject(output + ("actionPackage" to pkg)))
                } else {
                    result
                }
            }
        }
    }

    private fun interruption(call: ExecutableToolCall): ToolExecutorResult? =
        when {
            call.cancel.isCancelled() -> AutomationTermination.observationCancelled
            !Instant.now().isBefore(call.deadline) -> AutomationTermination.deadlineBeforeDispatch
            else -> null
        }

    private fun prepareObservation(
        call: ExecutableToolCall,
        query: AutomationFindQuery,
        timeoutMillis: Int,
        pollMillis: Int,
    ): Preparation =
        if (timeoutMillis <= 0) {
            Preparation(observation = port.snapshot(), pollCount = 1)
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
            return Preparation(terminal = AutomationTermination.deadlineBeforeDispatch)
        }
        val waited =
            AutomationWaiter().waitFor(
                query = query,
                timeout = minOf(Duration.ofMillis(timeoutMillis.toLong()), available),
                pollInterval = Duration.ofMillis(pollMillis.toLong()),
                condition = AutomationWaitCondition.PRESENT,
                cancellationSource = call.cancel::observedWaitSource,
                snapshotProvider = port::snapshot,
            )
        return Preparation(
            observation = waited.observation,
            terminal = waitFailure(waited),
            pollCount = waited.pollCount,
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
                clickMatchMiss(
                    waitExpired = true,
                    pollCount = waited.pollCount,
                    finalCaptureTruncated = waited.observation?.snapshot?.truncated,
                )
            }

            else -> {
                null
            }
        }

    private fun clickUnique(
        call: ExecutableToolCall,
        snapshot: AutomationSnapshot,
        query: AutomationFindQuery,
        pollCount: Int,
    ): ToolExecutorResult {
        val matches = AutomationFinder.findAll(snapshot, query)
        val failure =
            when {
                matches == null -> {
                    clickMatchRefusal("INVALID_QUERY")
                }

                matches.isEmpty() -> {
                    clickMatchMiss(pollCount = pollCount, finalCaptureTruncated = snapshot.truncated)
                }

                matches.all(::automationNodeOffscreen) -> {
                    clickMatchRefusal(
                        "TARGET_OFFSCREEN: scroll a fresh scrollable container with ui_scroll, " +
                            "then observe again before clicking; do not guess coordinates.",
                    )
                }

                else -> {
                    null
                }
            }
        if (failure != null) return failure

        val nodeIndex = snapshot.nodes.associateBy { it.token }
        val targets =
            requireNotNull(matches)
                .map { automationClickTargetToken(it, nodeIndex) }
                .filter(String::isNotEmpty)
                .distinct()
        val background = port.usesBackgroundDisplay()
        return when {
            targets.size == 1 && snapshot.truncated -> clickMatchRefusal("INCOMPLETE_SNAPSHOT")
            targets.size == 1 -> clickResolvedTarget(call, targets.single(), background)
            background -> observedClickRefusal(matches, targets.map(nodeIndex::getValue))
            targets.isEmpty() -> clickMatchRefusal("TARGET_NOT_CLICKABLE")
            else -> clickMatchRefusal("TARGET_AMBIGUOUS")
        }
    }

    private fun clickResolvedTarget(
        call: ExecutableToolCall,
        token: String,
        background: Boolean,
    ): ToolExecutorResult {
        call.beginDeadlineEffect?.invoke()?.let { return it }
        val result = port.nodeAction(AutomationNodeActionRequest(AutomationNodeAction.CLICK, token))
        val tokenRefused =
            result.status == AutomationActionStatus.STALE_TOKEN || result.status == AutomationActionStatus.TOKEN_UNKNOWN
        return if (background && tokenRefused) {
            clickMatchRefusal(result.status.name).copy(auditDetail = result.clickAuditDetail)
        } else {
            result.toToolOutcome()
        }
    }

    private data class Preparation(
        val observation: AutomationSnapshotResult? = null,
        val terminal: ToolExecutorResult? = null,
        val pollCount: Int = 0,
    )
}

internal fun privilegedClickMatch(
    boundPort: AutomationToolPort,
    call: ExecutableToolCall,
    backend: String,
): ToolExecutorResult {
    val selector =
        AutomationPrivilegedSelector(
            requireNotNull(call.args["packageName"]?.jsonPrimitive?.contentOrNull),
            requireNotNull(call.args["viewId"]?.jsonPrimitive?.contentOrNull),
            requireNotNull(call.args["text"]?.jsonPrimitive?.contentOrNull),
        )
    call.beginDeadlineEffect?.invoke()?.let { return it }
    val result =
        when (backend) {
            "root" -> boundPort.rootClick(selector)
            "adb" -> boundPort.adbClick(selector)
            else -> boundPort.shizukuClick(selector)
        }
    return when (result.status) {
        AutomationActionStatus.TARGET_NOT_FOUND -> clickMatchMiss()
        AutomationActionStatus.TARGET_AMBIGUOUS -> clickMatchRefusal(result.status.name)
        else -> result.toToolOutcome()
    }
}
