package com.hilex.feature.conversation.presentation

import com.hilex.core.model.ToolCallState
import com.hilex.feature.conversation.R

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
): MobileToolFailureReason? {
    if (summary == null) return null
    val timeout = if (tool in UI_TOOLS) timeoutReason(tool, state, summary) else null
    return when {
        timeout != null -> {
            MobileToolFailureReason(timeout)
        }

        state == ToolCallState.FAILED && tool == "ui_click_match" &&
            (summary == "TARGET_CHANGED" || summary.startsWith("TARGET_CHANGED:")) -> {
            MobileToolFailureReason(R.string.tool_reason_target_changed)
        }

        state == ToolCallState.FAILED && tool in setOf("ui_wait", "ui_click_match") &&
            summary == "AUTOMATION_WAIT_CANCELLED" -> {
            MobileToolFailureReason(R.string.tool_reason_wait_cancelled)
        }

        state == ToolCallState.DENIED && tool == "ui_wait" -> {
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
    state: ToolCallState?,
    summary: String,
): Int? {
    val screenshot = tool == "ui_screenshot"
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
