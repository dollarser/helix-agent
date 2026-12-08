package com.hilex.app.chat

import com.hilex.core.model.TurnState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoverySummaryBuilderTest {
    @Test
    fun formatCarriesDurableFactsWithoutArgsAndBoundsLargeSummaries() {
        val text =
            RecoverySummaryBuilder.format(
                predecessorTurnId = "old-turn",
                state = TurnState.INTERRUPTED,
                errorCode = "PROCESS_DIED",
                calls =
                    listOf(
                        RecoverySummaryBuilder.ToolFact(
                            id = "first",
                            name = "write",
                            state = "COMPLETED",
                            resultStatus = "SUCCEEDED",
                            resultSummary = "ok",
                        ),
                        RecoverySummaryBuilder.ToolFact(
                            id = "second",
                            name = "remote.post",
                            state = "INTERRUPTED",
                            resultStatus = null,
                            resultSummary = "x".repeat(2_000),
                            reviewDecision = "ACKNOWLEDGED_UNKNOWN",
                        ),
                    ),
            )

        assertTrue(text.startsWith("[RecoverySummary]"))
        assertTrue(text.contains("Previous Turn: old-turn"))
        assertTrue(text.contains("call=first write [COMPLETED] result=SUCCEEDED: ok"))
        assertTrue(text.contains("call=second remote.post [INTERRUPTED] review=ACKNOWLEDGED_UNKNOWN"))
        assertTrue(text.contains("Do not blindly replay"))
        assertFalse(text.contains("arguments"))
        assertTrue(text.length <= 12_000)
    }
}
