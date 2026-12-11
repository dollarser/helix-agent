package com.hilex.provider.openai.responses

import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ToolCallId
import com.hilex.provider.api.StreamDecoder
import com.hilex.provider.api.wire.SseEvent
import com.hilex.provider.api.wire.SseReader
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * OpenAI Responses stream decoder (HXA-022, doc 02 section 6.2, doc 10 section 2.1).
 *
 * Feeds raw HTTP body chunks into an incremental [SseReader] and maps the
 * vendor SSE events to the internal [ModelEvent] contract. The Agent Loop never
 * sees vendor JSON.
 *
 * Terminal semantics (HXA-021 stream contract): exactly one of
 * `Completed` / `Refusal` / `Error` terminates the stream.
 * - `response.completed` (status `completed`) → optional [ModelEvent.Usage] then
 *   [ModelEvent.Completed]; the finish reason is `tool_calls` when the response
 *   contained a function call, otherwise `stop`;
 * - `response.failed` / a mid-stream `error` event → [ModelEvent.Error] with the
 *   vendor code mapped in [mapVendorError];
 * - a content-filtered message (`response.output_item.done` with
 *   `incomplete_details.reason = "content_filter"`) primes a pending refusal;
 *   the vendor's following `response.incomplete` (reason `content_filter`) then
 *   emits its [ModelEvent.Usage] and the [ModelEvent.Refusal] terminal (a
 *   legitimate completion, doc 02 section 6.1). A server that sends only the
 *   item-level signal is handled by [finish], which emits the pending refusal
 *   as the terminal. With `max_output_tokens` the response completes with
 *   finish reason `length`;
 * - the stream ending without any terminal event (no termination / connection
 *   dropped) → `Error(PROTOCOL, retryable=true)`;
 * - a handled vendor stream event after the terminal, malformed JSON, or a
 *   missing required field → `Error(PROTOCOL, retryable=false)` and the decoder
 *   stops producing events.
 *
 * Non-2xx HTTP responses are the transport layer's concern (HXA-025): the body
 * of a failed response is not an SSE stream and must not be fed here.
 *
 * Vendor contract violations inside an event are signalled with
 * [ProtocolViolation] and converted into the single `Error(PROTOCOL)` event by
 * [handle]; the decoder itself never throws on vendor data.
 *
 * Suppression is deliberate: the function count is the vendor SSE event
 * vocabulary (ten handled event types) plus the accessor/emit helpers —
 * splitting the mapper across classes adds indirection without reducing the
 * protocol surface.
 */
