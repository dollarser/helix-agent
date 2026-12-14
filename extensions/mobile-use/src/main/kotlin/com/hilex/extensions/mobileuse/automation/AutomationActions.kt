package com.hilex.extensions.mobileuse.automation

import android.text.InputType

enum class AutomationTextMatch {
    EXACT,
    CONTAINS,
}

data class AutomationFindQuery(
    val text: String? = null,
    val contentDescription: String? = null,
    val viewId: String? = null,
    val className: String? = null,
    val clickable: Boolean? = null,
    val checkable: Boolean? = null,
    val checked: Boolean? = null,
    val match: AutomationTextMatch = AutomationTextMatch.EXACT,
    val maxResults: Int = 20,
    val scrollable: Boolean? = null,
    val editable: Boolean? = null,
    val packageName: String? = null,
)

enum class AutomationFindStatus {
    FOUND,
    NOT_FOUND,
    INVALID_QUERY,
}

data class AutomationFindResult(
    val status: AutomationFindStatus,
    val nodes: List<AutomationSnapshotNode> = emptyList(),
    val matchCount: Int = nodes.size,
    val truncated: Boolean = false,
)

enum class AutomationNodeAction {
    CLICK,
    LONG_CLICK,
    SET_TEXT,
    IME_ENTER,
    SET_PROGRESS,
    SCROLL_FORWARD,
    SCROLL_BACKWARD,
    SCROLL_UP,
    SCROLL_DOWN,
    SCROLL_LEFT,
    SCROLL_RIGHT,
}

enum class AutomationScrollDirection(
    val platformAction: Int,
) {
    FORWARD(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD),
    BACKWARD(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD),
    UP(android.R.id.accessibilityActionScrollUp),
    DOWN(android.R.id.accessibilityActionScrollDown),
    LEFT(android.R.id.accessibilityActionScrollLeft),
    RIGHT(android.R.id.accessibilityActionScrollRight),
}

internal val AutomationNodeAction.scrollDirection: AutomationScrollDirection?
    get() =
        when (this) {
            AutomationNodeAction.SCROLL_FORWARD -> AutomationScrollDirection.FORWARD
            AutomationNodeAction.SCROLL_BACKWARD -> AutomationScrollDirection.BACKWARD
            AutomationNodeAction.SCROLL_UP -> AutomationScrollDirection.UP
            AutomationNodeAction.SCROLL_DOWN -> AutomationScrollDirection.DOWN
            AutomationNodeAction.SCROLL_LEFT -> AutomationScrollDirection.LEFT
            AutomationNodeAction.SCROLL_RIGHT -> AutomationScrollDirection.RIGHT
            else -> null
        }

enum class AutomationGlobalAction(
    val platformId: Int,
) {
    BACK(1),
    HOME(2),
    RECENTS(3),
    NOTIFICATIONS(4),
    QUICK_SETTINGS(5),
    POWER_DIALOG(6),
    TOGGLE_SPLIT_SCREEN(7),
    LOCK_SCREEN(8),
    DISMISS_NOTIFICATION_SHADE(15),
    DPAD_UP(16),
    DPAD_DOWN(17),
    DPAD_LEFT(18),
    DPAD_RIGHT(19),
    DPAD_CENTER(20),
    ALL_APPS(14),
    HEADSET_HOOK(10),
    MENU(21),
    MEDIA_PLAY_PAUSE(22),
}

data class AutomationNodeActionRequest(
    val action: AutomationNodeAction,
    val token: String,
    val text: String? = null,
    val progress: Double? = null,
)

enum class AutomationActionStatus {
    ROOT_UNAVAILABLE,
    PRIVILEGED_SERVICE_UNAVAILABLE,
    SHIZUKU_UNAVAILABLE,
    SHIZUKU_PERMISSION_REQUIRED,
    TARGET_NOT_FOUND,
    TARGET_AMBIGUOUS,
    SUCCEEDED,
    SERVICE_NOT_CONNECTED,
    NO_ACTIVE_SESSION,
    SESSION_PAUSED,
    ACTION_BUDGET_EXHAUSTED,
    TOKEN_UNKNOWN,
    STALE_TOKEN,
    TARGET_CHANGED,
    TARGET_NOT_ALLOWLISTED,
    SENSITIVE_UI,
    UNSUPPORTED_UI,
    ACTION_NOT_SUPPORTED,
    APP_NOT_FOUND,
    TEXT_INPUT_UNAVAILABLE,
    NOT_EDITABLE,
    NOT_ADJUSTABLE,
    VALUE_OUT_OF_RANGE,
    IME_ACTION_UNAVAILABLE,
    PLATFORM_REJECTED,
    INVALID_ARGUMENT,
    ACTION_FAILED,
    ACTION_OUTCOME_UNKNOWN,
    ACTION_NOT_DISPATCHED,
    GESTURE_OCCLUDED,
    BACKGROUND_DISPLAY_UNAVAILABLE,
    BACKGROUND_ANDROID_UNSUPPORTED,
    BACKGROUND_BACKEND_UNAVAILABLE,
    BACKGROUND_DISPLAY_STALE,
    MAIN_DISPLAY_IN_USE,
}

