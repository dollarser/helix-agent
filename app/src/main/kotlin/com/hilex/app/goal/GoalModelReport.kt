package com.hilex.app.goal

import com.hilex.core.storage.HelixStorage
import com.hilex.tools.framework.ToolJsonNumbers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal val REPORT_ACTIONS = setOf("complete", "in_progress", "blocked")

internal data class GoalModelReport(
    val callId: String,
    val status: String,
    val summary: String,
)

/** Only the last tool in this Turn can report completion; later actions invalidate earlier reports. */
@Suppress("ReturnCount") // Reject stale, unsuccessful or malformed reports before consumption.
internal fun HelixStorage.goalModelReport(turnId: String): GoalModelReport? {
    val call = toolCalls.listByTurn(turnId).lastOrNull() ?: return null
    if (call.name != "goal_update" || call.state != "COMPLETED") return null
    val result = toolResults.byToolCall(call.id) ?: return null
    if (result.status != "SUCCEEDED" || !result.verified) return null
    val binding = goalTurnBindings.byTurn(turnId) ?: return null
    val goalId = goalRuns.resolve(binding.runId).goalId
    val args = Json.parseToJsonElement(call.argsJson) as? JsonObject ?: return null
    return args.reportFor(call.id, goalId)
}

private fun JsonObject.reportFor(
    callId: String,
    goalId: String,
): GoalModelReport? {
    fun text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    val revision = ToolJsonNumbers.longOrNull(get("revision"))
    val status = text("action")?.takeIf { it in REPORT_ACTIONS }
    val summary = text("summary")?.takeIf { it.isNotBlank() && it.length <= 4096 }
    if (text("goal_id") != goalId || revision == null || revision < 0) return null
    return if (status != null && summary != null) GoalModelReport(callId, status, summary) else null
}
