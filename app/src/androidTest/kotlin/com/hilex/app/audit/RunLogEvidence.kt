package com.hilex.app.audit

import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.diagnostics.runObservationSink
import com.hilex.core.model.RunLogScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

internal data class RunLogEvidence(
    val event: String,
    val body: String,
    val modelCallId: String?,
)

internal fun runLog(filter: DiagnosticFilter): List<RunLogEvidence> {
    val records = mutableListOf<RunLogEvidence>()
    val gaps =
        DiagnosticArchives.export(filter) { line ->
            val row = Json.parseToJsonElement(line).jsonObject
            records +=
                RunLogEvidence(
                    row.getValue("event").jsonPrimitive.content,
                    row.getValue("body").jsonPrimitive.content,
                    row["modelCallId"]?.jsonPrimitive?.content,
                )
        }
    check(gaps.isEmpty()) { "Incomplete diagnostic log: $gaps" }
    return records
}

/** Exercise archive write, export and deletion for the session before testing its durable history. */
internal fun clearSessionRunLog(sessionId: String) {
    val scope = RunLogScope(sessionId, UUID.randomUUID().toString())
    val event = "fixture.history_before_clear"
    runObservationSink.record(scope, event, buildJsonObject {}, false)
    val filter = DiagnosticFilter(sessionId = sessionId)
    check(runLog(filter.copy(turnId = scope.turnId)).single().event == event)
    check(DiagnosticArchives.clear(filter) > 0)
    check(runLog(filter).isEmpty())
}
