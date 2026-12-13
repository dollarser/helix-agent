package com.hilex.feature.conversation.presentation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** A prior host tool observation, never a claim that its connection/display is still alive. */
data class ToolObservationPresentation(
    val background: Boolean,
    val packageName: String,
    val unsettled: Boolean,
)

@Suppress("ReturnCount") // Malformed or absent evidence never becomes a current target.
fun toolObservationPresentation(row: ToolTimelineRow): ToolObservationPresentation? {
    if (row.toolName != "mobile_screen") return null
    val body = observationBody(row) ?: return null
    val display = (body["displayId"] as? JsonPrimitive)?.intOrNull ?: return null
    val route = (body["executionDisplay"] as? JsonPrimitive)?.contentOrNull
    if (display < 0 || route != if (display == 0) "main" else "background") return null
    val target = (body["packageName"] as? JsonPrimitive)?.contentOrNull ?: return null
    if (!target.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) return null
    return ToolObservationPresentation(display != 0, target, false)
}

fun toolHasUnsettledObservation(row: ToolTimelineRow): Boolean {
    if (row.toolName !in setOf("ui_set_text", "ui_scroll")) return false
    return (observationBody(row)?.get("observationStatus") as? JsonPrimitive)?.contentOrNull == "UNSETTLED"
}

private fun observationBody(row: ToolTimelineRow): JsonObject? =
    try {
        row.resultSummary?.let { Json.parseToJsonElement(it) as? JsonObject }
    } catch (_: IllegalArgumentException) {
        null
    }
