package com.hilex.tools.framework

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Project executor metadata at the host boundary. Neither keys nor arbitrary primitive values pass through. */
internal object ExecutionDetailLog {
    private val flags =
        setOf(
            "finalCaptureTruncated",
            "isolated",
            "requestSent",
            "responseReceived",
            "observerNotified",
            "completeSet",
            "mcpServerResultError",
            "mcpStructuredResult",
            "mcpConnectionClosed",
        )
    private val counts =
        setOf(
            "pollCount",
            "observedAtEpochMillis",
            "sourceBytes",
            "inputBytes",
            "outputBytes",
            "sizeBytes",
            "version",
            "executorRunning",
            "executorAbandonedRunning",
            "connectionAttempts",
            "mcpResultBlocks",
            "mcpConnectionAttempts",
            "unresolvedChildCount",
            "admittedChildCount",
        )
    private val limits = setOf("timeoutMs", "memoryBytes", "maxSourceBytes", "maxInputBytes", "maxOutputBytes")
    private val hashes =
        setOf("sourceSha256", "inputSha256", "outputSha256", "sha256", "hash", "a2aSkillHash", "a2aCardHash")
    private val digest = Regex("[0-9a-f]{64}")
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val codes =
        mapOf(
            "access" to setOf("native", "isolated"),
            "clickMatchReason" to setOf("BOUNDED_WAIT_EXPIRED", "IMMEDIATE_ZERO_MATCHES"),
            "privilegedGesturePhase" to setOf("BEFORE_FIRST_DOWN", "DURING_INPUT"),
            "privilegedGestureReason" to
                setOf("WINDOW_MISMATCH", "ORIGINAL_WINDOW_MISSING", "DISPLAY_MAPPING_CHANGED", "GESTURE_OCCLUDED"),
            "status" to
                setOf(
                    "SUCCESS",
                    "TIMEOUT",
                    "INTERRUPTED",
                    "OOM",
                    "JS_ERROR",
                    "OUTPUT_LIMIT",
                    "CRASHED",
                    "CANCELLED",
                    "REQUEST_REJECTED",
                    "BIND_FAILED",
                    "UNKNOWN",
                    "NATIVE_HOST_BUSY",
                    "saved",
                    "refused",
                ),
            "cancelSource" to
                setOf(
                    "CANCEL_SIGNAL",
                    "PRESENTATION_LEASE_RETIRED",
                    "PRESENTATION_EXECUTION_NOT_ALLOWED",
                    "OBSERVATION_ADMISSION_STOPPED",
                    "THREAD_INTERRUPTED",
                    "CALL_DEADLINE_BUDGET",
                    "WAIT_TIMEOUT",
                    "DEADLINE_BEFORE_OBSERVATION",
                    "DEADLINE_BEFORE_DISPATCH",
                    "DEADLINE_BEFORE_SUBMISSION",
                    "WATCHDOG_DEADLINE",
                    "DISPATCH_THREAD_INTERRUPTED",
                    "WATCHDOG_CANCEL_SIGNAL",
                    "CANCEL_SIGNAL_BEFORE_EXECUTION",
                ),
            "reason" to JobObservationReason.entries.map { it.name }.toSet(),
            "errorCode" to
                setOf(
                    "LISTING_CHANGED",
                    "CURSOR_CYCLE",
                    "LIMIT_EXCEEDED",
                    "INVALID_CONTINUATION",
                    "SOURCE_CHANGED",
                    "JSON_RPC_ERROR",
                ),
        )
    private val clickStages =
        setOf(
            "WINDOW_BEFORE_CAPTURE",
            "GUARD_BEFORE_CAPTURE",
            "TARGET_UNAVAILABLE",
            "WINDOW_AFTER_CAPTURE",
            "GUARD_AFTER_CAPTURE",
            "NODE_FINGERPRINT",
            "CLICK_ANCHOR",
            "DISPATCH_WINDOW",
            "DISPATCH_STALE_TOKEN",
            "SNAPSHOT_TOKEN_MISSING",
            "SNAPSHOT_REFUSED",
        )
    private val fingerprintFields =
        setOf(
            "depth",
            "className",
            "text",
            "hintText",
            "isShowingHintText",
            "contentDescription",
            "viewId",
            "bounds",
            "clickable",
            "longClickable",
            "editable",
            "scrollable",
            "enabled",
            "range",
            "canSetProgress",
            "redacted",
            "canImeEnter",
            "checkable",
            "checked",
            "scrollDirections",
        )

    fun project(detail: JsonObject): JsonObject =
        buildJsonObject {
            for (key in flags) detail.literal(key)?.booleanOrNull?.let { put(key, it) }
            for (key in counts) detail.nonNegative(key)?.let { put(key, it) }
            for ((key, allowed) in codes) detail.text(key)?.takeIf { it in allowed }?.let { put(key, it) }
            putIdentities(detail)
            for (key in listOf("protocolErrorCode", "servicePid")) {
                detail
                    .literal(key)
                    ?.content
                    ?.toIntOrNull()
                    ?.let { put(key, it) }
            }
            detail.text("privilegedClickReason")?.takeIf(::validClickReason)?.let { put("privilegedClickReason", it) }
            (detail["limits"] as? JsonObject)?.let { putLimits(it) }
        }

    private fun JsonObjectBuilder.putIdentities(detail: JsonObject) {
        for (key in hashes) {
            val value = detail.text(key) ?: continue
            val absent = value.isEmpty() && (key == "inputSha256" || key == "outputSha256")
            if (absent || digest.matches(value)) put(key, value)
        }
        for (key in listOf("executionId", "planId", "a2aAgentId")) {
            detail.text(key)?.takeIf(uuid::matches)?.let { put(key, it) }
        }
    }

    private fun JsonObjectBuilder.putLimits(values: JsonObject) {
        val selected = buildJsonObject { for (key in limits) values.nonNegative(key)?.let { put(key, it) } }
        if (selected.isNotEmpty()) put("limits", selected)
    }

    private fun validClickReason(value: String): Boolean =
        when {
            value in clickStages -> {
                true
            }

            value.startsWith("NODE_FINGERPRINT:") -> {
                val fields = value.substringAfter(':').split(',')
                fields.all { it in fingerprintFields } && fields.distinct().size == fields.size
            }

            else -> {
                false
            }
        }

    private fun JsonObject.literal(key: String) =
        (this[key] as? JsonPrimitive)?.takeIf { !it.isString && it.content.length <= 20 }

    private fun JsonObject.text(key: String) =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString && it.content.length <= 512 }?.content

    private fun JsonObject.nonNegative(key: String) = literal(key)?.longOrNull?.takeIf { it >= 0 }
}
