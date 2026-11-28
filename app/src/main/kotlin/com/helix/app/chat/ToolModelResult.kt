package com.helix.app.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Model projection only. Full verified payloads remain in tool_results for UI/audit/recovery. */
internal object ToolModelResult {
    private val omitted =
        mapOf(
            "write" to setOf("usageBytesAfter", "encoding", "mimeType"),
            "edit" to setOf("usageBytesAfter"),
            "files_copy" to setOf("usageBytesAfter"),
            "files_move" to setOf("usageBytesAfter"),
            "files_delete" to setOf("usageBytesAfter"),
            "files_extract" to setOf("usageBytesAfter"),
            "files_archive" to setOf("usageBytesAfter"),
        )

    fun project(
        name: String,
        payload: String,
        reference: String? = null,
    ): String {
        if (name == ToolResultReadTool.NAME) return payload
        val projected = projectEnvelope(name, payload)
        return if (reference != null && projected.toByteArray().size > MAX_INLINE_BYTES) {
            // Offsets and preview always address the saved original, never the transformed envelope.
            largePayload(name, payload, reference)
        } else {
            projected
        }
    }

    @Suppress("ReturnCount") // Independent lossless fallbacks for unknown output formats.
    private fun projectEnvelope(
        name: String,
        payload: String,
    ): String {
        val excluded = omitted[name].orEmpty()
        if (excluded.isEmpty() && name != "code_javascript_run") return payload
        val document =
            try {
                Json.parseToJsonElement(payload) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            }
        // Never slice serialized JSON or recursively remove user content with matching keys.
        if (name == "code_javascript_run" && document != null) {
            val result = document["result"] as? JsonPrimitive
            val decoded =
                result?.takeIf { it.isString }?.let {
                    runCatching {
                        Json.parseToJsonElement(
                            it.content,
                        )
                    }.getOrNull()
                }
            if (decoded != null) return JsonObject(document - "outputBytes" + ("result" to decoded)).toString()
        }
        return document
            ?.let { JsonObject(it.filterKeys { key -> key !in excluded }).toString() }
            ?: payload
    }

    private fun largePayload(
        name: String,
        payload: String,
        reference: String,
    ): String {
        val document = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
        return buildJsonObject {
            if (name == "goal_get") {
                (document?.get("goal") as? JsonObject)?.let { goal ->
                    put("goal", JsonObject(goal.filterKeys { it == "id" || it == "revision" }))
                }
            }
            var remaining = 4096
            IMPORTANT_FIELDS.forEach { key ->
                val value = document?.get(key)
                val bounded =
                    if (value is JsonPrimitive && value.isString &&
                        value.content.codePointCount(0, value.content.length) > 512
                    ) {
                        JsonPrimitive(value.content.substring(0, value.content.offsetByCodePoints(0, 512)) + "…")
                    } else {
                        value
                    }
                val bytes = bounded?.toString()?.toByteArray()?.size ?: 0
                if (bounded != null && bytes <= remaining) {
                    put(key, bounded)
                    remaining -= bytes
                }
            }
            (document?.get("truncated") as? JsonPrimitive)?.booleanOrNull?.let { put("sourceTruncated", it) }
            put("truncated", true)
            put("contentKind", "tool_result")
            put("paginationScope", "result_body")
            put("resultRef", reference)
            put("readTool", ToolResultReadTool.NAME)
            put("readHint", ToolResultReadTool.PAGINATION_HINT)
            put("totalCharacters", payload.codePointCount(0, payload.length))
            put("preview", payload.substring(0, payload.offsetByCodePoints(0, PREVIEW_CHARACTERS)))
            put("nextOffset", PREVIEW_CHARACTERS)
        }.toString()
    }

    private const val MAX_INLINE_BYTES = 32_768
    private const val PREVIEW_CHARACTERS = 2048
    private val IMPORTANT_FIELDS =
        setOf(
            "state",
            "status",
            "exitCode",
            "failureCode",
            "deliveryErrorCode",
            "sideEffectFree",
            "requiresReview",
            "jobId",
            "executionId",
            "logRef",
            "logReadTool",
            "logTruncated",
            "logUnavailable",
            "error",
            "execution",
        )
}
