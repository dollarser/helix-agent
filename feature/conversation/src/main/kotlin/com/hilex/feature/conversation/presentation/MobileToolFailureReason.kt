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
    return when {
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
