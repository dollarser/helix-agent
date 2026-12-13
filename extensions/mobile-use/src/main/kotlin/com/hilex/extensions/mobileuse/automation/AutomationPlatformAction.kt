package com.hilex.extensions.mobileuse.automation

/** Once a platform call is entered, an exception is not proof that the target was unchanged. */
internal fun performPlatformAutomationAction(
    allowed: () -> Boolean = { true },
    action: () -> Boolean,
): AutomationActionResult {
    if (!allowed()) return AutomationActionResult(AutomationActionStatus.ACTION_NOT_DISPATCHED)
    return try {
        AutomationActionResult(
            if (action()) AutomationActionStatus.SUCCEEDED else AutomationActionStatus.ACTION_FAILED,
        )
    } catch (_: RuntimeException) {
        AutomationActionResult(AutomationActionStatus.ACTION_OUTCOME_UNKNOWN)
    }
}
