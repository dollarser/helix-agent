package com.hilex.app.diagnostics

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Read one producer-measured interval from this observation only; never subtract archive timestamps. */
internal fun DiagnosticRecord.measuredToolDurationMs(): Long? {
    val field =
        when (event) {
            "tool.dispatch_started" -> "queueMs"
            "tool.authorization_decided" -> "approvalWaitMs"
            "tool.execution_finished" -> "durationMs"
            else -> return null
        }
    val metadata =
        try {
            Json.parseToJsonElement(body) as? JsonObject
        } catch (_: SerializationException) {
            null
        }
    val value = metadata?.get(field) as? JsonPrimitive
    return value?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 }
}
