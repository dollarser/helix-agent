package com.hilex.app.provider

import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.provider.api.EncodedModelRequest
import com.hilex.provider.api.RequestEncoder
import com.hilex.provider.api.historicalToolPreview
import com.hilex.provider.api.omitToolPixelsForSize
import com.hilex.provider.api.wire.WireRequest
import com.hilex.provider.api.wire.WireRequestRejectedException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Deployment limits, not claims about the upstream model or other OpenAI endpoints. */
internal object HilexLunaRequestContract {
    private const val BODY_BYTES = 12L * 1024 * 1024
    private const val MAX_IMAGES = 8
    private const val CONTEXT_TOKENS = 1_050_000L

    /** Eight 1 MiB derivatives fit after Base64 encoding with room for history and schemas. */
    fun screenshotByteTarget(
        provider: String?,
        model: String?,
    ): Int? =
        if (provider == BuiltInModel.PROVIDER_ID && model == BuiltInModel.MODEL_ID) {
            1024 * 1024
        } else {
            null
        }

    /** Budget the per-send projection only. Calls, current results and durable history keep their identities. */
    fun budgetToolHistory(
        encoder: RequestEncoder,
        responses: Boolean,
    ): RequestEncoder =
        object : RequestEncoder {
            override fun encode(request: ModelRequest): String = encodeObserved(request).body

            override fun encodeObserved(request: ModelRequest): EncodedModelRequest =
                budget(request, encoder) { excessBytes(it, responses) }
        }

    private fun excessBytes(
        encoded: String,
        responses: Boolean,
    ): Long {
        val body = Json.parseToJsonElement(encoded) as JsonObject
        return try {
            val normalized = normalizeBody(body, responses)
            normalized.excess
        } catch (_: WireRequestRejectedException) {
            // Final admission owns the unsupported-media diagnostic. Do not alter the request to make it pass.
            0L
        }
    }

    fun normalize(request: WireRequest): WireRequest {
        if (request.method != "POST" || request.url !in ENDPOINTS) return request
        val body = Json.parseToJsonElement(requireNotNull(request.body).toString(Charsets.UTF_8)) as JsonObject
        return if ((body["model"] as? JsonPrimitive)?.contentOrNull == BuiltInModel.MODEL_ID) {
            val encoded = normalizeBody(body, request.url == BuiltInModel.RESPONSES_URL)
            if (encoded.excess > 0) {
                throw WireRequestRejectedException(WireRequestRejectedException.Reason.INPUT_TOO_LARGE)
            }
            WireRequest(request.method, request.url, request.headers, encoded.bytes)
        } else {
            request
        }
    }

    private fun normalizeBody(
        body: JsonObject,
        responses: Boolean,
    ): Admission {
        val fields = body.toMutableMap()
        val outputField = if (responses) "max_output_tokens" else "max_completion_tokens"
        val requested = (body[outputField] ?: body["max_tokens"]) as? JsonPrimitive
        val output = requested?.longOrNull ?: 4096L
        fields.remove("max_tokens")
        fields[outputField] = JsonPrimitive(output.coerceIn(1L, 16384L))
        val messages = body[if (responses) "input" else "messages"] as? JsonArray
        if (messages?.any { item -> hasUnsupportedMedia(item as? JsonObject, responses) } == true) {
            throw WireRequestRejectedException(WireRequestRejectedException.Reason.UNSUPPORTED_MEDIA)
        }
        if (!responses && hasTools(body, messages)) {
            fields["reasoning_effort"] = JsonPrimitive("none")
        }
        val bytes = JsonObject(fields).toString().toByteArray(Charsets.UTF_8)
        // Estimate the gateway's forwarded representation, not the Base64-bearing wire body.
        val input = if (responses) "input" else "messages"
        val images = replaceImageParts(fields, input, messages, responses)
        fields["service_tier"] = JsonPrimitive("default")
        fields["store"] = JsonPrimitive(false)
        val search = addGatewayToolDefaults(fields, responses)
        val textBytes = JsonObject(fields).toString().toByteArray(Charsets.UTF_8).size
        val tokens =
            textBytes + 4096L + (messages?.size ?: 1) * 64L + images * 100_000L +
                (if (search) 128_000L else 0L) + output.coerceIn(1L, 16384L)
        return Admission(bytes, maxOf(bytes.size - BODY_BYTES, tokens - CONTEXT_TOKENS, (images - MAX_IMAGES).toLong()))
    }

    private fun replaceImageParts(
        fields: MutableMap<String, JsonElement>,
        input: String,
        messages: JsonArray?,
        responses: Boolean,
    ): Int {
        val imageType = JsonPrimitive(if (responses) "input_image" else "image_url")
        var images = 0
        if (messages != null) {
            fields[input] =
                JsonArray(
                    messages.map { item ->
                        val message = item as? JsonObject ?: return@map item
                        val content = message["content"] as? JsonArray ?: return@map item
                        val parts =
                            content.map { part ->
                                if ((part as? JsonObject)?.get("type") == imageType) {
                                    images++
                                    IMAGE_PLACEHOLDER
                                } else {
                                    part
                                }
                            }
                        JsonObject(message + ("content" to JsonArray(parts)))
                    },
                )
        }
        return images
    }

