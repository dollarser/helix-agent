package com.helix.app.agent

import com.helix.app.application.tools.ToolArgumentPreparation
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Rejected input is evidence, not an executable default. Only model-bound history sees the projection. */
internal object ToolHistoryArguments {
    private const val REJECTION = "argumentRejection"

    fun persist(
        builder: JsonObjectBuilder,
        raw: String,
    ) {
        val normalized = raw.ifBlank { "{}" }
        builder.put("arguments", normalized)
        try {
            com.helix.core.model.AssistantToolCall
                .requireReplayableArguments(normalized)
        } catch (_: IllegalArgumentException) {
            val shape = ToolArgumentPreparation.parseObject(raw)
            check(shape is ToolArgumentPreparation.Rejected)
            builder.put(REJECTION, shape.name)
        }
    }

    fun project(
        call: JsonObject,
        raw: String,
    ): String {
        val marker = call[REJECTION] ?: return raw.ifBlank { "{}" }
        val shape = ToolArgumentPreparation.parseObject(raw)
        require(shape is ToolArgumentPreparation.Rejected && marker == JsonPrimitive(shape.name)) {
            "tool argument rejection marker does not match stored arguments"
        }
        return buildJsonObject { put("__helix_rejected_arguments", shape.name) }.toString()
    }
}
