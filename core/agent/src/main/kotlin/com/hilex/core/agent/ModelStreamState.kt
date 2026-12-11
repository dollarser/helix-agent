package com.hilex.core.agent

import com.hilex.core.model.ModelEvent
import com.hilex.core.model.Sha256
import com.hilex.core.model.TurnState

/**
 * Pure working state for one provider stream.
 *
 * Input is the provider-neutral [ModelEvent] contract. The class only accumulates bounded
 * stream facts and decides a terminal outcome as a STABLE code — it never produces a
 * user-visible string (HXA-069: the label is resolved to the current locale by the
 * Android-side application adapter). It never writes Room, publishes UI state, dispatches
 * tools, or grants authority.
 */
class ModelStreamState(
    private val maxToolArgumentsChars: Int = MAX_TOOL_ARGUMENTS_CHARS,
    private val maxAggregateToolArgumentsChars: Int = MAX_AGGREGATE_TOOL_ARGUMENTS_CHARS,
    private val maxTextChars: Int = MAX_MODEL_TEXT_CHARS,
    private val maxToolCalls: Int = MAX_MODEL_TOOL_CALLS,
) {
    private val textBuffer = StringBuilder()
    private val calls = LinkedHashMap<Int, MutableToolCall>()
    var hasReasoning: Boolean = false
        private set
    private var refused = false
    private var errorCode: String? = null
    var retryableError: Boolean = false
        private set

    var failureDiagnostic: com.hilex.core.model.ModelFailureDiagnostic? = null
        private set

    internal var lastReportedUsage: ModelEvent.Usage? = null
        private set
    private val reportedUsage: String? get() = lastReportedUsage?.let(::usageToJson)
    private var clientObservation: ModelClientObservation? = null
    val usageJson: String?
        get() {
            val observation = clientObservation ?: return reportedUsage
            val usage =
                reportedUsage
                    ?.let {
                        kotlinx.serialization.json.Json
                            .parseToJsonElement(it) as kotlinx.serialization.json.JsonObject
                    }.orEmpty()
            return kotlinx.serialization.json
                .JsonObject(usage + ("clientObservation" to observation.json()))
                .toString()
        }

    fun recordClientObservation(observation: ModelClientObservation) {
        check(clientObservation == null) { "Model observation already settled" }
        clientObservation = observation
    }

    var inputTokens: Long? = null
        private set
    var outputTokens: Long? = null
        private set

    var completed: Boolean = false
        private set

    /** Allowlisted protocol metadata for diagnostics; never interpret prose as a finish signal. */
    var finishReason: String? = null
        private set

    var receiving: Boolean = false
        private set

    val text: String
        get() = textBuffer.toString()

    var hasToolCallFragments: Boolean = false
        private set

    val outputSizeBytes: Long
        get() =
            text.toByteArray().size.toLong() +
                calls.values.sumOf {
                    it.arguments
                        .toString()
                        .toByteArray()
                        .size
                        .toLong()
                }

    val finishedToolCalls: List<BufferedModelToolCall>
        get() =
            calls.entries
                .asSequence()
                .filter { it.value.finished }
                .sortedBy { it.key }
                .map { it.value.snapshot() }
                .toList()

    init {
        require(maxToolArgumentsChars > 0) { "maxToolArgumentsChars must be > 0" }
        require(maxAggregateToolArgumentsChars >= maxToolArgumentsChars) {
            "maxAggregateToolArgumentsChars must be >= maxToolArgumentsChars"
        }
        require(maxTextChars > 0) { "maxTextChars must be > 0" }
        require(maxToolCalls > 0) { "maxToolCalls must be > 0" }
    }

    /**
     * Applies exactly one event. The returned flags are the only UI/persistence effects the
     * caller needs to perform for an incremental event.
     */
    @Suppress("CyclomaticComplexMethod", "LongMethod") // exhaustive closed ModelEvent protocol gate
    fun apply(event: ModelEvent): ModelStreamUpdate {
        var update = ModelStreamUpdate.NONE
        when (event) {
            is ModelEvent.TextDelta -> {
                val startedReceiving = !receiving
                receiving = true
                if (textBuffer.length + event.text.length > maxTextChars) {
                    protocolFailure(MODEL_TEXT_OVERFLOW)
                } else {
                    textBuffer.append(event.text)
                    update = ModelStreamUpdate(textChanged = true, receivingStarted = startedReceiving)
                }
            }

            is ModelEvent.Usage -> {
                inputTokens = event.inputTokens
                outputTokens = event.outputTokens
                lastReportedUsage = event
            }

            is ModelEvent.Refusal -> {
                refused = true
            }

            is ModelEvent.Error -> {
                // A later transport failure cannot turn locally rejected output into a replayable stream.
                if (errorCode == null) {
                    errorCode = event.code.name
                    retryableError = event.retryable
                    failureDiagnostic = event.diagnostic
                }
            }

            is ModelEvent.ToolCallStarted -> {
                hasToolCallFragments = true
                when {
                    calls.containsKey(event.index) -> {
                        protocolFailure(TOOL_STREAM_INVALID)
                    }

                    calls.size >= maxToolCalls -> {
                        protocolFailure(TOOL_CALL_COUNT_OVERFLOW)
                    }

                    calls.values.any { it.callId == event.id.value } -> {
                        protocolFailure(TOOL_STREAM_INVALID)
                    }

                    else -> {
                        calls[event.index] = MutableToolCall(event.id.value, event.name)
                    }
                }
            }

            is ModelEvent.ToolArgumentsDelta -> {
                hasToolCallFragments = true
                val call = calls[event.index]
                when {
                    call == null || call.finished -> {
                        protocolFailure(TOOL_STREAM_INVALID)
                    }

                    call.arguments.length + event.jsonFragment.length > maxToolArgumentsChars ||
                        aggregateArgumentsLength() + event.jsonFragment.length > maxAggregateToolArgumentsChars -> {
                        errorCode = TOOL_ARGUMENTS_OVERFLOW
                    }

                    else -> {
                        call.arguments.append(event.jsonFragment)
                    }
                }
            }

            is ModelEvent.ToolCallFinished -> {
                hasToolCallFragments = true
                val call = calls[event.index]
                if (call == null || call.finished) {
                    protocolFailure(TOOL_STREAM_INVALID)
                } else {
                    call.finished = true
                }
            }

            is ModelEvent.Completed -> {
                completed = true
                finishReason =
                    when (event.finishReason) {
                        null -> null
                        "stop", "tool_calls", "length", "end_turn", "tool_use", "stop_sequence" -> event.finishReason
                        else -> "other"
                    }
                if (event.finishReason == "length") protocolFailure("OUTPUT_TOKEN_LIMIT")
            }

            is ModelEvent.ReasoningDelta -> {
                hasReasoning = true
                update = ModelStreamUpdate(textChanged = false, receivingStarted = !receiving)
                receiving = true
            }
        }
        return update
    }

    private fun aggregateArgumentsLength(): Int = calls.values.sumOf { it.arguments.length }

    private fun protocolFailure(code: String) {
        if (errorCode == null) {
            errorCode = code
        }
    }

    /**
     * Decides the terminal state without side effects. Precedence is intentional: user
     * cancellation, refusal, provider/protocol error, truncated tool stream, clean completion.
     * [ModelStreamTerminal.errorCode] is a STABLE code (a provider `ModelErrorCode` name, or one
     * of this class's codes); the Android-side caller resolves it to a localized label.
     */
    fun terminal(cancelled: Boolean): ModelStreamTerminal =
        when {
            cancelled -> {
                ModelStreamTerminal(TurnState.CANCELLED, null)
            }

            refused -> {
                ModelStreamTerminal(TurnState.FAILED, REFUSAL)
            }

            errorCode != null -> {
                ModelStreamTerminal(TurnState.FAILED, errorCode)
            }

            calls.values.any { !it.finished } -> {
                ModelStreamTerminal(TurnState.FAILED, TOOL_STREAM_TRUNCATED)
            }

            !completed -> {
                ModelStreamTerminal(TurnState.FAILED, "PROTOCOL")
            }

            else -> {
                ModelStreamTerminal(TurnState.COMPLETED, null)
            }
        }

    private class MutableToolCall(
        val callId: String,
        val name: String,
    ) {
        val arguments = StringBuilder()
        var finished = false

        fun snapshot() = BufferedModelToolCall(callId, name, arguments.toString())
    }

    companion object {
        const val REFUSAL = "REFUSAL"
        const val TOOL_ARGUMENTS_OVERFLOW = "TOOL_ARGS_OVERFLOW"
        const val TOOL_CALL_COUNT_OVERFLOW = "TOOL_CALL_COUNT_OVERFLOW"
        const val TOOL_STREAM_INVALID = "TOOL_STREAM_INVALID"
        const val TOOL_STREAM_TRUNCATED = "TOOL_STREAM_TRUNCATED"
        const val MODEL_TEXT_OVERFLOW = "MODEL_TEXT_OVERFLOW"
    }
}