    private fun addGatewayToolDefaults(
        fields: MutableMap<String, JsonElement>,
        responses: Boolean,
    ): Boolean {
        var search = false
        (fields["tools"] as? JsonArray)?.let { tools ->
            fields["tools"] =
                JsonArray(
                    tools.map { item ->
                        val tool = item as? JsonObject ?: return@map item
                        when {
                            responses && tool["type"] == JsonPrimitive("web_search") -> {
                                search = true
                                fields["max_tool_calls"] = JsonPrimitive(1)
                                JsonObject(mapOf("search_context_size" to JsonPrimitive("low")) + tool)
                            }

                            tool["type"] == JsonPrimitive("function") -> {
                                strictFunction(tool, responses)
                            }

                            else -> {
                                tool
                            }
                        }
                    },
                )
        }
        return search
    }

    private fun strictFunction(
        tool: JsonObject,
        responses: Boolean,
    ): JsonObject {
        val definition = if (responses) tool else tool["function"] as? JsonObject ?: return tool
        val strict = JsonObject(mapOf("strict" to JsonPrimitive(false)) + definition)
        return if (responses) strict else JsonObject(tool + ("function" to strict))
    }

    private data class Admission(
        val bytes: ByteArray,
        val excess: Long,
    )

    private val IMAGE_PLACEHOLDER = JsonObject(mapOf("type" to JsonPrimitive("image-placeholder")))

    private fun hasTools(
        body: JsonObject,
        messages: JsonArray?,
    ): Boolean =
        (body["tools"] as? JsonArray)?.isNotEmpty() == true ||
            messages?.any { item ->
                val message = item as? JsonObject
                (message?.get("role") as? JsonPrimitive)?.contentOrNull == "tool" ||
                    (message?.get("tool_calls") as? JsonArray)?.isNotEmpty() == true
            } == true

    private fun hasUnsupportedMedia(
        message: JsonObject?,
        responses: Boolean,
    ): Boolean =
        (message?.get("content") as? JsonArray)?.any { item ->
            val part = item as? JsonObject
            val type = (part?.get("type") as? JsonPrimitive)?.contentOrNull
            when (type) {
                "text", "input_text", "output_text" -> {
                    false
                }

                if (responses) "input_image" else "image_url" -> {
                    val url =
                        if (responses) {
                            part?.get(
                                "image_url",
                            )
                        } else {
                            (part?.get("image_url") as? JsonObject)?.get("url")
                        }
                    !IMAGE_DATA_URL.matches((url as? JsonPrimitive)?.contentOrNull.orEmpty())
                }

                else -> {
                    true
                }
            }
        } == true

    // Proven deployment inputs only. ArtifactVisionImageSource still verifies binding, hash,
    // magic, disclosure and size; this adapter does not fetch arbitrary URLs or accept files/audio.
    private val IMAGE_DATA_URL = Regex("data:image/(?:png|jpeg|webp);base64,[A-Za-z0-9+/]+={0,2}")

    private val ENDPOINTS = setOf(BuiltInModel.GENERATION_URL, BuiltInModel.RESPONSES_URL)
}

private fun budget(
    request: ModelRequest,
    encoder: RequestEncoder,
    excessBytes: (String) -> Long,
): EncodedModelRequest {
    var encoded = encoder.encode(request)
    var excess = if (request.model == BuiltInModel.MODEL_ID) excessBytes(encoded) else 0L
    if (excess <= 0) return EncodedModelRequest(encoded, request)
    val messages = request.messages.toMutableList()
    val latestBatch =
        maxOf(
            0,
            messages.indexOfLast { it.toolCalls.isNotEmpty() },
            messages.indexOfLast { it.role == ModelRole.USER },
        )

    fun omitImage(index: Int) {
        messages[index] = omitToolPixelsForSize(messages[index]) ?: return
        encoded = encoder.encode(request.copy(messages = messages.toList()))
        excess = excessBytes(encoded)
    }
    val observations =
        messages.indices.filter {
            messages[it].role == ModelRole.TOOL && messages[it].images.isNotEmpty()
        }
    for (index in observations.takeWhile { it < latestBatch }) {
        omitImage(index)
        if (excess <= 0) break
    }
    // Preserve the latest batch's full text and prefer its pixels over older output detail.
    if (excess > 0 && shortenHistoricalResults(messages, latestBatch, excess)) {
        encoded = encoder.encode(request.copy(messages = messages.toList()))
        excess = excessBytes(encoded)
    }
    for (index in observations.dropWhile { it < latestBatch }) {
        if (excess <= 0) break
        omitImage(index)
    }
    return EncodedModelRequest(encoded, request.copy(messages = messages.toList()))
}

private fun shortenHistoricalResults(
    messages: MutableList<ModelMessage>,
    latestBatch: Int,
    excess: Long,
): Boolean {
    var remaining = excess
    var changed = false
    for (index in 0 until latestBatch) {
        val message = messages[index]
        historicalToolPreview(message, 512)?.let { preview ->
            messages[index] = preview
            changed = true
            // Both protocols encode imageless tool text as a JSON string, including escaping and UTF-8.
            remaining -= jsonTextBytes(message.modelText) - jsonTextBytes(preview.modelText)
        }
        if (remaining <= 0) break
    }
    return changed
}

private fun jsonTextBytes(text: String): Long =
    JsonPrimitive(text)
        .toString()
        .toByteArray(Charsets.UTF_8)
        .size
        .toLong()
