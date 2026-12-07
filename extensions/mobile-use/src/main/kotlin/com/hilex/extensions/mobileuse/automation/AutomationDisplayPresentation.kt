package com.hilex.extensions.mobileuse.automation

/** Disposable host facts only. Never a grant, task state, snapshot or execution target. */
enum class AutomationDisplayLifecycle {
    CREATING,
    ACTIVE,
    RELEASED,
    CONNECTION_LOST,
    RELEASE_UNKNOWN,
    UNAVAILABLE,
    UNKNOWN,
}

enum class AutomationDisplayIssue {
    TARGET_UNAVAILABLE,
    SCOPED_WINDOW_UNCONFIRMED,
    NO_VISIBLE_APP_WINDOW_OR_TASK,
    MULTIPLE_VISIBLE_TASKS,
    TASK_METADATA_UNAVAILABLE,
    MAIN_DISPLAY_IN_USE,
    BACKGROUND_ANDROID_UNSUPPORTED,
    BACKGROUND_BACKEND_UNAVAILABLE,
    BACKGROUND_DISPLAY_STALE,
    BACKGROUND_DISPLAY_UNAVAILABLE,
}

internal fun backgroundTargetEvidence(status: String): AutomationDisplayIssue? =
    when (status) {
        "SCOPED_WINDOW_UNCONFIRMED" -> AutomationDisplayIssue.SCOPED_WINDOW_UNCONFIRMED
        "NO_VISIBLE_APP_WINDOW_OR_TASK" -> AutomationDisplayIssue.NO_VISIBLE_APP_WINDOW_OR_TASK
        "MULTIPLE_VISIBLE_TASKS" -> AutomationDisplayIssue.MULTIPLE_VISIBLE_TASKS
        "TASK_METADATA_UNAVAILABLE" -> AutomationDisplayIssue.TASK_METADATA_UNAVAILABLE
        else -> null
    }

data class AutomationDisplayPresentation(
    val sessionId: String,
    val turnId: String,
    val lifecycle: AutomationDisplayLifecycle,
    val generation: Long,
    val lastObservedPackage: String? = null,
    val issue: AutomationDisplayIssue? = null,
)
