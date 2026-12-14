package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.automation.AutomationActionResult
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Shared effect truth for semantic and physical operations; never infer rollback or replay. */
internal fun AutomationActionResult.toToolOutcome(coordinateAction: Boolean = false): ToolExecutorResult =
    if (status == AutomationActionStatus.SUCCEEDED) {
        ToolExecutorResult.Completed(dispatchedActionPayload())
    } else {
        val failure = otherFailureOutcome(coordinateAction)
        failure.copy(auditDetail = if (coordinateAction) gestureAuditDetail else clickAuditDetail)
    }

/** Action receipt fields are public result facts, including when enriched after dispatch. */
internal fun ToolExecutorResult.Completed.withActionOutput(receipt: JsonObject): ToolExecutorResult.Completed =
    copy(output = receipt, modelContent = receipt)

internal val AutomationActionResult.clickAuditDetail: JsonObject?
    get() = privilegedClickReason?.let { buildJsonObject { put("privilegedClickReason", JsonPrimitive(it.value)) } }

private val AutomationActionResult.gestureAuditDetail: JsonObject?
    get() =
        privilegedGestureReason?.let { reason ->
            // A refused later DOWN belongs to an already attempted gesture, even between taps.
            val phase =
                when (status) {
                    AutomationActionStatus.TARGET_CHANGED,
                    AutomationActionStatus.GESTURE_OCCLUDED,
                    -> "BEFORE_FIRST_DOWN"

                    AutomationActionStatus.ACTION_OUTCOME_UNKNOWN -> "DURING_INPUT"

                    else -> return@let null
                }
            buildJsonObject {
                put("privilegedGestureReason", JsonPrimitive(reason.name))
                put("privilegedGesturePhase", JsonPrimitive(phase))
            }
        }

private val uncertainReceipts =
    mapOf(
        AutomationActionStatus.PLATFORM_REJECTED to "Android rejected the attempted action.",
        AutomationActionStatus.ACTION_FAILED to "Android returned false for the attempted action.",
        AutomationActionStatus.ACTION_OUTCOME_UNKNOWN to "No conclusive action receipt is available.",
    )

private fun AutomationActionResult.otherFailureOutcome(coordinateAction: Boolean): ToolExecutorResult.Failed {
    val receipt = uncertainReceipts[status]
    if (receipt != null) {
        return ToolExecutorResult.Failed(
            "${status.name}: $receipt The effect is unknown. Do not replay the action. " +
                "Use an authorized read (mobile_screen or mobile_find) to check the requested result.",
            sideEffectFree = false,
            requiresReview = true,
        )
    }
    val inputHint = inputFailureHint(status)
    val message =
        if (status in missingServiceStatuses) {
            "${status.name}: ${missingTargetHint(status.name)}"
        } else if (status == AutomationActionStatus.SENSITIVE_UI) {
            "${status.name}: Helix refused this sensitive target before dispatch. No action was executed. " +
                "Screenshots do not grant permission or remove system restrictions."
        } else if (status == AutomationActionStatus.MAIN_DISPLAY_IN_USE) {
            "MAIN_DISPLAY_IN_USE: No launch dispatched. Android reported an app window or task on the main screen. " +
                "The user can allow moving it in Mobile Use display settings, or keep using it there. " +
                "Both displays share the same app data; never switch displays silently."
        } else if (status.name in backgroundPreflightStatuses) {
            "${status.name}: ${missingTargetHint(status.name)}"
        } else if (status == AutomationActionStatus.TOKEN_UNKNOWN) {
            "TOKEN_UNKNOWN: This token is not recognized in the active observation; no action was dispatched. " +
                "It may belong to an older observation or have been copied incorrectly; this code alone " +
                "does not prove time-based expiry. Obtain mobile_find/mobile_screen and copy the exact fresh token, " +
                "then act without another observation. For a known unique click selector use " +
                "mobile_click with target.selector. " +
                "For scrolling find scrollable=true. Never reconstruct a token."
        } else if (status == AutomationActionStatus.ACTION_NOT_SUPPORTED) {
            unsupportedActionHint()
        } else if (inputHint != null) {
            inputHint
        } else if (status == AutomationActionStatus.STALE_TOKEN && coordinateAction) {
            STALE_COORDINATE_FRAME_HINT
        } else if (status == AutomationActionStatus.STALE_TOKEN) {
            "STALE_TOKEN: This observation is no longer actionable; no action was dispatched. " +
                "A later observation, attempted action or changed target can invalidate it. " +
                "Re-observe with mobile_find/mobile_screen and decide whether the action is still needed. " +
                "Use only the new token without an intervening observation, or mobile_click with target.selector " +
                "for a unique selector. Never reuse the stale token."
        } else if (status == AutomationActionStatus.TARGET_CHANGED) {
            "TARGET_CHANGED: The target changed before dispatch; no input was dispatched. " +
                "An ad or page transition may already have completed. Observe with mobile_screen and " +
                "decide whether the original action is still needed. Never replay old tokens or coordinates, " +
                "and do not treat this refusal as proof that an earlier action failed."
        } else {
            status.name
        }
    return ToolExecutorResult.Failed(message, sideEffectFree = true)
}

