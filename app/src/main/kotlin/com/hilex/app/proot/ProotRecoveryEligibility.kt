package com.hilex.app.proot

import com.hilex.core.model.ToolCallState
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.feature.conversation.presentation.isBackgroundBash
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Read-only reconciliation is available only after the owning execution has stopped. */
internal fun prootRecoveryEligible(
    turnState: String,
    callState: String,
): Boolean =
    when (turnState) {
        "INTERRUPTED" -> callState in setOf("INTERRUPTED", "NEEDS_REVIEW")
        "FAILED" -> callState == "NEEDS_REVIEW"
        TurnState.COMPLETED.name -> callState == ToolCallState.COMPLETED.name
        else -> false
    }

/** Foreground reconciliation must never query or stop a detached job. */
internal fun HelixStorage.isForegroundProotCall(call: ToolCallEntity): Boolean {
    if (call.name !in setOf("bash", "skills_run") || isBackgroundBash(call.name, call.argsJson)) return false
    val job = runtimeJobs.proot(call.callId)
    return when {
        job == null -> {
            true
        }

        job.turnId != call.turnId -> {
            false
        }

        else -> {
            val binding = runCatching { Json.parseToJsonElement(job.binding) as? JsonObject }.getOrNull()
            binding != null && "executionMode" !in binding
        }
    }
}
