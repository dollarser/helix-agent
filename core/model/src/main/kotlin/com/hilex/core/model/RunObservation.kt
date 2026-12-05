package com.hilex.core.model

import kotlinx.serialization.json.JsonObject

/** Local execution identities; never provider tool IDs, content or authorization inputs. */
data class RunLogScope(
    val sessionId: String,
    val turnId: String,
    val modelCallId: String? = null,
    val toolCallId: String? = null,
    val attempt: Int? = null,
    val toolName: String? = null,
    val operationClass: String? = null,
)

/** Producers construct metadata only at observation points. No observer result feeds execution. */
fun interface RunObservationSink {
    fun record(
        scope: RunLogScope,
        event: String,
        fields: JsonObject,
        failure: Boolean,
    )

    companion object {
        val NONE = RunObservationSink { _, _, _, _ -> }
    }
}

@Suppress("TooGenericExceptionCaught", "SwallowedException") // Optional telemetry cannot fail a business operation.
fun RunObservationSink.observe(
    scope: RunLogScope,
    event: String,
    fields: JsonObject = JsonObject(emptyMap()),
    failure: Boolean = false,
) {
    try {
        record(scope, event, fields, failure)
    } catch (_: Exception) {
        // The storage owner reports write failures; never retry an external operation to regenerate a log.
    }
}
