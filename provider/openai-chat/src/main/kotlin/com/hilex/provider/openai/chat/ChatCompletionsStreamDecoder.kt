package com.hilex.provider.openai.chat

import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ToolCallId
import com.hilex.provider.api.StreamDecoder
import com.hilex.provider.api.wire.SseReader
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * OpenAI Chat Completions stream decoder (HXA-023, doc 02 section 6.2,
 * doc 10 section 2.1). Independent implementation: this adapter never falls
 * back to the Responses protocol after a failure — the protocol is fixed by
 * the provider configuration (`OPENAI_CHAT_COMPLETIONS`).
 *
 * Feeds raw HTTP body chunks into an incremental [SseReader] and maps the
 * `chat.completion.chunk` payloads to the internal [ModelEvent] contract. The
 * Agent Loop never sees vendor JSON.
 *
 * Chunk semantics (vendor-documented shapes):
 * - `choices[0].delta.content` (non-empty) → [ModelEvent.TextDelta];
 * - `choices[0].delta.tool_calls[]` keyed by the vendor fragment `index`:
 *   a fragment carrying `id` opens the index; name fragments are assembled
 *   before the first non-empty arguments or the tool_calls finish chunk.
 *   Only then is the request-scoped name resolved and [ModelEvent.ToolCallStarted]
 *   emitted, followed by [ModelEvent.ToolArgumentsDelta]. Duplicate starts,
 *   unknown names/indexes and name changes after arguments fail the stream;
 * - `choices[0].finish_reason`: `stop` → [ModelEvent.Completed](`stop`),
 *   `length` → Completed(`length`), `tool_calls` → [ModelEvent.ToolCallFinished]
 *   for every open index (ascending) then Completed(`tool_calls`),
 *   `content_filter` → [ModelEvent.Refusal] (a legitimate completion; open
 *   calls are not closed — the refusal is authoritative); `stop`/`length`
 *   with open calls, `tool_calls` with none, and any unknown reason fail the
 *   stream;
 * - a chunk with an empty/absent `choices` and a `usage` object (sent after
 *   the finish chunk when the request sets `stream_options.include_usage`) →
 *   [ModelEvent.Usage] — accepted even after the terminal (the documented
 *   vendor order);
 * - the `[DONE]` data payload marks the end of the vendor stream; it is not
 *   itself a terminal event.
 *
 * Terminal guard (HXA-021 stream contract): exactly one of `Completed` /
 * `Refusal` / `Error` terminates the stream. A non-usage chunk after the
 * terminal, malformed JSON, an out-of-range choice index, or a stream ending
 * without any terminal (including a `[DONE]` without a finish chunk) —
 * retryable — map to [ModelEvent.Error] with `PROTOCOL` (`retryable=true`
 * only for the no-termination case; everything else is `retryable=false` and
 * stops production). Non-2xx HTTP failures are the transport layer's concern
 * (HXA-025) and are not SSE.
 *
 * Suppression is deliberate: the function count is the vendor chunk vocabulary
 * plus the accessor/emit helpers, and the fail-closed mapping style is one
 * early return per vendor contract violation.
 */
