package com.hilex.extensions.mobileuse.tools

import com.hilex.core.model.Clock
import com.hilex.extensions.mobileuse.automation.AutomationFindQuery
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotResult
import com.hilex.extensions.mobileuse.automation.AutomationSnapshotStatus
import com.hilex.extensions.mobileuse.automation.AutomationWaitCondition
import com.hilex.extensions.mobileuse.automation.AutomationWaitStatus
import com.hilex.extensions.mobileuse.automation.AutomationWaiter
import com.hilex.extensions.mobileuse.automation.WaitCancelSource
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CancellationException

/** A read after an attempted action reports current state independently of the action receipt. */
internal class AutomationPostActionObservation(
    private val capture: () -> AutomationSnapshotResult,
    private val encode: (AutomationSnapshotResult) -> JsonObject,
    private val now: () -> Instant = Instant::now,
    private val sleep: (Duration) -> Unit = { Thread.sleep(it.toMillis()) },
) {
    fun attach(
        result: ToolExecutorResult,
        call: ExecutableToolCall,
    ): ToolExecutorResult {
        if (result is ToolExecutorResult.Failed && result.requiresReview) {
            val read = observe(call)
            val fact = read.observation?.let { observedFact(call, it) }.orEmpty()
            return result.copy(detail = "${result.detail} Read-only observation: ${read.status}.$fact")
        }
        return if (result is ToolExecutorResult.Completed &&
            result.output.jsonObject["status"] == JsonPrimitive("DISPATCHED")
        ) {
            attachDispatched(result, call)
        } else {
            result
        }
    }

    private fun attachDispatched(
        result: ToolExecutorResult.Completed,
        call: ExecutableToolCall,
    ): ToolExecutorResult.Completed {
        val read = observe(call)
        val status = read.status
        val fields = result.output.jsonObject.toMutableMap()
        fields["observationStatus"] = JsonPrimitive(status)
        read.observation?.let { fields["observation"] = it }
        if (read.observation?.containsKey("nodes") == true) {
            fields["nextObservation"] =
                JsonPrimitive(
                    if (read.observation["truncated"]?.jsonPrimitive?.content == "true") {
                        "Observation incomplete. Use mobile_screen or mobile_find " +
                            "before absence, count or uniqueness claims."
                    } else {
                        "Read observation below; it may still be changing. Use fresh tokens; query again if needed."
                    },
                )
            fields["actionHint"] =
                JsonPrimitive(
                    "Input dispatched; effect UNVERIFIED. Read the attached observation and use fresh tokens. " +
                        "Loading may continue. Check completeness before absence/count claims. Never blindly replay. " +
                        "If the requested outcome is verified and the reusable route is new or changed, " +
                        "maintain the Markdown route using the file tools when permitted. Do not save private values.",
                )
        }
        return result.withActionOutput(JsonObject(fields))
    }

    private fun observedFact(
        call: ExecutableToolCall,
        observation: JsonObject,
    ): String {
        val nodes =
            observation["nodes"]?.jsonArray
                ?: return observation["status"]?.let { " Snapshot status ${it.jsonPrimitive.content}." }.orEmpty()
        val requestedText = call.args["value"]
        return when {
            call.toolName == AutomationTools.SET_TEXT && requestedText != null &&
                nodes.any { it.jsonObject["editableValue"] == requestedText } -> {
                " An observed editable field contains the requested value."
            }

            call.args["packageName"] != null && call.args["packageName"] == observation["packageName"] -> {
                " The requested package is visible."
            }

            else -> {
                observation["packageName"]?.let { " Observed package ${it.jsonPrimitive.content}." }.orEmpty()
            }
        }
    }

    private fun observe(call: ExecutableToolCall): ObservationRead {
        admission(call)?.let { return ObservationRead(it) }
        return try {
            val wait =
                AutomationWaiter(
                    object : Clock {
                        override fun now() = now.invoke()
                    },
                    sleep,
                ).waitFor(
                    query = AutomationFindQuery(),
                    timeout = minOf(Duration.ofSeconds(1), Duration.between(now(), call.deadline)),
                    pollInterval = Duration.ofMillis(50),
                    condition = AutomationWaitCondition.STABLE,
                    stableFor = Duration.ofMillis(200),
                    cancellationSource = {
                        WaitCancelSource.OBSERVATION_ADMISSION_STOPPED.takeIf { admission(call) != null }
                    },
                    snapshotProvider = capture,
                )
            val fresh = wait.observation
            val stopped = admission(call)
            if (stopped != null) {
                ObservationRead(stopped)
            } else {
                when {
                    wait.status == AutomationWaitStatus.CANCELLED -> {
                        ObservationRead("SKIPPED_CANCELLED")
                    }

                    fresh == null -> {
                        ObservationRead("UNAVAILABLE")
                    }

                    fresh.status != AutomationSnapshotStatus.SUCCESS -> {
                        ObservationRead("UNAVAILABLE", encode(fresh.copy(snapshot = null)))
                    }

                    fresh.pauseReason != null -> {
                        ObservationRead("UNAVAILABLE", encode(fresh.copy(snapshot = null)))
                    }

                    fresh.snapshot == null -> {
                        ObservationRead("UNAVAILABLE")
                    }

                    wait.status in setOf(AutomationWaitStatus.TIMED_OUT, AutomationWaitStatus.INCOMPLETE_SNAPSHOT) -> {
                        ObservationRead("UNSETTLED", bounded(encode(fresh)))
                    }

                    wait.status != AutomationWaitStatus.STABLE -> {
                        ObservationRead("UNAVAILABLE")
                    }

                    else -> {
                        ObservationRead("ATTACHED", bounded(encode(fresh)))
                    }
                }
            }
        } catch (_: CancellationException) {
            // Only the optional read was cancelled, after a known input acknowledgement.
            ObservationRead("SKIPPED_CANCELLED")
        } catch (_: RuntimeException) {
            // The input acknowledgement remains true; there is no successful observation.
            ObservationRead("UNAVAILABLE")
        }
    }

    private data class ObservationRead(
        val status: String,
        val observation: JsonObject? = null,
    )

    private fun admission(call: ExecutableToolCall): String? =
        when {
            call.cancel.isCancelled() -> "SKIPPED_CANCELLED"
            !now().isBefore(call.deadline) -> "SKIPPED_DEADLINE"
            else -> null
        }

    private fun bounded(observation: JsonObject): JsonObject {
        val nodes = observation["nodes"]?.jsonArray ?: return observation
        var bytes = 0
        val selected =
            nodes.take(MAX_NODES).takeWhile {
                bytes += it.toString().toByteArray(Charsets.UTF_8).size + 1
                bytes <= MAX_NODE_BYTES
            }
        return if (selected.size == nodes.size) {
            observation
        } else {
            JsonObject(
                observation +
                    mapOf(
                        "nodes" to JsonArray(selected),
                        "returnedNodeCount" to JsonPrimitive(selected.size),
                        "truncated" to JsonPrimitive(true),
                        "truncationReasons" to
                            JsonArray(
                                (observation["truncationReasons"]?.jsonArray.orEmpty() + JsonPrimitive("OUTPUT_LIMIT"))
                                    .distinct(),
                            ),
                        "recoveryHint" to
                            JsonPrimitive(
                                "Post-action output is limited to 32 nodes / 12 KiB. " +
                                    "Use mobile_screen for a wider view or mobile_find for a target; " +
                                    "check completeness before absence/count/uniqueness claims. " +
                                    "New reads replace these tokens. " +
                                    observation["recoveryHint"]
                                        ?.jsonPrimitive
                                        ?.content
                                        .orEmpty()
                                        .take(300),
                            ),
                    ),
            )
        }
    }

    companion object {
        val STATUSES = listOf("ATTACHED", "UNAVAILABLE", "UNSETTLED", "SKIPPED_CANCELLED", "SKIPPED_DEADLINE")
        private const val MAX_NODES = 32
        private const val MAX_NODE_BYTES = 12 * 1024
    }
}

internal fun shouldObserveAfter(
    name: String,
    args: JsonObject,
): Boolean =
    (
        name in
            setOf(
                AutomationTools.CLICK,
                AutomationTools.LONG_PRESS,
                AutomationTools.SET_TEXT,
                AutomationTools.SET_VALUE,
                AutomationTools.IME_ACTION,
            ) &&
            args["after"]?.jsonPrimitive?.content == "snapshot"
    )
