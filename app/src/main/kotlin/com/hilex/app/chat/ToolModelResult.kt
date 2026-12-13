package com.hilex.app.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Model projection only. Full verified payloads remain in tool_results for UI/audit/recovery. */
internal object ToolModelResult {
    fun project(
        name: String,
        payload: String,
        reference: String? = null,
    ): String = if (inlineLimited(name, payload)) preview(name, payload, reference).toString() else payload

    fun inlineLimited(
        name: String,
        payload: String,
    ): Boolean =
        name != ToolResultReadTool.NAME && com.hilex.core.agent.TokenEstimator
            .utf8Bytes(payload) > MAX_INLINE_BYTES

    /** History has no authority to advertise (or deny) the reader for a future request. */
    fun savedPreview(
        name: String,
        payload: String,
        maxCharacters: Int = PREVIEW_CHARACTERS,
    ): JsonObject = JsonObject(preview(name, payload, null, maxCharacters) - "paginationUnavailable")

    fun preview(
        name: String,
        payload: String,
        reference: String?,
        maxCharacters: Int = PREVIEW_CHARACTERS,
    ): JsonObject {
        val total = payload.codePointCount(0, payload.length)
        val shown = minOf(total, maxCharacters)
        val document = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
        return buildJsonObject {
            if (name == "goal_get") {
                (document?.get("goal") as? JsonObject)?.let { goal ->
                    val identity = JsonObject(goal.filterKeys { it == "id" || it == "revision" })
                    if (identity.toString().length <= 512) put("goal", identity)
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
            if (reference == null) {
                put("paginationUnavailable", "No accessible saved result reader or reference for this request.")
            } else {
                put("resultRef", reference)
                put("readTool", ToolResultReadTool.NAME)
                put("readHint", ToolResultReadTool.PAGINATION_HINT)
                put("nextOffset", shown)
            }
            put("totalCharacters", total)
            put("previewCharacters", shown)
            put("preview", payload.substring(0, payload.offsetByCodePoints(0, shown)))
        }
    }

    private const val MAX_INLINE_BYTES = 32_768
    private const val PREVIEW_CHARACTERS = 2048
    private val IMPORTANT_FIELDS =
        setOf(
            "state",
            "status",
            "view",
            "captureComplete",
            "hasMoreResults",
            "observedMatches",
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