/** The effects of applying one incremental event; terminalization is decided separately. */
data class ModelStreamUpdate(
    val textChanged: Boolean,
    val receivingStarted: Boolean,
) {
    companion object {
        val NONE = ModelStreamUpdate(textChanged = false, receivingStarted = false)
    }
}

/** Immutable tool-call snapshot exposed only after the provider closed the call. */
data class BufferedModelToolCall(
    val callId: String,
    val name: String,
    val arguments: String,
    val presentation: com.hilex.core.model.ToolCallPresentation = com.hilex.core.model.ToolCallPresentation.EMPTY,
    val bindingRef: com.hilex.core.model.ToolBindingRef? = null,
    val bindingRequired: Boolean = false,
    val observedFileVersion: Sha256? = null,
    /** Original model request bindings for Skill list annotations; never accepted from tool arguments. */
    val skillListBindings: Map<String, Map<String, String>> = emptyMap(),
)

/**
 * A stream terminal decision; the caller resolves [errorCode] to a localized label and owns
 * persistence and display (application effects).
 */
data class ModelStreamTerminal(
    val state: TurnState,
    val errorCode: String?,
    val reviewFailure: String? = null,
)

/** Agent-loop exit: either a real terminal or a durable-review park request. */
sealed interface TurnLoopResult {
    data class Terminal(
        val outcome: ModelStreamTerminal,
    ) : TurnLoopResult

