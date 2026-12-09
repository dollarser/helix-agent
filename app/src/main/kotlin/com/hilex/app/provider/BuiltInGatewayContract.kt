package com.hilex.app.provider

import com.hilex.provider.api.wire.WireRequest
import com.hilex.provider.api.wire.WireRequestRejectedException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Deployment rules for the built-in gateway when serving [BuiltInModel.MODEL_ID]. */
internal object BuiltInGatewayContract {
    /** Validate the allowed media sources without changing the caller's encoded request. */
    fun validate(request: WireRequest) {
        if (request.method != "POST" || request.url !in ENDPOINTS) return
        val body = Json.parseToJsonElement(requireNotNull(request.body).toString(Charsets.UTF_8)) as JsonObject
        if ((body["model"] as? JsonPrimitive)?.contentOrNull != BuiltInModel.MODEL_ID) return
        val responses = request.url == BuiltInModel.RESPONSES_URL
        val messages = body[if (responses) "input" else "messages"] as? JsonArray
        if (messages?.any { hasUnsupportedMedia(it as? JsonObject, responses) } == true) {
            throw WireRequestRejectedException(WireRequestRejectedException.Reason.UNSUPPORTED_MEDIA)
        }
    }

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
