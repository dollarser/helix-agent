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
        val failure = if (status in imeDispatchFailures) imeFailureOutcome() else otherFailureOutcome(coordinateAction)
        failure.copy(auditDetail = if (coordinateAction) gestureAuditDetail else clickAuditDetail)
    }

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

private fun AutomationActionResult.imeFailureOutcome(): ToolExecutorResult.Failed {
    val facts =
        when (status) {
            AutomationActionStatus.TEXT_SET_IME_REJECTED -> {
                "Android acknowledged text insertion and returned false for IME submission."
            }

            AutomationActionStatus.TEXT_SET_IME_UNKNOWN -> {
                "Android acknowledged text insertion. IME submission acknowledgement was lost."
            }

            else -> {
                "Android returned false for IME submission. This call did not insert text."
            }
        }
    return ToolExecutorResult.Failed(
        "${status.name}: $facts Observe the field and page before choosing a visible control or suggestion. " +
            "Never blindly repeat text insertion or submission.",
        sideEffectFree = false,
        requiresReview = status == AutomationActionStatus.TEXT_SET_IME_UNKNOWN,
    )
}

private fun AutomationActionResult.otherFailureOutcome(coordinateAction: Boolean): ToolExecutorResult.Failed {
    val uncertain =
        status in
            setOf(
                AutomationActionStatus.ACTION_FAILED,
                AutomationActionStatus.ACTION_OUTCOME_UNKNOWN,
            )
    val inputHint = inputFailureHint(status)
    val message =
        if (status in missingServiceStatuses) {
            "${status.name}: ${missingTargetHint(status.name)}"
        } else if (status == AutomationActionStatus.SENSITIVE_UI) {
            "${status.name}: Helix refused this sensitive target before dispatch. No action was executed. " +
                "Screenshots do not grant permission or remove system restrictions."
        } else if (status == AutomationActionStatus.MAIN_DISPLAY_IN_USE) {
            "MAIN_DISPLAY_IN_USE: No launch dispatched. This app is visible on the main screen. " +
                "The user can allow moving it in Mobile Use display settings, or keep using it there. " +
                "Both displays share the same app data; never switch displays silently."
        } else if (status == AutomationActionStatus.BACKGROUND_DISPLAY_STALE) {
            "BACKGROUND_DISPLAY_STALE: No input dispatched. The owned display was replaced or released. " +
                "Observe the selected display again; never reuse its old tokens or replay an earlier effect."
        } else if (status == AutomationActionStatus.BACKGROUND_DISPLAY_UNAVAILABLE) {
            "BACKGROUND_DISPLAY_UNAVAILABLE: No input dispatched. Background mode needs Android 12+, " +
                "an authorized Root, computer ADB or Shizuku connection and the original active task. Check " +
                "that connection and task; " +
                "do not silently use the main screen."
        } else if (status == AutomationActionStatus.TOKEN_UNKNOWN) {
            "TOKEN_UNKNOWN: This token is not recognized in the active observation; no action was dispatched. " +
                "It may belong to an older observation or have been copied incorrectly; this code alone " +
                "does not prove time-based expiry. Obtain ui_find/ui_snapshot and copy the exact fresh token, " +
                "then act without another observation. For a known unique click selector use ui_click_match. " +
                "For scrolling find scrollable=true. Never reconstruct a token."
        } else if (status == AutomationActionStatus.ACTION_NOT_SUPPORTED) {
            unsupportedActionHint()
        } else if (inputHint != null) {
            inputHint
        } else if (status == AutomationActionStatus.STALE_TOKEN && coordinateAction) {
            staleCoordinateFrameHint()
        } else if (status == AutomationActionStatus.STALE_TOKEN) {
            "STALE_TOKEN: This observation is no longer actionable; no action was dispatched. " +
                "A later observation, attempted action or changed target can invalidate it. " +
                "Re-observe with ui_find/ui_snapshot and decide whether the action is still needed. " +
                "Use only the new token without an intervening observation, or ui_click_match " +
                "for a unique selector. Never reuse the stale token."
        } else if (status == AutomationActionStatus.TARGET_CHANGED) {
            "TARGET_CHANGED: The target changed before dispatch; no input was dispatched. " +
                "An ad or page transition may already have completed. Observe with ui_snapshot or ui_device and " +
                "decide whether the original action is still needed. Never replay old tokens or coordinates, " +
                "and do not treat this refusal as proof that an earlier action failed."
        } else {
            status.name
        }
    return ToolExecutorResult.Failed(message, sideEffectFree = !uncertain, requiresReview = uncertain)
}

private val imeDispatchFailures =
    setOf(
        AutomationActionStatus.IME_ENTER_REJECTED,
        AutomationActionStatus.TEXT_SET_IME_REJECTED,
        AutomationActionStatus.TEXT_SET_IME_UNKNOWN,
    )

/** A completed input operation is not evidence that the target accepted it or the task succeeded. */
internal fun automationActionOutputSchema(includeBackend: Boolean = false): JsonObject =
    buildJsonObject {
        put("type", JsonPrimitive("object"))
        put(
            "properties",
            buildJsonObject {
                put("status", actionLiteral("DISPATCHED"))
                put("effectStatus", actionLiteral("UNVERIFIED"))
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
        AutomationActionStatus.IME_ENTER_UNAVAILABLE -> {
            "IME_ENTER_UNAVAILABLE: This field exposed canImeEnter=false. This call dispatched neither text nor " +
                "submission. Use ui_snapshot or ui_find to check editableValue and visible actions. If filling " +
                "is still needed, use ui_set_text without submit. If already filled, keep the value. Choose a " +
                "visible submit control or matching suggestion only if observed, then verify the resulting state."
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
        put("observationRequired", JsonPrimitive(true))
        put(
            "nextObservation",
            JsonPrimitive("ui_wait for an expected label/state; ui_snapshot or ui_find; ui_device for visual results"),
        )
        put(
            "actionHint",
            JsonPrimitive(
                "Use nextObservation to observe the result. " +
                    "Never blindly replay a completed or uncertain effect.",
            ),
        )
    }

private fun staleCoordinateFrameHint(): String =
    "STALE_TOKEN: This coordinate frame is unknown, consumed or changed; no gesture was dispatched. " +
        "Call ui_device and copy its exact opaque frame, then recheck the current target before acting. " +
        "ui_snapshot/ui_find tokens and generation numbers are not coordinate frames. " +
        "Every attempted gesture consumes its frame; never reuse it or blindly replay an earlier effect."

private fun unsupportedActionHint(): String =
    "ACTION_NOT_SUPPORTED: This action was rejected as unsupported. Observe again with ui_snapshot or ui_find; " +
        "choose a target supporting the requested action (a scrollable container for ui_scroll). " +
        "For ui_system, check ui_device.systemActions; use back to close the shade when " +
        "dismiss_notification_shade is unavailable. " +
        "For scrolling, copy one of its advertised scrollDirections exactly: these " +
        "are viewport directions, " +
        "not finger motion, and a horizontal edge may expose only right/forward or left/backward. " +
        "Do not repeat the same call or guess coordinates."

private val missingServiceStatuses =
    setOf(AutomationActionStatus.SERVICE_NOT_CONNECTED, AutomationActionStatus.PRIVILEGED_SERVICE_UNAVAILABLE)
