package com.hilex.app.chat

import com.hilex.app.R
import com.hilex.app.application.tools.ToolCallFact
import com.hilex.app.application.tools.ToolPresentationFact
import com.hilex.app.application.tools.ToolPresentationSink
import com.hilex.app.infrastructure.conversation.toConversationDisplay
import com.hilex.core.model.ApprovalDecision
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.ToolCallState
import com.hilex.core.model.ToolOperationClass
import com.hilex.feature.conversation.presentation.ApprovalCardState
import com.hilex.feature.conversation.presentation.ApprovalCardUi
import com.hilex.feature.conversation.presentation.ChatScreenState
import com.hilex.feature.conversation.presentation.ChatToolPresentation
import com.hilex.feature.conversation.presentation.MobileToolFailureReason
import com.hilex.feature.conversation.presentation.ToolTimelinePosition
import com.hilex.feature.conversation.presentation.ToolTimelineRow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.hilex.feature.conversation.R as ConversationR

class ChatToolPresentationTest {
    private val call = ToolCallFact("session", "turn", "call", "bash", "{}", "Inspect synthetic fixture")

    private fun screen() =
        MutableStateFlow(
            ChatScreenState(
                emptyList(),
                "session",
                null,
                emptyList(),
                emptyList(),
                null,
                null,
                null,
                null,
            ),
        )

    private fun bridge(screen: MutableStateFlow<ChatScreenState>): ToolPresentationSink {
        val presentation =
            ChatToolPresentation(screen, { id, _ -> "label-$id" }, {}, { _, _ -> ToolTimelinePosition(4, 2) })
        return ToolPresentationSink { presentation.publish(it.toConversationDisplay()) }
    }

    @Test fun preparationAndSettlementPreserveOriginalPositionIntentAndDuration() {
        val screen = screen()
        val bridge = bridge(screen)
        bridge.publish(ToolPresentationFact.Prepared(call))
        bridge.publish(ToolPresentationFact.Running(call))
        bridge.publish(ToolPresentationFact.Settled(call, ToolCallState.COMPLETED, "synthetic result", 42))
        val row = screen.value.toolTimeline.single()
        assertEquals("label-${ConversationR.string.tool_state_completed}", row.stateLabel)
        assertEquals("synthetic result", row.resultSummary)
        assertEquals(ToolTimelinePosition(4, 2), row.position)
        assertEquals(call.modelIntent, row.modelIntent)
        assertEquals(42L, row.durationMs)
    }

    @Test fun unknownOutcomeIsReviewPresentationAndFrameworkRejectionRemainsFailure() {
        val screen = screen()
        val bridge = bridge(screen)
        bridge.publish(ToolPresentationFact.Settled(call, ToolCallState.NEEDS_REVIEW, "raw diagnostics", 7))
        assertEquals(
            "label-${R.string.tool_state_side_effect_pending}",
            screen.value.toolTimeline
                .single()
                .stateLabel,
        )
        bridge.publish(
            ToolPresentationFact.Settled(
                call,
                ToolCallState.FAILED,
                "bad arguments",
                null,
                denialCode = DispatchOutcomeCode.INVALID_ARGUMENTS,
                preDispatch = true,
            ),
        )
        assertEquals(
            "label-${ConversationR.string.tool_state_failed}",
            screen.value.toolTimeline
                .single()
                .stateLabel,
        )
        bridge.publish(
            ToolPresentationFact.Settled(
                call,
                ToolCallState.DENIED,
                "Review required",
                null,
                denialCode = DispatchOutcomeCode.POLICY_DENIED,
                preDispatch = true,
            ),
        )
        assertEquals(
            "label-${ConversationR.string.tool_state_denied}",
            screen.value.toolTimeline
                .single()
                .stateLabel,
        )
    }

    @Test fun factsForAnotherSessionCannotRewriteTheOpenConversation() {
        val screen = screen()
        val bridge = bridge(screen)
        val other = call.copy(sessionId = "another-session")
        bridge.publish(ToolPresentationFact.Prepared(other))
        bridge.publish(ToolPresentationFact.Running(other))
        bridge.publish(ToolPresentationFact.Settled(other, ToolCallState.CANCELLED, "cancelled", null))
        assertTrue(screen.value.toolTimeline.isEmpty())
    }

