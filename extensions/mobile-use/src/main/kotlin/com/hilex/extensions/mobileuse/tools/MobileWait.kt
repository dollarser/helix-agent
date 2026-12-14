package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.AutomationTermination
import com.hilex.extensions.mobileuse.automation.AutomationFindQuery
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotResult
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotStatus
import com.hilex.extensions.mobileuse.automation.AutomationToolPort
import com.hilex.extensions.mobileuse.automation.AutomationWaitCondition
import com.hilex.extensions.mobileuse.automation.AutomationWaitResult
import com.hilex.extensions.mobileuse.automation.AutomationWaitStatus
import com.hilex.extensions.mobileuse.automation.AutomationWaiter
import com.hilex.extensions.mobileuse.observedWaitSource
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolJsonNumbers
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant

internal fun choices(names: List<String>) =
    JsonObject(AutomationToolSchemas.str(32) + ("enum" to JsonArray(names.map(::JsonPrimitive))))

internal fun JsonObject.bound(
    key: String,
    default: Int,
    range: IntRange,
): Int =
    get(key)?.let {
        requireNotNull(ToolJsonNumbers.intOrNull(it)?.takeIf(range::contains)) { "INVALID_ARGUMENT: $key" }
    } ?: default

internal object MobileWait {
    fun input() =
        with(AutomationToolSchemas) {
            obj(
                mapOf(
                    "condition" to choices(listOf("present", "absent")),
                    "selector" to AutomationSelectors.selectorSchema(),
                    "package" to str(255),
                    "timeoutMs" to integer(1, 60_000),
                ),
                listOf("condition"),
            )
        }

    fun output(snapshot: JsonObject) =
        with(AutomationToolSchemas) {
            obj(
                mapOf(
                    "condition" to str(8),
                    "elapsedMs" to integer(0),
                    "status" to str(64),
                    "observation" to snapshot,
                    "evidence" to
                        obj(
                            mapOf(
                                "polls" to integer(0),
                                "matches" to integer(0),
                                "windowVisible" to bool(),
                                "captureComplete" to bool(),
                            ),
                            listOf("polls"),
                        ),
                ),
                listOf("status", "condition", "elapsedMs", "evidence"),
            )
        }

    fun execute(
        call: ExecutableToolCall,
        port: AutomationToolPort,
        render: (AutomationSnapshotResult) -> JsonObject,
    ): ToolExecutorResult {
        val target = parse(call)
        val start = System.nanoTime()
        val requested = Duration.ofMillis(call.args.bound("timeoutMs", 2000, 1..60_000).toLong())
        val available = Duration.between(Instant.now(), call.deadline)
        if (available <= Duration.ZERO) return AutomationTermination.expiredWait()
        val waiter =
            AutomationWaiter(
                selector =
                    target.selector?.let { query ->
                        { snapshot -> query.matches(snapshot).filterNot(::automationNodeOffscreen) }
                    },
            )
        val result =
            waiter.waitFor(
                AutomationFindQuery(packageName = target.pkg),
                minOf(available, requested),
                Duration.ofMillis(100),
                target.condition,
                cancellationSource = call.cancel::observedWaitSource,
                snapshotProvider = port::snapshot,
            )
        return when (result.status) {
            AutomationWaitStatus.CANCELLED -> {
                AutomationTermination.cancelledWait(result)
            }

            AutomationWaitStatus.FOUND, AutomationWaitStatus.ABSENT -> {
                ToolExecutorResult.Completed(target.receipt(result, start, render))
            }

            else -> {
                val audit =
                    if (result.status == AutomationWaitStatus.TIMED_OUT) {
                        AutomationTermination.waitAudit(
                            if (available <=
                                requested
                            ) {
                                "CALL_DEADLINE_BUDGET"
                            } else {
                                "WAIT_TIMEOUT"
                            },
                            result.pollCount,
                        )
                    } else {
                        null
                    }
                ToolExecutorResult.FailedWithOutput(target.receipt(result, start, render), auditDetail = audit)
            }
        }
    }

    private fun parse(call: ExecutableToolCall): WaitTarget {
        val condition =
            when (call.args["condition"]?.jsonPrimitive?.content) {
                "present" -> AutomationWaitCondition.PRESENT
                "absent" -> AutomationWaitCondition.ABSENT
                else -> throw IllegalArgumentException("INVALID_CONDITION: expected present or absent")
            }
        val selector = (call.args["selector"] as? JsonObject)?.let { AutomationSelectors.parse(it, call) }
        val pkg = call.args["package"]?.jsonPrimitive?.content ?: selector?.attributes?.get("package")
        require(selector != null || (!pkg.isNullOrBlank() && condition == AutomationWaitCondition.PRESENT)) {
            "INVALID_CONDITION: provide a selector, or package for present"
        }
        require(
            selector?.attributes?.get("package")?.let { it == pkg } != false,
        ) { "INVALID_CONDITION: conflicting package" }
        return WaitTarget(condition, selector, pkg)
    }
}

private data class WaitTarget(
    val condition: AutomationWaitCondition,
    val selector: AutomationSelectors.Selector?,
    val pkg: String?,
) {
    fun receipt(
        result: AutomationWaitResult,
        start: Long,
        render: (AutomationSnapshotResult) -> JsonObject,
    ): JsonObject {
        val observation =
            result.observation?.let { read ->
                if (read.status != AutomationSnapshotStatus.SUCCESS || read.pauseReason != null) {
                    read.copy(snapshot = null, targetPackage = read.targetPackage?.takeIf { pkg == null || pkg == it })
                } else {
                    read
                }
            }
        val status =
            when (result.status) {
                AutomationWaitStatus.INCOMPLETE_SNAPSHOT -> {
                    "INCOMPLETE_OBSERVATION"
                }

                AutomationWaitStatus.TIMED_OUT -> {
                    "WAIT_TIMEOUT"
                }

                AutomationWaitStatus.SNAPSHOT_REFUSED -> {
                    observation
                        ?.status
                        ?.takeUnless {
                            it ==
                                AutomationSnapshotStatus.SUCCESS
                        }?.name
                        ?: "INCOMPLETE_OBSERVATION"
                }

                else -> {
                    result.status.name
                }
            }
        return buildJsonObject {
            put("status", status)
            put("condition", condition.name.lowercase())
            put("elapsedMs", (System.nanoTime() - start) / 1_000_000)
            put(
                "evidence",
                buildJsonObject {
                    put("polls", result.pollCount)
                    result.matchCount?.let { put("matches", it) }
                    observation?.snapshot?.let { shot ->
                        put("captureComplete", !shot.truncated)
                        if (pkg != null) put("windowVisible", shot.packageName == pkg)
                    }
                },
            )
            observation?.let { put("observation", render(it)) }
        }
    }
}
