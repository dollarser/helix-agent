package com.hilex.feature.conversation.presentation

/** Transient host display lifecycle, kept separate from durable Turn state and saved observations. */
enum class DisplayExecutionState { CREATING, ACTIVE, RELEASED, CONNECTION_LOST, RELEASE_UNKNOWN, UNAVAILABLE, UNKNOWN }

enum class DisplayExecutionIssue {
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

data class DisplayExecutionUi(
    val sessionId: String,
    val turnId: String,
    val state: DisplayExecutionState,
    val lastObservedPackage: String? = null,
    val generation: Long = 0,
    val issue: DisplayExecutionIssue? = null,
)

fun mergeDisplayExecution(
    previous: List<DisplayExecutionUi>,
    value: DisplayExecutionUi,
): List<DisplayExecutionUi> {
    val current = previous.firstOrNull { it.sessionId == value.sessionId && it.turnId == value.turnId }
    if (current != null && current.generation > value.generation) return previous
    return previous.filterNot { it.sessionId == value.sessionId && it.turnId == value.turnId } + value
}
