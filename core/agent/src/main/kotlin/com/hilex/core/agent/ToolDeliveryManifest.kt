package com.hilex.core.agent

import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.RequestContextManifest
import com.hilex.provider.api.ToolDeliveryObservation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Content-free, bounded history per ModelCall, including the actual projection of a size retry. */
internal class ToolDeliveryManifest(
    private val base: String?,
    private val store: suspend (String?) -> Unit,
) {
    private val attempts = sortedMapOf<Int, JsonObject>()

    val observer =
        ToolDeliveryObservation { attempt, written, request ->
            record(attempt, if (written) "BODY_WRITTEN" else "ENCODED", request)
        }

    suspend fun compiled(request: ModelRequest) {
        if (!record(0, "COMPILED", request)) store(base)
    }

    private suspend fun record(
        attempt: Int,
        stage: String,
        request: ModelRequest,
    ): Boolean {
        val tools = request.messages.withIndex().filter { it.value.role == ModelRole.TOOL }
        if (base == null || tools.isEmpty()) return false
        val entries =
            tools.takeLast(MAX_ENTRIES).map { (index, msg) ->
                buildJsonObject {
                    put("position", index + 1)
                    put("tool", requireNotNull(msg.toolName).value)
                    put("text", msg.toolTextPreview?.name ?: "INLINE")
                    put("images", msg.images.size)
                    val reasons =
                        (
                            listOfNotNull(msg.imageOmission?.name) + msg.toolMediaOmissions.map { it.name } +
                                msg.toolImageSelection
                                    ?.omitted
                                    .orEmpty()
                                    .map { it.name }
                        ).distinct()
                    if (reasons.isNotEmpty()) put("omitted", reasons.joinToString(", "))
                }
            }
        attempts[attempt] =
            buildJsonObject {
                put("attempt", attempt)
                put("stage", stage)
                put("other", tools.size - entries.size)
                put("results", JsonArray(entries))
            }
        val root = Json.parseToJsonElement(base).jsonObject
        val manifest = JsonObject(root + ("delivery" to JsonArray(attempts.values.toList()))).toString()
        val fits = manifest.toByteArray().size <= RequestContextManifest.MAX_SINGLE_LINE_BYTES
        if (fits) store(manifest)
        return fits
    }

    private companion object {
        const val MAX_ENTRIES = 32
    }
}
