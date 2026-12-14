package com.hilex.extensions.mobileuse.tools

import com.hilex.extensions.mobileuse.automation.AutomationDisplayIssue

/** Distinguish a missing object from a platform service refusal before recommending recovery. */
internal fun missingTargetHint(
    status: String,
    background: Boolean = false,
    evidence: AutomationDisplayIssue? = null,
): String? =
    if (status == "SERVICE_NOT_CONNECTED") {
        "Open Helix System permissions and check Accessibility. If already enabled but disconnected, " +
            "turn the Helix service off and on in Android settings, then return. " +
            "After reconnection, obtain a fresh observation; do not replay the previous action automatically. " +
            "mobile_screen(view=summary) can report an already authorized independent backend; do not " +
            "expand permissions " +
            "or silently switch backends."
    } else if (status == "TARGET_UNAVAILABLE") {
        val display = if (background) "owned background display" else "selected display"
        val fact =
            when (evidence) {
                AutomationDisplayIssue.SCOPED_WINDOW_UNCONFIRMED -> {
                    "No readable window on the $display; this scoped read did not use whole-display task lookup."
                }

                AutomationDisplayIssue.NO_VISIBLE_APP_WINDOW_OR_TASK -> {
                    "No app window or visible task was reported on the $display."
                }

                AutomationDisplayIssue.MULTIPLE_VISIBLE_TASKS -> {
                    "Multiple visible tasks were reported on the $display; no unique target was confirmed."
                }

                AutomationDisplayIssue.TASK_METADATA_UNAVAILABLE -> {
                    "No readable window was found on the $display and task metadata could not be read."
                }

                else -> {
                    "No actionable app or window was confirmed on the $display."
                }
            }
        "$fact This does not prove the app is closed. " +
            "If launch was dispatched, use bounded mobile_wait(condition=present, " +
            "package=target) to check for the app; " +
            "if still unconfirmed, report that observation, not a launch failure. " +
            "Otherwise, if the task needs entry to that authorized app and the display " +
            "is ready, use mobile_launch once. " +
            "Do not launch for close/status-only tasks or switch displays."
    } else if (status in backgroundPreflightStatuses) {
        backgroundPreflightHint(status)
    } else if (status == "PRIVILEGED_SERVICE_UNAVAILABLE") {
        "The privileged process cannot access Android's window or accessibility service. " +
            "No input was dispatched. Root UID alone does not prove system-service access. " +
            "Check the Root manager's SELinux/service configuration or the selected shell backend, " +
            "then reconnect and observe again. Do not repeat input or silently switch backends."
    } else {
        null
    }

internal val backgroundPreflightStatuses =
    setOf(
        "BACKGROUND_DISPLAY_UNAVAILABLE",
        "BACKGROUND_DISPLAY_STALE",
        "BACKGROUND_ANDROID_UNSUPPORTED",
        "BACKGROUND_BACKEND_UNAVAILABLE",
    )

private fun backgroundPreflightHint(status: String): String {
    val fact =
        when (status) {
            "BACKGROUND_ANDROID_UNSUPPORTED" -> {
                "The selected background display requires Android 12 or later."
            }

            "BACKGROUND_BACKEND_UNAVAILABLE" -> {
                "The background shell backend is not ready. Check its connection and authorization."
            }

            "BACKGROUND_DISPLAY_STALE" -> {
                "The original display binding is stale. Obtain a fresh display observation."
            }

            else -> {
                "Could not obtain the selected background display. Check the original task and display connection."
            }
        }
    return "$fact No input dispatched. Launching the app cannot fix this refusal. Do not switch to the main screen."
}

internal fun screenshotFailureHint(status: String): String =
    when (status) {
        "STALE_TOKEN", "STALE_FRAME", "FRAME_STALE", "TARGET_CHANGED", "CAPTURE_MAPPING_CHANGED" -> {
            "The capture frame or target changed or is no longer valid. Call " +
                "mobile_screen(view=image) for a fresh single screenshot, or start a new series if needed."
        }

        "WINDOW_CAPTURE_REQUIRES_API_34_OR_WHOLE_PHONE_GRANT", "WINDOW_CAPTURE_REQUIRES_ACCESSIBILITY_API_34" -> {
            "Scoped window capture requires Android 14 or later and a connected Accessibility service. " +
                "Use authorized mobile_screen or mobile_find for semantic evidence. If pixels are essential, " +
                "report that visual verification is unavailable."
        }

        else -> {
            missingTargetHint(status) ?: "No image was returned. Use authorized semantic observations if available."
        }
    }