internal enum class PrivilegedClickStage {
    WINDOW_BEFORE_CAPTURE,
    GUARD_BEFORE_CAPTURE,
    TARGET_UNAVAILABLE,
    WINDOW_AFTER_CAPTURE,
    GUARD_AFTER_CAPTURE,
    NODE_FINGERPRINT,
    CLICK_ANCHOR,
    DISPATCH_WINDOW,
    DISPATCH_STALE_TOKEN,
    SNAPSHOT_TOKEN_MISSING,
    SNAPSHOT_REFUSED,
}

/** Only closed stage and field names from the service reply may reach the durable audit. */
class PrivilegedClickReason private constructor(
    val value: String,
) {
    internal companion object {
        private const val MAX_REASON_LENGTH = 512

        fun parse(raw: String?): PrivilegedClickReason? {
            if (raw == null || raw.length !in 1..MAX_REASON_LENGTH) return null
            val stageName = raw.substringBefore(':')
            val valid =
                when {
                    raw == stageName -> {
                        PrivilegedClickStage.entries.any { it.name == stageName }
                    }

                    stageName == PrivilegedClickStage.NODE_FINGERPRINT.name -> {
                        val fields = raw.substringAfter(':').split(',')
                        fields.all { it in privilegedClickFieldNames } && fields.distinct().size == fields.size
                    }

                    else -> {
                        false
                    }
                }
            return if (valid) PrivilegedClickReason(raw) else null
        }
    }
}

/** The failed check, not window content, crosses the privileged process boundary. */
enum class PrivilegedGestureReason {
    WINDOW_MISMATCH,
    ORIGINAL_WINDOW_MISSING,
    DISPLAY_MAPPING_CHANGED,
    GESTURE_OCCLUDED,
}

data class AutomationActionResult(
    val status: AutomationActionStatus,
    val privilegedClickReason: PrivilegedClickReason? = null,
    val privilegedGestureReason: PrivilegedGestureReason? = null,
    val navigation: ExternalNavigationReceipt? = null,
    val valueMatches: Boolean? = null,
    val observedRange: AutomationNodeRange? = null,
)

enum class AutomationResumeStatus {
    RESUMED,
    SERVICE_NOT_CONNECTED,
    NO_ACTIVE_SESSION,
    NOT_PAUSED,
    TARGET_NOT_ALLOWLISTED,
    SNAPSHOT_REFUSED,
    TARGET_MISMATCH,
}

/** Protected platform data is not a keyword-based business policy. */
internal fun interface SensitiveAutomationSemanticPolicy {
    fun isDenied(
        node: ObservedSnapshotNode,
        action: AutomationNodeAction?,
    ): Boolean

    companion object : SensitiveAutomationSemanticPolicy {
        override fun isDenied(
            node: ObservedSnapshotNode,
            action: AutomationNodeAction?,
        ): Boolean = node.password || node.accessibilityDataSensitive
    }
}

enum class AutomationWaitCondition { PRESENT, ABSENT, CHANGED, STABLE }

enum class AutomationWaitStatus {
    FOUND,
    ABSENT,
    CHANGED,
    STABLE,
    CANCELLED,
    INCOMPLETE_SNAPSHOT,
    TIMED_OUT,
    INVALID_ARGUMENT,
    SNAPSHOT_REFUSED,
    PACKAGE_MISMATCH,
}

data class AutomationWaitResult(
    val status: AutomationWaitStatus,
    val matches: List<AutomationSnapshotNode> = emptyList(),
    val observation: AutomationSnapshotResult? = null,
    /** Full evaluated candidate count; absent when no terminal condition was evaluated. */
    val matchCount: Int? = null,
    val pollCount: Int = 0,
    val cancellation: WaitCancellation? = null,
)

data class WaitCancellation(
    val source: WaitCancelSource,
    val observedAt: java.time.Instant,
)

enum class WaitCancelSource {
    CANCEL_SIGNAL,
    PRESENTATION_LEASE_RETIRED,
    PRESENTATION_EXECUTION_NOT_ALLOWED,
    OBSERVATION_ADMISSION_STOPPED,
    THREAD_INTERRUPTED,
}

/** UTF-16 text plus Bundle overhead must fit the shared Binder budget. */
const val AUTOMATION_MAX_SET_TEXT = 65_536

internal fun sensitiveEditorType(type: Int): Boolean {
    val kind = type and InputType.TYPE_MASK_CLASS
    val variation = type and InputType.TYPE_MASK_VARIATION
    return (kind == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) ||
        (
            kind == InputType.TYPE_CLASS_TEXT && variation in
                setOf(
                    InputType.TYPE_TEXT_VARIATION_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                )
        )
}
