package com.hilex.core.agent

import com.hilex.core.model.RunLogScope
import com.hilex.core.model.RunObservationSink
import com.hilex.core.model.observe
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Observes a host stream collection, not an HTTP request hidden inside a gateway. */
internal suspend fun RunObservationSink.collectAttempt(
    scope: RunLogScope,
    stream: ModelStreamState,
    observation: ModelRequestObservation,
    summary: Boolean,
    collect: suspend () -> Unit,
) {
    observe(scope, "model.attempt_started", buildJsonObject { put("summary", summary) })
    var outcome = "INTERRUPTED"
    try {
        collect()
        val terminal = stream.terminal(false)
        outcome = terminal.errorCode ?: if (stream.completed) "COMPLETED" else "STREAM_ENDED"
    } catch (cancelled: CancellationException) {
        outcome = "CANCELLED"
        throw cancelled
    } finally {
        val timing = observation.finish(summary)
        stream.recordClientObservation(timing)
        val fields =
            buildJsonObject {
                timing.json().forEach { (key, value) -> put(key, value) }
                put("outcome", outcome)
                stream.lastReportedUsage?.let { usage ->
                    usage.inputTokens?.let { put("inputTokens", it) }
                    usage.outputTokens?.let { put("outputTokens", it) }
                    usage.cachedInputTokens?.let { put("cachedInputTokens", it) }
                    usage.cacheCreationInputTokens?.let { put("cacheCreationInputTokens", it) }
                }
                stream.failureDiagnostic?.let { diagnostic ->
                    put("stage", diagnostic.stage.name)
                    put("reason", diagnostic.reason.name)
                    diagnostic.httpStatus?.let { put("httpStatus", it) }
                }
            }
        observe(scope, "model.attempt_finished", fields, outcome !in setOf("COMPLETED", "STREAM_ENDED", "CANCELLED"))
    }
}