/** A completed input operation is not evidence that the target accepted it or the task succeeded. */
internal fun automationActionOutputSchema(includeBackend: Boolean = false): JsonObject =
    buildJsonObject {
        put("type", JsonPrimitive("object"))
        put(
            "properties",
            buildJsonObject {
                put("status", actionLiteral("DISPATCHED"))
                put("effectStatus", actionLiteral("UNVERIFIED"))
                put("dispatch", actionLiteral("sent"))
                put("effect", actionLiteral("unverified"))
                put(
                    "observationRequired",
                    buildJsonObject {
                        put("type", JsonPrimitive("boolean"))
                        put("enum", JsonArray(listOf(JsonPrimitive(true))))
                    },
                )
                put("nextObservation", actionText(128))
                put("actionHint", actionText(384))
                if (includeBackend) put("backend", actionText(16))
                if (includeBackend) put("actionPackage", actionText(255))
            },
        )
        put(
            "required",
            JsonArray(
                listOf("status", "effectStatus", "observationRequired", "nextObservation", "actionHint")
                    .map(::JsonPrimitive),
            ),
        )
        put("additionalProperties", JsonPrimitive(false))
    }

private fun actionLiteral(value: String) =
    buildJsonObject {
        put("type", JsonPrimitive("string"))
        put("enum", JsonArray(listOf(JsonPrimitive(value))))
    }

private fun actionText(maximum: Int) =
    buildJsonObject {
        put("type", JsonPrimitive("string"))
        put("maxLength", JsonPrimitive(maximum))
    }

private fun inputFailureHint(status: AutomationActionStatus): String? =
    when (status) {
        AutomationActionStatus.IME_ACTION_UNAVAILABLE -> {
            "IME_ACTION_UNAVAILABLE: No editor action was dispatched. Observe the page for a visible submit control."
        }

        AutomationActionStatus.TEXT_INPUT_UNAVAILABLE -> {
            "TEXT_INPUT_UNAVAILABLE: The selected display or backend has no active " +
                "input connection. No text was dispatched."
        }

        AutomationActionStatus.GESTURE_OCCLUDED -> {
            "GESTURE_OCCLUDED: Another window covers the intended path; no input dispatched. " +
                "Observe the owned display's windows and choose a visible authorized path."
        }

        else -> {
            null
        }
    }

private fun dispatchedActionPayload() =
    buildJsonObject {
        put("status", JsonPrimitive("DISPATCHED"))
        put("effectStatus", JsonPrimitive("UNVERIFIED"))
        put("dispatch", JsonPrimitive("sent"))
        put("effect", JsonPrimitive("unverified"))
        put("observationRequired", JsonPrimitive(true))
        put(
            "nextObservation",
            JsonPrimitive(
                "mobile_wait for expected state; mobile_find or mobile_screen(view=image) for visual results",
            ),
        )
        put(
            "actionHint",
            JsonPrimitive(
                "Use nextObservation to observe the result. " +
                    "Never blindly replay a completed or uncertain effect.",
            ),
        )
    }

private const val STALE_COORDINATE_FRAME_HINT =
    "STALE_TOKEN: This coordinate frame is unknown, consumed or changed; no gesture was dispatched. " +
        "Call mobile_screen(view=summary) and copy its exact opaque frame, then recheck the current " +
        "target before acting. " +
        "mobile_screen/mobile_find tokens and generation numbers are not coordinate frames. " +
        "Every attempted gesture consumes its frame; never reuse it or blindly replay an earlier effect."

private fun unsupportedActionHint(): String =
    "ACTION_NOT_SUPPORTED: This action was rejected as unsupported. Observe again with mobile_screen or mobile_find; " +
        "choose a target supporting the requested action (a scrollable container for mobile_scroll). " +
        "For mobile_system, check mobile_screen(view=summary).systemActions; use back to close the shade when " +
        "dismiss_notification_shade is unavailable. " +
        "For scrolling, copy one of its advertised scrollDirections exactly: these " +
        "are viewport directions, " +
        "not finger motion, and a horizontal edge may expose only right/forward or left/backward. " +
        "Do not repeat the same call or guess coordinates."

private val missingServiceStatuses =
    setOf(AutomationActionStatus.SERVICE_NOT_CONNECTED, AutomationActionStatus.PRIVILEGED_SERVICE_UNAVAILABLE)