@Suppress("TooManyFunctions")
public class ResponsesStreamDecoder(
    private val decodeToolName: (String) -> String? = { it },
) : StreamDecoder {
    private val parser = SseReader()

    // Known, recorded trade-off (M3 closeout review): the vendor CHUNK parser is lenient
    // where kotlinx has no strict switch — duplicate object KEYS are last-wins accepted,
    // unlike core:model's canonical parser which rejects them. The structural guards
    // (charset/index/fan-out/terminal) still bound the damage; the chunks are NOT the
    // canonical storage surface (the app re-parses what it persists through the strict
    // parser), so this leniency stays at the transport edge by design.
    private val json = Json { ignoreUnknownKeys = true }
    private var terminalEmitted = false
    private var protocolFailed = false
    private var pendingRefusal = false
    public override var blocksInferenceReplay: Boolean = false
        private set
    private var hasFunctionCall = false
    private var toolCallCount = 0
    private val openSearches = mutableSetOf<Int>()
    private val finishedSearches = mutableSetOf<Int>()
    private val citations = ResponsesCitations { throw ProtocolViolation(it) }

    /** Started-but-not-finished function calls (output_index -> id). The event contract
     * ([ModelEvent]: "deltas reference a tool call by index; ToolCallFinished closes an
     * index") requires every delta/done to reference a STARTED index and every start to
     * be closed before the terminal — orphan events and terminal truncation fail the
     * stream, exactly like the chat and anthropic decoders. */
    private val openCalls = LinkedHashMap<Int, ToolCallId>()
    private val argumentBuffers = LinkedHashMap<Int, StringBuilder>()
    private var failureDetail: String? = null

    /** Diagnostic detail of the protocol failure (exception class / vendor field, no payload). */
    public override val failure: String?
        get() = failureDetail

    /** Feed one raw HTTP body chunk; returns the internal events it produced. */
    public override fun feed(chunk: ByteArray): List<ModelEvent> {
        if (protocolFailed) return emptyList()
        val out = ArrayList<ModelEvent>()
        for (event in parser.feed(chunk)) {
            handle(event, out)
            if (protocolFailed) break
        }
        if (parser.isFailed && !protocolFailed) failProtocol(out, "sse: ${parser.failure}")
        return out
    }

    /** The stream ended; flushes the tail and enforces the terminal guard. */
    public override fun finish(): List<ModelEvent> {
        if (protocolFailed) return emptyList()
        val out = ArrayList<ModelEvent>()
        for (event in parser.finish()) {
            handle(event, out)
            if (protocolFailed) break
        }
        if (parser.isFailed && !protocolFailed) {
            failProtocol(out, "sse: ${parser.failure}")
        } else if (!terminalEmitted) {
            markUnknownSearches(out)
            if (pendingRefusal) {
                // The vendor signaled the content-filter refusal on the item level
                // only; it is still a legitimate completion.
                terminalEmitted = true
                out += ModelEvent.Refusal("content_filter")
            } else {
                // No termination: the stream ended (or the connection dropped) before
                // response.completed/failed/incomplete or an error event.
                protocolFailed = true
                failureDetail = "missing terminal"
                out += ModelEvent.Error(ModelErrorCode.PROTOCOL, retryable = true)
            }
        }
        return out
    }

    private fun handle(
        event: SseEvent,
        out: MutableList<ModelEvent>,
    ) {
        if (protocolFailed || isPostTerminalViolation(event)) {
            failProtocol(out, "event after terminal: ${event.type}")
            return
        }
        try {
            mapEvent(event, out)
        } catch (e: ProtocolViolation) {
            failProtocol(out, e.detail)
        }
    }

    // This declarative switch mirrors the vendor event vocabulary; branches have independent handlers.
    @Suppress("CyclomaticComplexMethod")
    private fun mapEvent(
        event: SseEvent,
        out: MutableList<ModelEvent>,
    ) {
        // Hosted-tool progress can arrive independently of the corresponding output item.
        if (event.type.startsWith("response.") && "_call." in event.type) blocksInferenceReplay = true
        when (event.type) {
            "response.output_item.added" -> {
                handleOutputItemAdded(event, out)
            }

            "response.output_text.delta" -> {
                handleTextDelta(event, reasoning = false, out = out)
            }

            "response.function_call_arguments.delta" -> {
                handleArgumentsDelta(event, out)
            }

            "response.function_call_arguments.done" -> {
                handleArgumentsDone(event, out)
            }

            "response.reasoning_summary_text.delta" -> {
                handleTextDelta(event, reasoning = true, out = out)
            }

            "response.output_item.done" -> {
                handleOutputItemDone(event, out)
            }

            "response.output_text.annotation.added" -> {
                val obj = parsePayload(event)
                citations.add(obj["annotation"])
            }

            "response.web_search_call.in_progress",
            "response.web_search_call.searching",
            "response.web_search_call.completed",
            -> {
                requireIndex(parsePayload(event))
            }

            "response.completed" -> {
                handleCompleted(event, out)
            }

            "response.failed" -> {
                handleFailed(event, out)
            }

            "response.incomplete" -> {
                handleIncomplete(event, out)
            }

            "error" -> {
                handleErrorEvent(event, out)
            }

            // response.created / response.in_progress / response.content_part.* /
            // ping and any future vendor event: ignored (forward compatible).
            else -> {
                if (event.type.startsWith("response.web_search_call.")) {
                    throw ProtocolViolation("unknown web search event")
                }
            }
        }
    }

    private fun isPostTerminalViolation(event: SseEvent): Boolean = terminalEmitted && event.type in HANDLED_TYPES

    private fun parsePayload(event: SseEvent): JsonObject {
        val element =
            try {
                json.parseToJsonElement(event.data)
            } catch (e: SerializationException) {
                throw ProtocolViolation("json: ${e::class.simpleName}")
            }
        val obj = element as? JsonObject
        if (obj == null) throw ProtocolViolation("payload is not a json object: ${event.type}")
        return obj
    }

    /**
     * Required string field: throws [ProtocolViolation] when missing or not a
     * string. An empty value is returned as-is; the caller decides whether
     * empty is legal (e.g. argument deltas may be empty noise, call ids may not).
     */
    private fun requireString(
        obj: JsonObject,
        key: String,
    ): String {
        val value = (obj[key] as? JsonPrimitive)?.contentOrNull
        if (value == null) throw ProtocolViolation("missing required field: $key")
        return value
    }

    private fun requireIndex(obj: JsonObject): Int {
        val value = (obj["output_index"] as? JsonPrimitive)?.longOrNull
        if (value == null || value < 0 || value > MAX_TOOL_INDEX) {
            throw ProtocolViolation("missing or invalid output_index")
        }
        return value.toInt()
    }

    /**
     * ThrowsCount suppression is deliberate: each throw is a distinct vendor
     * contract violation (missing item, empty identifier, charset, fan-out
     * bound) and fail-closed semantics require stopping at the first one.
     */
    @Suppress("ThrowsCount")
    private fun handleOutputItemAdded(
        event: SseEvent,
        out: MutableList<ModelEvent>,
    ) {
        val obj = parsePayload(event)
        val item =
            obj["item"] as? JsonObject
                ?: throw ProtocolViolation("output_item.added: missing item")
        if (stringOf(item["type"]) !in setOf("message", "reasoning")) blocksInferenceReplay = true
        if (stringOf(item["type"]) == "web_search_call") {
            if (!openSearches.add(requireIndex(obj))) {
                throw ProtocolViolation("duplicate web search output index")
            }
            out += searchStatus("started")
            return
        }
        if (stringOf(item["type"]) != "function_call") return
        val callId = requireString(item, "call_id")
        val name = requireString(item, "name")
        val index = requireIndex(obj)
        if (callId.isEmpty() || name.isEmpty()) {
            throw ProtocolViolation("function_call item has an empty call_id or name")
        }
        // A vendor id outside the ToolCallId charset cannot be represented:
        // fail the stream instead of emitting a partial event.
        val id =
            try {
                ToolCallId(callId)
            } catch (e: IllegalArgumentException) {
                throw ProtocolViolation("call id charset: ${e::class.simpleName}")
            }
        // Same index added twice: the second item would be silently overwritten
        // downstream (and its id could collide with a sibling's) — fail the stream.
        if (openCalls.containsKey(index)) {
            throw ProtocolViolation("duplicate output_item.added for index $index")
        }
        // Cross-index duplicate ids fail the stream too: the same id on a DIFFERENT
        // index is unrecoverable downstream (the app persists both rows against the
        // (turnId, callId) unique constraint, and the strict history parser rejects
        // the duplicate at every later turn, permanently poisoning the session).
        for ((otherIndex, otherId) in openCalls) {
            if (otherId == id) {
                throw ProtocolViolation("duplicate tool call id on index $otherIndex and $index")
            }
        }
        toolCallCount++
        if (toolCallCount > MAX_TOOL_CALLS) {
            throw ProtocolViolation("too many function calls in one response")
        }
        val canonicalName = decodeToolName(name) ?: throw ProtocolViolation("unknown function name")
        openCalls[index] = id
        argumentBuffers[index] = StringBuilder()
        hasFunctionCall = true
        out += ModelEvent.ToolCallStarted(index, id, canonicalName)
    }

    private fun handleTextDelta(
        event: SseEvent,
        reasoning: Boolean,
        out: MutableList<ModelEvent>,
    ) {
        val obj = parsePayload(event)
        val delta = requireString(obj, "delta")
        if (delta.isEmpty()) return
        out += if (reasoning) ModelEvent.ReasoningDelta(delta) else ModelEvent.TextDelta(delta)
    }

    private fun handleArgumentsDelta(
        event: SseEvent,
        out: MutableList<ModelEvent>,
    ) {
        val obj = parsePayload(event)
        val index = requireIndex(obj)
        // An orphan delta (no started index) would be dropped or mis-attributed by a
        // strict consumer: the event contract says deltas reference a started index.
        if (!openCalls.containsKey(index)) {
            throw ProtocolViolation("arguments delta for unknown index $index")
        }
        val delta = requireString(obj, "delta")
        if (delta.isEmpty()) return
        argumentBuffers.getValue(index).append(delta)
        out += ModelEvent.ToolArgumentsDelta(index, delta)
    }

    private fun handleArgumentsDone(
        event: SseEvent,
        out: MutableList<ModelEvent>,
    ) {
        val obj = parsePayload(event)
        val index = requireIndex(obj)
        // A done for an unknown or already-closed index closes nothing downstream:
        // reject it instead of emitting a spurious ToolCallFinished.
        openCalls.remove(index) ?: throw ProtocolViolation("arguments done for unknown index $index")
        val streamed = argumentBuffers.remove(index).toString()
        if (obj.containsKey("arguments")) {
            val complete = requireString(obj, "arguments")
            if (!complete.startsWith(streamed)) {
                throw ProtocolViolation("final tool arguments conflict with streamed arguments")
            }
            val remaining = complete.substring(streamed.length)
            if (remaining.isNotEmpty()) out += ModelEvent.ToolArgumentsDelta(index, remaining)
        }
        out += ModelEvent.ToolCallFinished(index)
    }

    private fun handleOutputItemDone(
        event: SseEvent,
        out: MutableList<ModelEvent>,
    ) {
        val obj = parsePayload(event)
        val item = obj["item"] as? JsonObject ?: return
        if (stringOf(item["type"]) !in setOf("message", "reasoning")) blocksInferenceReplay = true
        if (stringOf(item["type"]) == "web_search_call") {
            finishSearch(requireIndex(obj), item, out)
        }
        if (stringOf(item["type"]) == "message") {
            citations.addMessage(item)
            citations.flush()?.let { out += ModelEvent.TextDelta(it) }
        }
        if (stringOf(item["type"]) != "message" || stringOf(item["status"]) != "incomplete") return
        // Prime the refusal; the terminal is emitted by response.incomplete
        // (carrying the usage) or by finish() when the vendor sends no
        // response-level event.
        if (stringOf((item["incomplete_details"] as? JsonObject)?.get("reason")) == "content_filter") {
            blocksInferenceReplay = true
            pendingRefusal = true
        }
    }

    private fun handleCompleted(
        event: SseEvent,
        out: MutableList<ModelEvent>,
    ) {
        val obj = parsePayload(event)
        val response =
            obj["response"] as? JsonObject
                ?: throw ProtocolViolation("response.completed: missing response object")
        if (stringOf(response["status"]) != "completed") {
            throw ProtocolViolation("response.completed with unexpected status")
        }
        collectFinalOutput(response, out)
        assertNoOpenCalls()
        emitUsage(response, out)
        terminalEmitted = true
        out += ModelEvent.Completed(if (hasFunctionCall) FINISH_TOOL_CALLS else FINISH_STOP)
    }

    private fun finishSearch(
        index: Int,
        item: JsonObject,
        out: MutableList<ModelEvent>,
    ) {
        val status = stringOf(item["status"])
        if (finishedSearches.add(index)) {
            openSearches.remove(index)
            val outcome =
                when (status) {
                    "completed" -> "completed"
                    "failed" -> "failed"
                    else -> "outcome unknown"
                }
            out += searchStatus(outcome)
        }
        if (status != "completed") throw ProtocolViolation("web search ended without completed status")
    }

    private fun markUnknownSearches(out: MutableList<ModelEvent>) {
        openSearches.forEach { _ -> out += searchStatus("outcome unknown") }
        finishedSearches.addAll(openSearches)
        openSearches.clear()
    }

    private fun searchStatus(status: String): ModelEvent.TextDelta =
        ModelEvent.TextDelta("\n\nOpenAI web search: $status.\n\n")

    private fun collectFinalOutput(
        response: JsonObject,
        out: MutableList<ModelEvent>,
    ) {
        (response["output"] as? JsonArray)?.forEachIndexed { index, element ->
            val item = element as? JsonObject ?: return@forEachIndexed
            when (stringOf(item["type"])) {
                "web_search_call" -> {
                    finishSearch(index, item, out)
                }

                "message" -> {
                    citations.addMessage(item)
                }
            }
        }
        citations.flush()?.let { out += ModelEvent.TextDelta(it) }
    }

    private fun handleFailed(
        event: SseEvent,
        out: MutableList<ModelEvent>,
    ) {
        val obj = parsePayload(event)
        val response =
            obj["response"] as? JsonObject
                ?: throw ProtocolViolation("response.failed: missing response object")
        emitError(stringOf((response["error"] as? JsonObject)?.get("code")), out)
    }

    private fun handleIncomplete(
        event: SseEvent,
        out: MutableList<ModelEvent>,
    ) {
        val obj = parsePayload(event)
        val response =
            obj["response"] as? JsonObject
                ?: throw ProtocolViolation("response.incomplete: missing response object")
        collectFinalOutput(response, out)
        assertNoOpenCalls(stringOf((response["incomplete_details"] as? JsonObject)?.get("reason")))
        emitUsage(response, out)
        terminalEmitted = true
        // The response-level reason is authoritative over the item-level prime.
        pendingRefusal = false
        when (stringOf((response["incomplete_details"] as? JsonObject)?.get("reason"))) {
            "content_filter" -> out += ModelEvent.Refusal("content_filter")
            "max_output_tokens" -> out += ModelEvent.Completed(FINISH_LENGTH)
            else -> throw ProtocolViolation("response.incomplete with unknown reason")
        }
    }

    /**
     * A terminal response with still-open function calls is a truncated tool stream:
     * the output budget ran out mid-arguments (or the vendor simply stopped). The chat
     * and anthropic decoders fail such a stream with a non-retryable PROTOCOL error;
     * this one previously reported it as a clean length-completion and the app would
     * have SILENTLY DROPPED the truncated call (never persisted, never back-filled,
     * turn marked COMPLETED) — the same user-visible work the model claimed it did.
     * Align: fail the stream, the user retries, the model regenerates.
     */
    private fun assertNoOpenCalls(incompleteReason: String? = null) {
        if (openSearches.isNotEmpty()) {
            throw ProtocolViolation("response terminated with unfinished web search")
        }
        if (openCalls.isNotEmpty()) {
            throw ProtocolViolation(
                if (incompleteReason == "max_output_tokens") {
                    "output limit with unfinished tool call"
                } else {
                    "response terminated with ${openCalls.size} unfinished function call(s)"
                },
            )
        }
    }

    private fun handleErrorEvent(
        event: SseEvent,
        out: MutableList<ModelEvent>,
    ) {
        val obj = parsePayload(event)
        emitError(stringOf(obj["code"]), out)
    }

    private fun emitError(
        code: String?,
        out: MutableList<ModelEvent>,
    ) {
        markUnknownSearches(out)
        terminalEmitted = true
        val (error, retryable) = mapVendorError(code)
        out += ModelEvent.Error(error, retryable)
    }

    private fun usageCount(element: JsonElement?): Long? {
        val value = element as? JsonPrimitive ?: return null
        return value.longOrNull?.takeIf { !value.isString && it >= 0 }
    }

    private fun emitUsage(
        response: JsonObject,
        out: MutableList<ModelEvent>,
    ) {
        val usage = response["usage"] as? JsonObject ?: return
        val input = usageCount(usage["input_tokens"])
        val output = usageCount(usage["output_tokens"])
        val details = usage["input_tokens_details"] as? JsonObject
        out +=
            ModelEvent.Usage(
                input,
                output,
                cachedInputTokens = usageCount(details?.get("cached_tokens")),
                cacheCreationInputTokens = usageCount(details?.get("cache_write_tokens")),
            )
    }

    private fun failProtocol(
        out: MutableList<ModelEvent>,
        detail: String,
    ) {
        if (protocolFailed) return
        markUnknownSearches(out)
        out += ModelEvent.Error(ModelErrorCode.PROTOCOL, retryable = false)
        protocolFailed = true
        failureDetail = detail
    }

    private fun stringOf(element: JsonElement?): String? = (element as? JsonPrimitive)?.contentOrNull

    /**
     * Vendor error code → internal [ModelErrorCode]. Unknown codes fail closed:
     * `SERVER_ERROR` but not retryable (the Agent Loop must not blindly resend).
     */
    private fun mapVendorError(code: String?): Pair<ModelErrorCode, Boolean> =
        when (code) {
            "rate_limit_exceeded" -> ModelErrorCode.RATE_LIMITED to true
            "server_error" -> ModelErrorCode.SERVER_ERROR to true
            "content_filter" -> ModelErrorCode.CONTENT_FILTER to false
            "invalid_request_error" -> ModelErrorCode.PROTOCOL to false
            else -> ModelErrorCode.SERVER_ERROR to false
        }

    private companion object {
        const val FINISH_STOP = "stop"
        const val FINISH_LENGTH = "length"
        const val FINISH_TOOL_CALLS = "tool_calls"
        const val MAX_TOOL_CALLS = 32 // same bound as core:agent ModelTerminal.ToolCalls
        const val MAX_TOOL_INDEX = 1_024

        val HANDLED_TYPES =
            setOf(
                "response.output_item.added",
                "response.output_text.delta",
                "response.function_call_arguments.delta",
                "response.function_call_arguments.done",
                "response.reasoning_summary_text.delta",
                "response.output_item.done",
                "response.output_text.annotation.added",
                "response.web_search_call.in_progress",
                "response.web_search_call.searching",
                "response.web_search_call.completed",
                "response.completed",
                "response.failed",
                "response.incomplete",
                "error",
            )
    }
}

/** Internal control-flow marker: a vendor stream contract violation (never escapes [ResponsesStreamDecoder]). */
private class ProtocolViolation(
    val detail: String,
) : RuntimeException(detail)