@Suppress("TooManyFunctions", "ReturnCount")
public class ChatCompletionsStreamDecoder(
    private val decodeToolName: (String) -> String? = { it },
    private val requireUsageAndDone: Boolean = false,
    private val awaitOptionalUsage: Boolean = false,
) : StreamDecoder {
    public override var protocolEnded: Boolean = false
        private set
    private val reader = SseReader()

    // Known, recorded trade-off (M3 closeout review): the vendor CHUNK parser is lenient
    // where kotlinx has no strict switch — duplicate object KEYS are last-wins accepted,
    // unlike core:model's canonical parser which rejects them. The structural guards
    // (charset/index/fan-out/terminal) still bound the damage; the chunks are NOT the
    // canonical storage surface (the app re-parses what it persists through the strict
    // parser), so this leniency stays at the transport edge by design.
    private val json = Json { ignoreUnknownKeys = true }
    private var terminalEmitted = false
    private var usageSeen = false
    private val pendingTerminal = mutableListOf<ModelEvent>()
    private var protocolFailed = false
    private var openToolCalls = LinkedHashMap<Int, OpenToolCall>()

    /** Every started call id and the index that started it (duplicate-id guard, see
     * [handleToolCallFragment]). */
    private val startedIds = LinkedHashMap<ToolCallId, Int>()
    private var legacyFunctionFragment = false
    public override val blocksInferenceReplay: Boolean get() = toolCallCount != 0 || legacyFunctionFragment

    public override fun takeOptionalTailTerminal(): List<ModelEvent> =
        if (awaitOptionalUsage && !requireUsageAndDone && !protocolFailed) {
            pendingTerminal.toList().also { pendingTerminal.clear() }
        } else {
            emptyList()
        }

    private var toolCallCount = 0
    private var failureDetail: String? = null

    /** Diagnostic detail of the protocol failure (exception class / vendor field, no payload). */
    public override val failure: String?
        get() = failureDetail

    /** Feed one raw HTTP body chunk; returns the internal events it produced. */
    public override fun feed(chunk: ByteArray): List<ModelEvent> {
        if (protocolFailed || protocolEnded) return emptyList()
        val out = ArrayList<ModelEvent>()
        for (event in reader.feed(chunk)) {
            handle(event.data, out)
            if (protocolFailed || protocolEnded) break
        }
        if (reader.isFailed && !protocolFailed) failProtocol(out, "sse: ${reader.failure}")
        return projectCompletion(out)
    }

    private fun projectCompletion(
        events: List<ModelEvent>,
        eof: Boolean = false,
    ): List<ModelEvent> {
        if (!requireUsageAndDone && !awaitOptionalUsage) return events
        val result =
            events
                .filter { event ->
                    if (event is ModelEvent.Completed || event is ModelEvent.Refusal) {
                        pendingTerminal += event
                        false
                    } else {
                        true
                    }
                }.toMutableList()
        val tailComplete = if (requireUsageAndDone) protocolEnded && usageSeen else protocolEnded || eof
        if (tailComplete && !protocolFailed) {
            result += pendingTerminal
            pendingTerminal.clear()
        }
        return result
    }

    /** The stream ended; flushes the tail and enforces the terminal guard. */
    public override fun finish(): List<ModelEvent> {
        if (protocolFailed) return emptyList()
        val out = ArrayList<ModelEvent>()
        for (event in reader.finish()) {
            handle(event.data, out)
            if (protocolFailed) break
        }
        val cloudIncomplete = requireUsageAndDone && (!protocolEnded || !usageSeen)
        if (protocolFailed) return projectCompletion(out)
        if (reader.isFailed) {
            failProtocol(out, "sse: ${reader.failure}")
        } else if (!terminalEmitted || cloudIncomplete) {
            // No termination: the stream ended (or the connection dropped) before
            // any finish chunk — possibly after a bare [DONE]. Connection-level
            // failure: a retry may succeed.
            protocolFailed = true
            failureDetail = "missing terminal"
            out += ModelEvent.Error(ModelErrorCode.PROTOCOL, retryable = true)
        }
        return projectCompletion(out, eof = true)
    }

    private fun handle(
        payload: String,
        out: MutableList<ModelEvent>,
    ) {
        if (protocolEnded) return
        if (payload == DONE_TOKEN) {
            protocolEnded = true
            return // finish() still rejects a bare DONE with no terminal event.
        }
        if (protocolFailed) return
        try {
            mapPayload(payload, out)
        } catch (e: ProtocolViolation) {
            failProtocol(out, e.detail)
        }
    }

    /**
     * ThrowsCount suppression is deliberate: each throw is a distinct vendor
     * contract violation (post-terminal chunk, error object, parallel choice
     * index) and fail-closed semantics require stopping at the first one.
     */
    @Suppress("ThrowsCount")
    private fun mapPayload(
        payload: String,
        out: MutableList<ModelEvent>,
    ) {
        val chunk = parseChunk(payload)
        if ((chunk["error"] as? JsonObject) != null) {
            // No documented mid-stream error event: an error object is a
            // protocol contract violation (non-2xx is the transport's job).
            throw ProtocolViolation("error object in stream chunk")
        }
        if (terminalEmitted) {
            // The only chunk the vendor sends after the finish chunk is the
            // usage chunk (empty choices + usage); everything else is a
            // contract violation.
            if (hasChunkContent(chunk)) throw ProtocolViolation("chunk after terminal")
            handleUsage(chunk, out)
            return
        }
        val choices = chunk["choices"] as? JsonArray
        if (choices != null && choices.isNotEmpty()) {
            val choice = choices[0] as? JsonObject ?: throw ProtocolViolation("choice is not a json object")
            // We never request n > 1: a non-zero candidate index is unsupported.
            val index = (choice["index"] as? JsonPrimitive)?.longOrNull ?: 0L
            if (index != 0L) throw ProtocolViolation("unsupported parallel choice index")
            handleDelta(choice["delta"] as? JsonObject, out)
            handleUsage(chunk, out)
            handleFinishReason((choice["finish_reason"] as? JsonPrimitive)?.contentOrNull, out)
        } else {
            handleUsage(chunk, out)
        }
    }

    private fun parseChunk(payload: String): JsonObject {
        val element =
            try {
                json.parseToJsonElement(payload)
            } catch (e: SerializationException) {
                throw ProtocolViolation("json: ${e::class.simpleName}")
            }
        val obj = element as? JsonObject
        if (obj == null) throw ProtocolViolation("chunk is not a json object")
        return obj
    }

    private fun hasChunkContent(chunk: JsonObject): Boolean {
        val choices = chunk["choices"] as? JsonArray
        return choices != null && choices.isNotEmpty()
    }

    private fun handleDelta(
        delta: JsonObject?,
        out: MutableList<ModelEvent>,
    ) {
        if (delta == null) return
        // Older compatible endpoints can still send a function_call fragment rather than tool_calls.
        if (delta["function_call"]?.let { it !is JsonNull } == true) legacyFunctionFragment = true
        reasoningDelta(delta)?.let { out += it }
        val content = (delta["content"] as? JsonPrimitive)?.contentOrNull
        if (content != null && content.isNotEmpty()) out += ModelEvent.TextDelta(content)
        // sglang sends an EXPLICIT null for `tool_calls` on text-only deltas (and many
        // servers omit the field entirely): an absent OR null field means "no tool
        // fragments in this delta". `?.jsonArray` alone would still crash on the
        // explicit null (JsonNull is not a JsonArray), killing the whole stream.
        val fragmentsElement = delta["tool_calls"]
        val fragments =
            when (fragmentsElement) {
                is JsonArray -> fragmentsElement
                null, is JsonNull -> null
                else -> throw ProtocolViolation("delta.tool_calls must be an array or null")
            }
        if (fragments != null) {
            for (fragment in fragments) {
                val obj = fragment as? JsonObject ?: throw ProtocolViolation("tool call fragment must be an object")
                handleToolCallFragment(obj, out)
            }
        }
    }

    private fun reasoningDelta(delta: JsonObject): ModelEvent.ReasoningDelta? {
        val value = delta["reasoning_content"]
        if (value == null || value is JsonNull) return null
        if (value !is JsonPrimitive || !value.isString) {
            throw ProtocolViolation("delta.reasoning_content must be a string or null")
        }
        if (value.content.isEmpty()) return null
        return try {
            ModelEvent.ReasoningDelta(value.content)
        } catch (_: IllegalArgumentException) {
            throw ProtocolViolation("delta.reasoning_content violates event bounds")
        }
    }

    /**
     * ThrowsCount suppression is deliberate: each throw is a distinct vendor
     * contract violation (unknown index, duplicate start, empty identifier,
     * charset, fan-out bound) and fail-closed semantics require stopping at
     * the first one.
     */
    @Suppress("ThrowsCount")
    private fun handleToolCallFragment(
        fragment: JsonObject,
        out: MutableList<ModelEvent>,
    ) {
        val index = (fragment["index"] as? JsonPrimitive)?.longOrNull
        if (index == null || index < 0L || index > MAX_TOOL_INDEX) {
            throw ProtocolViolation("tool call fragment with invalid index")
        }
        val i = index.toInt()
        val id = (fragment["id"] as? JsonPrimitive)?.contentOrNull
        val function = fragment["function"] as? JsonObject
        if (id != null) {
            if (openToolCalls.containsKey(i)) {
                throw ProtocolViolation("duplicate tool call start for index $i")
            }
            if (id.isEmpty()) {
                throw ProtocolViolation("tool call fragment missing id")
            }
            // A vendor id outside the ToolCallId charset cannot be represented:
            // fail the stream instead of emitting a partial event.
            val toolCallId =
                try {
                    ToolCallId(id)
                } catch (e: IllegalArgumentException) {
                    throw ProtocolViolation("call id charset: ${e::class.simpleName}")
                }
            // Cross-index duplicate ids fail the stream too: the same call id on a
            // DIFFERENT index is unrecoverable downstream — the app persists both rows
            // against the (turnId, callId) unique constraint, and the strict history
            // parser rejects the duplicate at every LATER turn, permanently poisoning
            // the session. A fault (or malicious relay) that replays an id must fail
            // THIS stream, not every future request.
            if (startedIds.containsKey(toolCallId)) {
                throw ProtocolViolation("duplicate tool call id on index ${startedIds[toolCallId]} and $i")
            }
            startedIds[toolCallId] = i
            toolCallCount++
            if (toolCallCount > MAX_TOOL_CALLS) {
                throw ProtocolViolation("too many function calls in one response")
            }
            openToolCalls[i] = OpenToolCall(toolCallId)
        }
        val call = openToolCalls[i] ?: throw ProtocolViolation("fragment for unknown tool call index $i")
        val name = optionalString(function, "name")
        if (!name.isNullOrEmpty()) call.appendName(name)
        // Ollama may include complete arguments in the same fragment as the name.
        val arguments = optionalString(function, "arguments")
        if (!arguments.isNullOrEmpty()) {
            startCall(i, call, out)
            out += ModelEvent.ToolArgumentsDelta(i, arguments)
        }
    }

    private fun optionalString(
        function: JsonObject?,
        key: String,
    ): String? {
        val value = function?.get(key)
        if (value == null || value is JsonNull) return null
        if (value !is JsonPrimitive || !value.isString) throw ProtocolViolation("function.$key must be a string")
        return value.content
    }

    private fun startCall(
        index: Int,
        call: OpenToolCall,
        out: MutableList<ModelEvent>,
    ) {
        if (call.started) return
        if (call.name.isEmpty()) throw ProtocolViolation("tool call fragment missing name")
        val canonicalName = decodeToolName(call.name.toString()) ?: throw ProtocolViolation("unknown function name")
        call.started = true
        out += ModelEvent.ToolCallStarted(index, call.id, canonicalName)
    }

    /**
     * ThrowsCount suppression is deliberate: each throw is a distinct vendor
     * terminal failure (incomplete calls at stop/length, no calls at tool_calls,
     * unknown reason) and fail-closed semantics require stopping at the first
     * one.
     */
    @Suppress("ThrowsCount")
    private fun handleFinishReason(
        reason: String?,
        out: MutableList<ModelEvent>,
    ) {
        if (reason == null) return
        when (reason) {
            FINISH_STOP, FINISH_LENGTH -> {
                if (openToolCalls.isNotEmpty()) {
                    throw ProtocolViolation(
                        if (reason == FINISH_LENGTH) {
                            "output limit with unfinished tool call"
                        } else {
                            "finish reason $reason with open tool calls"
                        },
                    )
                }
                terminalEmitted = true
                out += ModelEvent.Completed(reason)
            }

            FINISH_TOOL_CALLS -> {
                if (openToolCalls.isEmpty()) {
                    throw ProtocolViolation("finish reason tool_calls with no open tool calls")
                }
                closeOpenToolCalls(out)
                terminalEmitted = true
                out += ModelEvent.Completed(FINISH_TOOL_CALLS)
            }

            FINISH_CONTENT_FILTER -> {
                terminalEmitted = true
                out += ModelEvent.Refusal("content_filter")
            }

            else -> {
                throw ProtocolViolation("unknown finish reason: $reason")
            }
        }
    }

    private fun closeOpenToolCalls(out: MutableList<ModelEvent>) {
        openToolCalls.toSortedMap().forEach { (index, call) ->
            startCall(index, call, out)
            out += ModelEvent.ToolCallFinished(index)
        }
        openToolCalls.clear()
        // The id guard is stream-scoped (a vendor may never reuse an id within ONE
        // response); a fresh stream is a fresh namespace.
        startedIds.clear()
    }

    private fun usageCount(element: JsonElement?): Long? {
        val value = element as? JsonPrimitive ?: return null
        return value.longOrNull?.takeIf { !value.isString && it >= 0 }
    }

    private fun handleUsage(
        chunk: JsonObject,
        out: MutableList<ModelEvent>,
    ) {
        val usage = chunk["usage"] as? JsonObject ?: return
        val input = usageCount(usage["prompt_tokens"])
        val output = usageCount(usage["completion_tokens"])
        val cached = usageCount((usage["prompt_tokens_details"] as? JsonObject)?.get("cached_tokens"))
        usageSeen = true
        out += ModelEvent.Usage(input, output, cachedInputTokens = cached)
    }

    private fun failProtocol(
        out: MutableList<ModelEvent>,
        detail: String,
    ) {
        if (protocolFailed) return
        out += ModelEvent.Error(ModelErrorCode.PROTOCOL, retryable = false)
        protocolFailed = true
        failureDetail = detail
    }

    private class OpenToolCall(
        val id: ToolCallId,
    ) {
        val name = StringBuilder()
        var started = false

        fun appendName(fragment: String) {
            if (started) throw ProtocolViolation("function name changed after arguments")
            if (name.length + fragment.length > MAX_WIRE_NAME_LENGTH || !WIRE_NAME_FRAGMENT.matches(fragment)) {
                throw ProtocolViolation("invalid function name")
            }
            name.append(fragment)
        }
    }

    private companion object {
        const val MAX_WIRE_NAME_LENGTH = 64
        val WIRE_NAME_FRAGMENT = Regex("[a-zA-Z0-9_-]+")
        const val DONE_TOKEN = "[DONE]"
        const val FINISH_STOP = "stop"
        const val FINISH_LENGTH = "length"
        const val FINISH_TOOL_CALLS = "tool_calls"
        const val FINISH_CONTENT_FILTER = "content_filter"
        const val MAX_TOOL_CALLS = 32 // same bound as core:agent ModelTerminal.ToolCalls
        const val MAX_TOOL_INDEX = 1_024
    }
}

/** Internal control-flow marker: a vendor stream contract violation (never escapes [ChatCompletionsStreamDecoder]). */
private class ProtocolViolation(
    val detail: String,
) : RuntimeException(detail)