    data class ParkedForReview(
        val callIds: List<String>,
    ) : TurnLoopResult {
        init {
            require(callIds.isNotEmpty()) { "review park requires at least one tool call" }
            require(callIds.distinct().size == callIds.size) { "duplicate review call id" }
        }
    }
}

/** Per-call total accumulated argument budget in UTF-16 code units (bounded working memory). */
const val MAX_TOOL_ARGUMENTS_CHARS = 1_048_576
const val MAX_AGGREGATE_TOOL_ARGUMENTS_CHARS = 2_097_152
const val MAX_MODEL_TEXT_CHARS = 262_144
const val MAX_MODEL_TOOL_CALLS = 32

/** Encodes nullable token usage without turning an unreported value into zero. */
private fun usageToJson(usage: ModelEvent.Usage): String? {
    val counts =
        linkedMapOf(
            "inputTokens" to usage.inputTokens,
            "outputTokens" to usage.outputTokens,
            "cachedInputTokens" to usage.cachedInputTokens,
            "cacheCreationInputTokens" to usage.cacheCreationInputTokens,
        ).filterValues { it != null }
    if (counts.isEmpty()) return null
    return counts.entries.joinToString(prefix = "{", postfix = "}", separator = ",") { (key, count) ->
        "\"$key\":$count"
    }
}
