package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.automation.AutomationSnapshotNode
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val MAX_HINT_IDS = 3
private val resourceId = Regex("[A-Za-z0-9_.:/]{1,96}")

internal fun observedClickRefusal(
    matches: List<AutomationSnapshotNode>,
    targets: List<AutomationSnapshotNode>,
): ToolExecutorResult.Failed {
    val status = if (targets.isEmpty()) "TARGET_NOT_CLICKABLE" else "TARGET_AMBIGUOUS"
    val detail =
        buildString {
            append("$status: No click dispatched. Observed ${matches.size} matching nodes and ")
            append("${targets.size} distinct actionable click targets. ")
            if (targets.isEmpty()) {
                append("No enabled visible clickable match or ancestor resolved. ")
                append("Inspect ui_find/ui_snapshot for a visible control with a clickTargetToken.")
            } else {
                val ids =
                    targets
                        .asSequence()
                        .filterNot { it.redacted }
                        .mapNotNull { it.viewId }
                        .filter(resourceId::matches)
                        .distinct()
                        .take(MAX_HINT_IDS)
                        .toList()
                if (ids.isNotEmpty()) append("Observed target viewId examples: ${ids.joinToString()}. ")
                append("Use ui_find to narrow the selector to the intended target. Do not choose by order.")
            }
        }
    return ToolExecutorResult.Failed(detail, sideEffectFree = true)
}

/** Only observations available at this layer; privileged exact lookup does not expose capture statistics. */
internal fun clickMatchMiss(
    waitExpired: Boolean = false,
    pollCount: Int? = null,
    finalCaptureTruncated: Boolean? = null,
): ToolExecutorResult.Failed {
    val reason = if (waitExpired) "BOUNDED_WAIT_EXPIRED" else "IMMEDIATE_ZERO_MATCHES"
    val detail =
        buildString {
            append("TARGET_NOT_FOUND: $reason. No click dispatched. ")
            pollCount?.let { append("pollCount=$it. ") }
            finalCaptureTruncated?.let { append("finalCaptureTruncated=$it. ") }
            append("Inspect ui_snapshot for the current page and selector. ")
            if (waitExpired) {
                append("Expiry does not prove an earlier action failed; do not repeat the unchanged wait.")
            } else {
                append("If the control is still loading, use a bounded timeoutMillis on ui_click_match.")
            }
        }
    val evidence =
        buildJsonObject {
            put("clickMatchReason", reason)
            pollCount?.let { put("pollCount", it) }
            finalCaptureTruncated?.let { put("finalCaptureTruncated", it) }
        }
    return ToolExecutorResult.Failed(detail, sideEffectFree = true, auditDetail = evidence)
}

/** Pre-dispatch selector refusals only. Never use this helper for an uncertain input outcome. */
internal fun clickMatchRefusal(status: String): ToolExecutorResult.Failed {
    val hint =
        when (status) {
            "INCOMPLETE_SNAPSHOT" -> {
                "No click dispatched. The hierarchy was truncated, so the target could not be confirmed unique. " +
                    "Inspect a fresh ui_snapshot or ui_find and verify the intended control before acting."
            }

            "TARGET_AMBIGUOUS" -> {
                "No click dispatched. Inspect ui_find/ui_snapshot and narrow the selector " +
                    "with an observed viewId, exact text or other attributes; packageName pins the app. " +
                    "Do not choose the first match or guess coordinates."
            }

            "TARGET_NOT_CLICKABLE" -> {
                "No click dispatched. Inspect the latest ui_find/ui_snapshot for " +
                    "an actionable parent via clickTargetToken; scroll a fresh container for offscreen targets."
            }

            "STALE_TOKEN", "TOKEN_UNKNOWN" -> {
                "No click dispatched. The token resolved internally by ui_click_match was no longer actionable. " +
                    "Inspect the selected display with ui_snapshot or ui_find before deciding whether to click."
            }

            "INVALID_QUERY" -> {
                "No click dispatched. Check the selector against the tool schema and latest observation."
            }

            else -> {
                missingTargetHint(status)
            }
        }
    return ToolExecutorResult.Failed(if (hint == null) status else "$status: $hint", sideEffectFree = true)
}
