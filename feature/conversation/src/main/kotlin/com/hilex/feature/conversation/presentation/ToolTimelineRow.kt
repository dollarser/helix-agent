package com.hilex.feature.conversation.presentation

import com.hilex.feature.conversation.presentation.ApprovalCardUi

/**
 * One tool-related row of the session timeline (roadmap HXA-036; doc 01 FR-CHAT-003: the
 * timeline distinguishes model text, tool REQUEST, tool RESULT and the approval CARD).
 *
 * [card] is non-null only while the approval card is LIVE (pending / just decided, this
 * process): the full 13-field confirmation surface is a live display; persisted history
 * reconstructs the request + result + decision state (the profile-at-request-time is a
 * live fact of the confirmation surface, not a persisted column — HXA-036 boundary).
 * [requestSummary] is the FULL canonical argument JSON (doc 02 section 5.4: not
 * character-truncated for the current call); [resultSummary] is a bounded summary.
 */
data class ToolTimelineRow(
    val turnId: String,
    val callId: String,
    val toolName: String,
    val requestSummary: String,
    val stateLabel: String,
    val resultSummary: String?,
    val card: ApprovalCardUi?,
    val modelIntent: String? = null,
    val durationMs: Long? = null,
    val prootRecoveryAvailable: Boolean = false,
    val prootRecoveryBusy: Boolean = false,
    val prootRecoveredOutput: ProotRecoveredOutput? = null,
    val prootResultUnavailable: Boolean = false,
    val prootRecoveryReport: ProotRecoveryReport? = null,
    val position: ToolTimelinePosition? = null,
    val state: com.hilex.core.model.ToolCallState = com.hilex.core.model.ToolCallState.PENDING,
    val startedAtElapsedMs: Long? = null,
    val originalJob: ToolTitleSource? = null,
    val failureReason: MobileToolFailureReason? = null,
) {
    internal val identity get() = turnId to callId
    internal val timelineKey get() = "tool-${turnId.length}:$turnId$callId"
}

data class ToolTitleSource(
    val name: String,
    val arguments: String,
    val description: String?,
)

/** Original request location, independent of completion/approval arrival order. */
data class ToolTimelinePosition(
    val sequence: Long,
    val index: Int,
)
