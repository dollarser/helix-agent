package com.hilex.app.audit

import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticContext
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.diagnostics.DiagnosticKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** Export flushes this process's queued observations. Never treat an unreadable range as an absent dispatch. */
internal fun dispatchLog(
    callId: String,
    turnId: String? = null,
): List<DispatchLogEvidence> {
    val filter = DiagnosticFilter(source = "tool", toolCallId = callId, turnId = turnId)
    val records = diagnosticLines(filter).map { DispatchLogEvidence(Json.parseToJsonElement(it).jsonObject) }
    return records.sortedWith(
        compareBy({ it.time }, {
            it.record
                .getValue("processSequence")
                .jsonPrimitive.long
        }),
    )
}

internal class DispatchLogEvidence(
    val record: JsonObject,
) {
    val event = record.getValue("event").jsonPrimitive.content
    val callId = record.getValue("toolCallId").jsonPrimitive.content
    val time = record.getValue("createdAt").jsonPrimitive.long
    val body = Json.parseToJsonElement(record.getValue("body").jsonPrimitive.content).jsonObject
    val terminal get() = event == "tool.execution_finished" || event == "tool.dispatch_finished"
    val code get() = body.getValue("resultCode").jsonPrimitive.content
}

internal fun diagnosticLines(filter: DiagnosticFilter): List<String> =
    buildList {
        val gaps = DiagnosticArchives.export(filter) { add(it) }
        check(gaps.isEmpty()) { "Incomplete diagnostic evidence: $gaps" }
    }

/** Seed a real observation and verify its persisted body before using it as a negative control. */
internal fun fixtureToolObservation(
    context: DiagnosticContext,
    event: String,
    body: String,
): DiagnosticFilter {
    val owner =
        java.util.UUID
            .randomUUID()
            .toString()
    DiagnosticArchives.record(DiagnosticKind.LOG, event, body, owner, context = context)
    val filter = DiagnosticFilter(owner = owner, event = event, toolCallId = context.toolCallId)
    val row = Json.parseToJsonElement(diagnosticLines(filter).single()).jsonObject
    check(row.getValue("body").jsonPrimitive.content == body)
    return filter
}