    @Test fun liveMobileFailuresShowOnlyTheReasonForTheirOwnToolAndState() {
        fun reason(
            tool: String,
            state: ToolCallState,
            summary: String,
        ): MobileToolFailureReason? {
            val screen = screen()
            val code = DispatchOutcomeCode.INVALID_ARGUMENTS.takeIf { state == ToolCallState.DENIED }
            bridge(screen).publish(ToolPresentationFact.Settled(call.copy(name = tool), state, summary, 1, code))
            return screen.value.toolTimeline
                .single()
                .also { assertEquals(state, it.state) }
                .failureReason
        }
        val target = "TARGET_CHANGED: The target changed before dispatch; no input was dispatched."
        assertEquals(
            MobileToolFailureReason(ConversationR.string.tool_reason_target_changed),
            reason("mobile_click", ToolCallState.FAILED, target),
        )
        val schema = "arguments violate the registered schema: "
        val bounds = """$["pollMillis"]: value 1500 is greater than maximum 1000"""
        assertEquals(
            MobileToolFailureReason(ConversationR.string.tool_reason_wait_field, "pollMillis"),
            reason("mobile_wait", ToolCallState.DENIED, schema + bounds),
        )
        assertEquals(
            MobileToolFailureReason(ConversationR.string.tool_reason_wait_field, "selector"),
            reason("mobile_wait", ToolCallState.DENIED, schema + "$: additional property 'selector' is not allowed"),
        )
        assertEquals(
            MobileToolFailureReason(ConversationR.string.tool_reason_wait_cancelled),
            reason("mobile_wait", ToolCallState.FAILED, "AUTOMATION_WAIT_CANCELLED"),
        )
        assertEquals(
            MobileToolFailureReason(ConversationR.string.tool_timeout_read_only),
            reason("mobile_wait", ToolCallState.FAILED, "MOBILE_USE_TIMEOUT_READ_ONLY"),
        )
        assertEquals(
            MobileToolFailureReason(ConversationR.string.tool_timeout_before_dispatch),
            reason(
                "mobile_system",
                ToolCallState.FAILED,
                "MOBILE_USE_TIMEOUT_BEFORE_DISPATCH: interrupted before input",
            ),
        )
        assertEquals(
            MobileToolFailureReason(ConversationR.string.tool_timeout_uncertain),
            reason("mobile_gesture", ToolCallState.NEEDS_REVIEW, "MOBILE_USE_TIMEOUT_UNCERTAIN: lost reply"),
        )
        assertEquals(
            MobileToolFailureReason(ConversationR.string.tool_timeout_image_uncertain),
            reason(
                "mobile_capture_series",
                ToolCallState.NEEDS_REVIEW,
                "MOBILE_USE_TIMEOUT_UNCERTAIN: publication attempted",
            ),
        )
        assertEquals(null, reason("bash", ToolCallState.FAILED, target))
        assertEquals(null, reason("mobile_click", ToolCallState.NEEDS_REVIEW, target))
        assertEquals(null, reason("mobile_wait", ToolCallState.CANCELLED, "AUTOMATION_WAIT_CANCELLED"))
    }

    @Test fun cancellationUsesUiLocaleRatherThanPersistedBusinessDescription() {
        val screen = screen()
        bridge(
            screen,
        ).publish(ToolPresentationFact.Settled(call, ToolCallState.CANCELLED, "stable business reason", null))
        assertEquals(
            "label-${ConversationR.string.tool_summary_cancelled_before_start}",
            screen.value.toolTimeline
                .single()
                .resultSummary,
        )
    }

    @Test fun lateDecisionNotificationCannotDowngradeCommittedSuccess() {
        val screen = screen()
        screen.value =
            screen.value.copy(
                toolTimeline =
                    listOf(
                        ToolTimelineRow("turn", "call", "bash", "{}", "running", null, card()),
                    ),
            )
        val bridge = bridge(screen)
        bridge.publish(ToolPresentationFact.Settled(call, ToolCallState.COMPLETED, "saved", null))
        bridge.publish(ToolPresentationFact.ApprovalDecided("approval", ApprovalDecision.APPROVED))
        bridge.publish(ToolPresentationFact.ApprovalDecisionFailed("approval"))
        assertEquals(
            ApprovalCardState.SUCCEEDED,
            screen.value.toolTimeline
                .single()
                .card
                ?.state,
        )
    }

    @Test fun lateUserDenialKeepsTheActualUserDecisionVisible() {
        val screen = screen()
        screen.value =
            screen.value.copy(
                toolTimeline =
                    listOf(
                        ToolTimelineRow("turn", "call", "bash", "{}", "pending", null, card()),
                    ),
            )
        val bridge = bridge(screen)
        bridge.publish(
            ToolPresentationFact.Settled(
                call,
                ToolCallState.DENIED,
                "Denied",
                null,
                denialCode = DispatchOutcomeCode.APPROVAL_DENIED,
            ),
        )
        bridge.publish(ToolPresentationFact.ApprovalDecided("approval", ApprovalDecision.DENIED))
        assertEquals(
            ApprovalCardState.DENIED,
            screen.value.toolTimeline
                .single()
                .card
                ?.state,
        )
    }

    private fun card() =
        ApprovalCardUi(
            approvalId = "approval",
            bindingHash = "bound",
            toolName = "bash",
            sourceRef = "builtin",
            operationClass = ToolOperationClass.CODE_EXECUTION,
            state = ApprovalCardState.PENDING,
            sourceRes = 1,
            targetRes = 2,
            scope = "synthetic",
            arguments = "{}",
            operationRes = 3,
            profile = SafetyProfile.STANDARD,
            providerMcpId = null,
            networkOrigin = null,
            residence = null,
            dataCategoryRes = 4,
            boundedRule = null,
            expectedImpact = "Read fixture",
            verifierRes = 5,
            confirmationDetail = "Synthetic confirmation",
            terminalDetail = null,
        )
}
