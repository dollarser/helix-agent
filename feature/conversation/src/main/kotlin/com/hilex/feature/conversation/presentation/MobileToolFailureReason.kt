package com.hilex.feature.conversation.presentation

import com.hilex.core.model.ToolCallState
import com.hilex.feature.conversation.R
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class MobileToolFailureReason(
    val label: Int,
    val field: String? = null,
)

private const val SCHEMA_PREFIX = "arguments violate the registered schema: "
private val fieldPath = Regex("""^\$\["([A-Za-z][A-Za-z0-9_]{0,63})"\]:""")
private val additionalField = Regex("""^\$: additional property '([A-Za-z][A-Za-z0-9_]{0,63})' is not allowed""")

internal fun mobileToolFailureReason(
    tool: String,
    state: ToolCallState?,
    summary: String?,
    arguments: String,
): MobileToolFailureReason? {
    if (summary == null) return null
    val timeout = if (tool in UI_TOOLS) timeoutReason(tool, arguments, state, summary) else null
    return when {
        timeout != null -> {
            MobileToolFailureReason(timeout)
        }

        state == ToolCallState.FAILED && tool in setOf("mobile_click", "mobile_long_press") &&
            (summary == "TARGET_CHANGED" || summary.startsWith("TARGET_CHANGED:")) -> {
            MobileToolFailureReason(R.string.tool_reason_target_changed)
        }

        state == ToolCallState.FAILED && tool in setOf("mobile_wait", "mobile_click", "mobile_long_press") &&
            summary == "AUTOMATION_WAIT_CANCELLED" -> {
            MobileToolFailureReason(R.string.tool_reason_wait_cancelled)
        }

        state == ToolCallState.DENIED && tool == "mobile_wait" -> {
            waitSchemaReason(summary)
        }

        else -> {
            null
        }
    }
}

/** Only a producer-confirmed timeout phase can justify saying that no action occurred. */
private fun timeoutReason(
    tool: String,
    arguments: String,
    state: ToolCallState?,
    summary: String,
): Int? {
    val screenshot =
        tool == "mobile_capture_series" || (
            tool == "mobile_screen" &&
                try {
                    (Json.parseToJsonElement(arguments) as? JsonObject)?.get("view") == JsonPrimitive("image")
                } catch (_: IllegalArgumentException) {
                    false
                }
        )
    val uncertain = if (screenshot) R.string.tool_timeout_image_uncertain else R.string.tool_timeout_uncertain
    val label =
        when (summary.substringBefore(':')) {
            "MOBILE_USE_TIMEOUT_READ_ONLY" -> R.string.tool_timeout_read_only

            "MOBILE_USE_TIMEOUT_BEFORE_DISPATCH",
            "tool deadline expired before executor submission; no effects were produced",
            -> if (screenshot) R.string.tool_timeout_image_unpublished else R.string.tool_timeout_before_dispatch

            "MOBILE_USE_TIMEOUT_UNCERTAIN",
            "tool exceeded its deadline; verify possible effects before retrying",
            -> uncertain

            else -> return null
        }
    return when (state) {
        ToolCallState.FAILED -> label
        ToolCallState.NEEDS_REVIEW -> uncertain
        else -> null
    }
}

private fun waitSchemaReason(summary: String): MobileToolFailureReason? {
    if (!summary.startsWith(SCHEMA_PREFIX)) return null
    val detail = summary.removePrefix(SCHEMA_PREFIX)
    val field = (fieldPath.find(detail) ?: additionalField.find(detail))?.groupValues?.get(1)
    return if (field == null) {
        MobileToolFailureReason(R.string.tool_reason_wait_schema)
    } else {
        MobileToolFailureReason(R.string.tool_reason_wait_field, field)
    }
}
