package com.hilex.app.diagnostics

import android.util.Log
import com.hilex.core.storage.repository.AuthorizationChange
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

private val toolIdentity = Regex("[A-Za-z0-9_.:-]{1,128}")

internal fun recordAuthorizationChange(change: AuthorizationChange) {
    try {
        val fields =
            change.fields.filter { (key, value) ->
                val text = value.jsonPrimitive.content
                when (key) {
                    "binding", "sourceSessionId", "targetSessionId" -> DiagnosticContext.ID.matches(text)
                    "toolName" -> toolIdentity.matches(text)
                    else -> true // All remaining producer fields are host constants, enums, booleans or integers.
                }
            }
        DiagnosticArchives.record(
            DiagnosticKind.LOG,
            change.event,
            JsonObject(fields).toString(),
            observedAt = change.changedAt,
            context = DiagnosticContext(sessionId = change.sessionId?.takeIf(DiagnosticContext.ID::matches)),
        )
    } catch (failure: IllegalArgumentException) {
        // The authoritative permission write has already committed.
        Log.w("HelixDiagnostics", "Authorization observation unavailable (${failure.javaClass.simpleName})")
    }
}
