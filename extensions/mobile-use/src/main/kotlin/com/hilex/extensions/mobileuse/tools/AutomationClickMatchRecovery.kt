package com.hilex.extensions.mobileuse.tools

import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Only observations available at this layer; privileged exact lookup does not expose capture statistics. */
internal fun clickMatchMiss(
    waitExpired: Boolean = false,
    pollCount: Int? = null,
    finalCaptureTruncated: Boolean? = null,
): ToolExecutorResult.Failed {
    val reason = if (waitExpired) "BOUNDED_WAIT_EXPIRED" else "IMMEDIATE_ZERO_MATCHES"
    val detail =
        buildString {
            append("NO_MATCH: $reason. dispatch=none; effect=unverified. ")
            pollCount?.let { append("pollCount=$it. ") }
            finalCaptureTruncated?.let { append("finalCaptureTruncated=$it. ") }
            append("Inspect mobile_screen for the current page and selector. ")
            if (waitExpired) {
                append("Expiry does not prove an earlier action failed; do not repeat the unchanged wait.")
            } else {
                append("If the control is still loading, use a bounded timeoutMs on mobile_click.")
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
