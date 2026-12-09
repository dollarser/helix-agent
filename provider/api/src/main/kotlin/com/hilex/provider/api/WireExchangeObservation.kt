package com.hilex.provider.api

import com.hilex.core.model.ModelEvent
import com.hilex.core.model.RunLogScope
import com.hilex.core.model.RunObservationSink
import com.hilex.core.model.observe
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** A host-owned correlation context, never serialized into the provider request or headers. */
public class WireExchangeObservation(
    private val scope: RunLogScope,
    private val sink: RunObservationSink,
) : AbstractCoroutineContextElement(Key) {
    public companion object Key : CoroutineContext.Key<WireExchangeObservation>

    internal suspend fun exchange(
        number: Int,
        evidence: WireFailureEvidence,
        publish: suspend (ModelEvent) -> Unit,
        execute: suspend (suspend (ModelEvent) -> Unit) -> ModelEvent.Error?,
    ): ModelEvent.Error? {
        sink.observe(scope, "model.exchange_started", buildJsonObject { put("exchange", number) })
        val start = System.nanoTime()
        var outcome = "INTERRUPTED"
        var error: ModelEvent.Error? = null
        var usage: ModelEvent.Usage? = null
        try {
            val returned =
                execute { event ->
                    when (event) {
                        is ModelEvent.Error -> error = event
                        is ModelEvent.Usage -> usage = event
                        else -> Unit
                    }
                    publish(event)
                }
            error = returned ?: error
            outcome = error?.code?.name ?: "RESPONSE_READ"
            return returned
        } catch (cancelled: CancellationException) {
            outcome = "CANCELLED"
            throw cancelled
        } finally {
            sink.observe(
                scope,
                "model.exchange_finished",
                buildJsonObject {
                    put("exchange", number)
                    put("outcome", outcome)
                    put("durationMs", (System.nanoTime() - start).coerceAtLeast(0L) / 1_000_000)
                    evidence.response?.let { put("httpStatus", it.status) }
                    error?.diagnostic?.let {
                        put("stage", it.stage.name)
                        put("reason", it.reason.name)
                    }
                    usage?.let { putUsage(it) }
                },
                failure = error != null || outcome == "INTERRUPTED",
            )
        }
    }

    private fun JsonObjectBuilder.putUsage(usage: ModelEvent.Usage) {
        usage.inputTokens?.let { put("inputTokens", it) }
        usage.outputTokens?.let { put("outputTokens", it) }
        usage.cachedInputTokens?.let { put("cachedInputTokens", it) }
        usage.cacheCreationInputTokens?.let { put("cacheCreationInputTokens", it) }
    }
}
