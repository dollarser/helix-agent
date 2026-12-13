package com.hilex.app.chat

import com.hilex.core.model.ToolCallState
import com.hilex.feature.conversation.presentation.StopActionFact
import com.hilex.feature.conversation.presentation.StopEffect
import com.hilex.feature.conversation.presentation.TurnStopFacts
import com.hilex.feature.conversation.presentation.stopEffect
import org.junit.Assert.assertEquals
import org.junit.Test

class TurnStopFactsTest {
    @Test fun onlySuccessfulVerifiedToolResultsCountAsVerifiedEffects() {
        assertEquals(StopEffect.VERIFIED, stopEffect(ToolCallState.COMPLETED, "SUCCEEDED", true, false))
        assertEquals(StopEffect.RECORDED, stopEffect(ToolCallState.COMPLETED, "SUCCEEDED", false, false))
        assertEquals(StopEffect.UNKNOWN, stopEffect(ToolCallState.COMPLETED, "UNKNOWN", true, false))
    }

    @Test fun cancellationAndFailureNeverImplyRollback() {
        val states =
            listOf(
                ToolCallState.CANCELLED,
                ToolCallState.FAILED,
                ToolCallState.INTERRUPTED,
                ToolCallState.NEEDS_REVIEW,
            )
        for (state in states) {
            assertEquals(StopEffect.UNKNOWN, stopEffect(state, null, false, false))
        }
        assertEquals(StopEffect.NOT_STARTED, stopEffect(ToolCallState.CANCELLED, null, false, true))
        assertEquals(StopEffect.NOT_STARTED, stopEffect(ToolCallState.AWAITING_APPROVAL, null, false, false))
    }

    @Test fun continuationRetainsOriginalIdsAndWarnsAgainstReplay() {
        val facts = TurnStopFacts(listOf(StopActionFact("original", "mobile_click", StopEffect.UNKNOWN)), 2)
        assertEquals(true, facts.continuationContext().contains("original mobile_click: UNKNOWN"))
        assertEquals(true, facts.continuationContext().contains("never replayed blindly"))
    }

    @Test fun missingSettlementDoesNotProveNotStarted() {
        assertEquals(StopEffect.UNKNOWN, stopEffect(null, null, false, false))
    }
}
