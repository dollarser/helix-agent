package com.hilex.feature.conversation.presentation

import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.ToolCallState
import com.hilex.core.model.ToolOperationClass
import com.hilex.feature.conversation.presentation.ApprovalCardState
import com.hilex.feature.conversation.presentation.ApprovalCardUi
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeApprovalProjectionTest {
    private fun card(id: String) =
        ApprovalCardUi(
            approvalId = id,
            bindingHash = "bound-$id",
            toolName = "mobile_click",
            sourceRef = "builtin",
            operationClass = ToolOperationClass.PRIVILEGED,
            state = ApprovalCardState.PENDING,
            sourceRes = 1,
            targetRes = 2,
            scope = "scope-a",
            arguments = "{token:original}",
            operationRes = 3,
            profile = SafetyProfile.ADVANCED,
            providerMcpId = null,
            networkOrigin = null,
            residence = null,
            dataCategoryRes = 4,
            boundedRule = null,
            expectedImpact = "click",
            verifierRes = 5,
            confirmationDetail = "confirm",
            terminalDetail = null,
        )

    @Test fun pendingRequestsAreIndependentOfTheOpenConversation() {
        val projection = NativeApprovalProjection()
        val a = card("a")
        projection.register("turn-a", "call-a", a)
        projection.register("turn-b", "call-b", card("b"))
        assertEquals(listOf(a), projection.forTurn("turn-a"))
        projection.remove("a")
        assertTrue(projection.forTurn("turn-a").isEmpty())
        assertEquals(listOf(card("b")), projection.forTurn("turn-b"))
    }

    @Test fun backgroundCardAndLandingBelongOnlyToTheWaitingTurn() {
        val screen = ChatScreenState(emptyList(), "foreground", null, emptyList(), emptyList(), null, null, null, null)
        val display = ChatToolPresentation(MutableStateFlow(screen), { _, _ -> "" }, {}, { _, _ -> null })
        val call = ToolDisplayCall("bound", "waiting", "shared-call", "mobile_click", "{}", null)
        display.publish(ToolDisplayEvent.ApprovalRequested(call, card("exact")))
        val pending =
            ToolTimelineRow(
                call.turnId,
                call.callId,
                call.name,
                "{}",
                "waiting",
                null,
                null,
                state = ToolCallState.AWAITING_APPROVAL,
            )
        val other = pending.copy(turnId = "other")
        val rows = display.restoreWaitingCards(listOf(other, pending))
        assertEquals(listOf(null, card("exact")), rows.map { it.card })
        val bound = screen.copy(openSessionId = "bound", toolTimeline = rows)
        val projection = conversationTimelineProjection(bound, conversationHistoryRows(bound, revealProcesses = true))
        val index = requireNotNull(projection.pendingApprovalIndex("waiting"))
        assertEquals(pending.timelineKey, projection.rows[index].key)
        assertEquals(null, projection.pendingApprovalIndex("absent"))
        val settled = pending.copy(state = ToolCallState.COMPLETED)
        assertEquals(null, display.restoreWaitingCards(listOf(settled)).single().card)
    }

    @Test fun cancellationAndSettlementRemoveOnlyTheirOriginalRequests() {
        val projection = NativeApprovalProjection()
        projection.register("a", "a1", card("a1"))
        projection.register("a", "a2", card("a2"))
        projection.register("b", "a1", card("b1"))
        assertEquals(card("a1"), projection.forCall("a", "a1"))
        assertEquals(card("b1"), projection.forCall("b", "a1"))
        assertEquals(null, projection.forCall("b", "a2"))
        projection.finishCall("a", "a1")
        assertEquals(null, projection.forCall("a", "a1"))
        assertTrue(projection.forTurn("a").none { it.approvalId == "a1" })
        assertEquals(listOf(card("a2")), projection.forTurn("a"))
        projection.finishTurn("a")
        assertTrue(projection.forTurn("a").isEmpty())
        assertEquals(listOf(card("b1")), projection.forTurn("b"))
        projection.remove("b1")
        assertTrue(projection.forTurn("b").isEmpty())
    }

    @Test fun laterRequestsDoNotReplaceTheVisiblePendingAction() {
        val projection = NativeApprovalProjection()
        projection.register("a", "first", card("z-first"))
        projection.register("a", "second", card("a-later"))
        assertEquals(listOf("z-first", "a-later"), projection.forTurn("a").map { it.approvalId })
        projection.register("a", "first", card("z-first"))
        assertEquals(listOf("z-first", "a-later"), projection.forTurn("a").map { it.approvalId })
        projection.remove("z-first")
        assertEquals(listOf("a-later"), projection.forTurn("a").map { it.approvalId })
    }
}
