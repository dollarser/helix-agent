package com.hilex.app.proot

import android.os.SystemClock
import com.hilex.app.diagnostics.runObservationSink
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.RunLogScope
import com.hilex.core.model.observe
import com.hilex.core.storage.HelixStorage
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ExecutionOwnership
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.UUID

/**
 * Explicit USER recovery, not a model ToolCall. Only fixed original-call arguments reach the
 * shared host registry; model entry points continue through the Dispatcher.
 */
internal class DetachedJobUserActions(
    private val storage: HelixStorage,
    private val ownership: ExecutionOwnership,
    private val executors: Map<BackgroundJobAction, ToolExecutor>,
    private val observations: com.hilex.tools.framework.JobObservationService,
) {
    fun isLaunchWaiting(job: BackgroundJobUi): Boolean {
        val call = storage.toolCalls.byTurnAndCallId(job.turnId, job.callId) ?: return false
        val mode = (Json.parseToJsonElement(call.argsJson) as? JsonObject)?.get("waitMode") as? JsonPrimitive
        return call.name == DetachedJobTools.START && call.state == "RUNNING" && mode?.content == "AUTO" &&
            observations.isOriginalLaunchWaiting(job.sessionId, job.callId)
    }

    fun perform(
        job: BackgroundJobUi,
        action: BackgroundJobAction,
        cancelled: () -> Boolean,
    ): BackgroundJobActionOutcome {
        val binding = ProotJobBindingStore(storage).resolveDetached(job.sessionId, job.callId)
        check(binding.turnId == job.turnId) { "Original Job turn changed" }
        check(storage.toolCalls.byTurnAndCallId(job.turnId, job.callId)?.name == DetachedJobTools.START)
        val id = UUID.randomUUID().toString()
        observeAction(id, job, action, "REQUESTED")
        val result =
            try {
                execute(id, job, action, cancelled)
            } catch (_: Exception) {
                BackgroundJobActionOutcome.FAILED
            }
        observeAction("$id-result", job, action, result.name)
        return result
    }

    private fun execute(
        id: String,
        job: BackgroundJobUi,
        action: BackgroundJobAction,
        cancelled: () -> Boolean,
    ): BackgroundJobActionOutcome =
        when (action) {
            BackgroundJobAction.BACKGROUND -> {
                if (isLaunchWaiting(job) && observations.stopWaiting(job.sessionId, job.callId)) {
                    BackgroundJobActionOutcome.WAIT_STOPPED
                } else {
                    BackgroundJobActionOutcome.NOT_WAITING
                }
            }

            BackgroundJobAction.STOP_WAITING -> {
                if (observations.stopWaitingForJob(job.sessionId, job.callId)) {
                    BackgroundJobActionOutcome.WAIT_STOPPED
                } else {
                    BackgroundJobActionOutcome.NOT_WAITING
                }
            }

            BackgroundJobAction.QUERY -> {
                val call = call(id, job, action, cancelled)
                try {
                    outcome(action, observations.statusForUser(call).get(16, java.util.concurrent.TimeUnit.SECONDS))
                } finally {
                    observations.stopWaiting(job.sessionId, call.toolCallId)
                }
            }

            else -> {
                outcome(action, ownership.guard(executors.getValue(action)).execute(call(id, job, action, cancelled)))
            }
        }

    private fun call(
        id: String,
        job: BackgroundJobUi,
        action: BackgroundJobAction,
        cancelled: () -> Boolean,
    ): ExecutableToolCall {
        val deadline = SystemClock.elapsedRealtime() + ACTION_LIMIT_MS
        val name =
            when (action) {
                BackgroundJobAction.QUERY -> {
                    DetachedJobTools.STATUS
                }

                BackgroundJobAction.STOP_WAITING, BackgroundJobAction.BACKGROUND -> {
                    error("Stop-wait is a local observer command")
                }

                BackgroundJobAction.CANCEL -> {
                    DetachedJobTools.CANCEL
                }

                BackgroundJobAction.COLLECT -> {
                    DetachedJobTools.COLLECT
                }
            }
        return ExecutableToolCall(
            "user-job-$id",
            name,
            "1",
            buildJsonObject { put("originalCallId", job.callId) },
            ExecutionTargetType.LOCAL_PROOT,
            Instant.now().plusMillis(ACTION_LIMIT_MS),
            object : CancelSignal {
                override fun isCancelled() = cancelled() || SystemClock.elapsedRealtime() >= deadline
            },
            job.sessionId,
            job.turnId,
        )
    }

    private fun outcome(
        action: BackgroundJobAction,
        result: ToolExecutorResult,
    ): BackgroundJobActionOutcome {
        val output =
            (result as? ToolExecutorResult.Completed)?.output as? JsonObject
        if (output == null) {
            val detail = (result as? ToolExecutorResult.Failed)?.detail.orEmpty()
            return when {
                detail.startsWith("JOB_REBOOT_REQUIRED:") -> BackgroundJobActionOutcome.REBOOT_REQUIRED
                detail.startsWith("JOB_REQUIRES_REVIEW:") -> BackgroundJobActionOutcome.REVIEW_REQUIRED
                detail.startsWith("EXECUTION_BUSY:") -> BackgroundJobActionOutcome.BUSY
                else -> BackgroundJobActionOutcome.FAILED
            }
        }
        return when ((output["reason"] as? JsonPrimitive)?.content) {
            "OBSERVATION_BUSY" -> BackgroundJobActionOutcome.BUSY
            "SOURCE_UNAVAILABLE", "WAIT_EXPIRED" -> BackgroundJobActionOutcome.FAILED
            "REVIEW_REQUIRED" -> BackgroundJobActionOutcome.REVIEW_REQUIRED
            else -> executionOutcome(action, output)
        }
    }

    private fun executionOutcome(
        action: BackgroundJobAction,
        output: JsonObject,
    ): BackgroundJobActionOutcome {
        val state = (output["state"] as? JsonPrimitive)?.content
        return when {
            action == BackgroundJobAction.COLLECT &&
                (output["settlementPending"] as? JsonPrimitive)?.content == "false" -> {
                if ((output["evidenceMissing"] as? JsonPrimitive)?.content == "true") {
                    BackgroundJobActionOutcome.MISSING_RESULT_SETTLED
                } else {
                    BackgroundJobActionOutcome.SETTLED
                }
            }

            state == "ORPHANED" -> {
                BackgroundJobActionOutcome.REVIEW_REQUIRED
            }

            state == null -> {
                BackgroundJobActionOutcome.FAILED
            }

            state !in setOf("RUNNING", "PENDING") -> {
                BackgroundJobActionOutcome.TERMINAL_PENDING
            }

            action == BackgroundJobAction.CANCEL -> {
                BackgroundJobActionOutcome.STOP_REQUESTED
            }

            else -> {
                BackgroundJobActionOutcome.ACTIVE
            }
        }
    }

    private fun observeAction(
        id: String,
        job: BackgroundJobUi,
        action: BackgroundJobAction,
        result: String,
    ) {
        runObservationSink.observe(
            RunLogScope(job.sessionId, job.turnId, toolCallId = job.callId),
            "proot.job_user_action",
            buildJsonObject {
                put("actionId", id)
                put("actor", "user")
                put("action", action.name)
                put("result", result)
            },
        )
    }

    private companion object {
        const val ACTION_LIMIT_MS = 120_000L
    }
}
