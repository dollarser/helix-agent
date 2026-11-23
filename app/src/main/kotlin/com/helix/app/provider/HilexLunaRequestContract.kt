package com.helix.app.provider

import com.helix.core.model.ModelMessage
import com.helix.core.model.ModelRole
import com.helix.provider.api.RequestEncoder
import com.helix.provider.api.historicalToolPreview
import com.helix.provider.api.omitToolPixelsForSize
import com.helix.provider.api.wire.WireRequest
import com.helix.provider.api.wire.WireRequestRejectedException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Deployment limits, not claims about the upstream model or other OpenAI endpoints. */
internal object HilexLunaRequestContract {
    private const val INPUT_BYTE_LIMIT = 250_000L

    /** Leave room for a second recent observation, tools and text; final admission uses the entire body. */
    fun screenshotByteTarget(
        provider: String?,
        model: String?,
    ): Int? =
        if (provider == BuiltInModel.PROVIDER_ID && model == BuiltInModel.MODEL_ID) {
            (INPUT_BYTE_LIMIT / 4 * 3 / 4).toInt()
        } else {
            null
        }

    /** Budget the per-send projection only. Calls, current results and durable history keep their identities. */
    fun budgetToolHistory(
        encoder: RequestEncoder,
        responses: Boolean,
    ) = RequestEncoder { request ->
        var encoded = encoder.encode(request)
        if (request.model != BuiltInModel.MODEL_ID) return@RequestEncoder encoded
        var excess = excessBytes(encoded, responses)
        if (excess <= 0) return@RequestEncoder encoded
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
            excess = excessBytes(encoded, responses)
        }
        val observations =
            messages.indices.filter {
                messages[it].role == ModelRole.TOOL && messages[it].images.isNotEmpty()
            }
        for (index in observations.takeWhile { it < latestBatch }) {
            omitImage(index)
            if (excess <= 0) return@RequestEncoder encoded
        }
        // Preserve the latest batch's full text and prefer its pixels over older output detail.
        if (shortenHistoricalResults(messages, latestBatch, excess)) {
            encoded = encoder.encode(request.copy(messages = messages.toList()))
            excess = excessBytes(encoded, responses)
        }
        for (index in observations.dropWhile { it < latestBatch }) {
            if (excess <= 0) break
            omitImage(index)
        }
        encoded
    }

    private fun excessBytes(
        encoded: String,
        responses: Boolean,
    ): Long {
        val body = Json.parseToJsonElement(encoded) as JsonObject
        return try {
            val normalized = normalizeBody(body, responses)
            framedSize(normalized, body, responses) - INPUT_BYTE_LIMIT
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
            if (framedSize(encoded, body, request.url == BuiltInModel.RESPONSES_URL) > INPUT_BYTE_LIMIT) {
                throw WireRequestRejectedException(WireRequestRejectedException.Reason.INPUT_TOO_LARGE)
            }
            WireRequest(request.method, request.url, request.headers, encoded)
        } else {
            request
        }
    }

    private fun normalizeBody(
        body: JsonObject,
        responses: Boolean,
    ): ByteArray {
        val fields = body.toMutableMap()
        val outputField = if (responses) "max_output_tokens" else "max_completion_tokens"
        val requested = (body[outputField] ?: body["max_tokens"]) as? JsonPrimitive
        val output = requested?.longOrNull ?: 4096L
        fields.remove("max_tokens")
        fields[outputField] = JsonPrimitive(output.coerceAtMost(16384L))
        val messages = body[if (responses) "input" else "messages"] as? JsonArray
        if (messages?.any { item -> hasUnsupportedMedia(item as? JsonObject, responses) } == true) {
            throw WireRequestRejectedException(WireRequestRejectedException.Reason.UNSUPPORTED_MEDIA)
        }
        if (!responses && hasTools(body, messages)) {
            fields["reasoning_effort"] = JsonPrimitive("none")
        }
        return JsonObject(fields).toString().toByteArray(Charsets.UTF_8)
    }

    private fun framedSize(
        encoded: ByteArray,
        body: JsonObject,
        responses: Boolean,
    ): Long {
        val messages = body[if (responses) "input" else "messages"] as? JsonArray
        return encoded.size.toLong() + 4096L + (messages?.size ?: 1) * 64L
    }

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
