package com.helix.extensions.mobileuse.tools

/** Distinguish a missing object from a platform service refusal before recommending recovery. */
internal fun missingTargetHint(status: String): String? =
    if (status == "SERVICE_NOT_CONNECTED") {
        "Open Helix System permissions and check Accessibility. If already enabled but disconnected, " +
            "turn the Helix service off and on in Android settings, then return. " +
            "After reconnection, obtain a fresh observation; do not replay the previous action automatically. " +
            "ui_device can report an already authorized independent backend; do not expand permissions " +
            "or silently switch backends."
    } else if (status == "TARGET_UNAVAILABLE") {
        "No actionable app or window was found. If launch was already dispatched, use a fresh observation " +
            "or a bounded ui_wait for an expected control. " +
            "Otherwise open the intended authorized app with ui_launch. " +
            "This does not mean the backend lacks the capability."
    } else if (status == "PRIVILEGED_SERVICE_UNAVAILABLE") {
        "The privileged process cannot access Android's window or accessibility service. " +
            "No input was dispatched. Root UID alone does not prove system-service access. " +
            "Check the Root manager's SELinux/service configuration or the selected shell backend, " +
            "then reconnect and observe again. Do not repeat input or silently switch backends."
    } else {
        null
    }
