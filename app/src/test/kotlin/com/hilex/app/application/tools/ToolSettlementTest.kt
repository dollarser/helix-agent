package com.hilex.app.application.tools

import com.hilex.core.model.BoundToolResult
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.Sha256
import com.hilex.core.model.ToolCallState
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.tools.framework.ToolScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException

class ToolSettlementTest {
    @Test fun turnStopWinsAfterLocalCancellationAndUnknownSiblingSettle() {
        val local = CancellationException("slot cancelled")
        val unknown =
            ToolDispatchOutcome.ExecutionFailed(
                DispatchOutcomeCode.TOOL_FAILED,
                "unknown",
                requiresReview = true,
            )
        val batch =
            ToolScheduler.BatchResult(
                listOf(
                    ToolScheduler.BatchSettlement.Thrown(local, ToolDispatchOutcome.Cancelled),
                    ToolScheduler.BatchSettlement.Outcome(unknown),
                ),
            )
        batch.checkAfterSettlement(turnStopped = false, parkingForReview = true)
        val stopped =
            assertThrows(CancellationException::class.java) {
                batch.checkAfterSettlement(turnStopped = true, parkingForReview = true)
            }
        assertFalse(stopped === local)
        assertSame(unknown, batch.settlements[1].outcome)
        batch
            .copy(
                settlements = batch.settlements.take(1),
            ).checkAfterSettlement(turnStopped = false, parkingForReview = false)
    }

    @Test fun receivedFailurePersistsOutputWithoutSuccessOrUnknownState() {
        val store = RecordingStore()
        val payload = """{"structuredContent":{"reason":"bad argument"},"blocks":[{"text":"details"}]}"""
        settlement(store).settleToolCall(
            "row",
            "call",
            "remote",
            ToolDispatchOutcome.ExecutionFailed(
                DispatchOutcomeCode.TOOL_FAILED,
                "Tool returned a failure result",
                result = BoundToolResult(payload, Sha256("a".repeat(64)), false, 1),
            ),
        )
        val command = requireNotNull(store.command)
        assertEquals(ToolCallState.FAILED, command.state)
        assertFalse(command.verified)
        val content =
            kotlinx.serialization.json.Json.parseToJsonElement(
                requireNotNull(command.content),
            ) as kotlinx.serialization.json.JsonObject
        assertEquals(
            kotlinx.serialization.json.Json
                .parseToJsonElement(payload),
            content["output"],
        )
        assertEquals(listOf("commit", "read", "publish"), store.events)
    }

    @Test fun successCommitsCompleteContentBeforeReadingProjection() {
        val store = RecordingStore()
        val payload = "x".repeat(700)
        settlement(store).settleToolCall(
            "row",
            "call",
            "read",
            ToolDispatchOutcome.Succeeded(BoundToolResult(payload, Sha256("a".repeat(64)), false, 1)),
        )
        val command = requireNotNull(store.command)
        assertEquals("row", command.rowId)
        assertEquals(ToolCallState.COMPLETED, command.state)
        assertEquals("SUCCEEDED", command.status)
        assertEquals(payload, command.content)
        assertEquals("x".repeat(500) + "…", command.summary)
        assertTrue(command.verified)
        assertEquals(listOf("commit", "read", "publish"), store.events)
    }

    @Test fun unknownEffectsRemainReviewRequiredInCompleteCommit() {
        val store = RecordingStore()
        settlement(store).settleToolCall(
            "row",
            "call",
            "write",
            ToolDispatchOutcome.ExecutionFailed(
                DispatchOutcomeCode.TOOL_FAILED,
                "lost response",
                requiresReview = true,
            ),
            sideEffectUnknown = true,
        )
        assertEquals(ToolCallState.NEEDS_REVIEW, store.command?.state)
        assertEquals("NEEDS_REVIEW", store.command?.status)
        assertFalse(requireNotNull(store.command).verified)
        assertTrue(requireNotNull(store.command?.content).contains("lost response"))
    }

    @Test fun commitFailurePropagatesWithoutReadingOrPublishingProjection() {
        val store = RecordingStore()
        val failure = IllegalStateException("commit failed")
        store.failure = failure
        val thrown =
            assertThrows(IllegalStateException::class.java) {
                settlement(store).settleToolCall("row", "call", "read", ToolDispatchOutcome.Cancelled)
            }
        assertSame(failure, thrown)
        assertEquals(listOf("commit"), store.events)
    }

    @Test fun rejectionKeepsOriginalIdentityAndDecisionInOneCommand() {
        val store = RecordingStore()
        val origin = ToolSettlementOrigin("model", 2)
        val result =
            settlement(store).persistPreDispatchDenied(
                "turn",
                "call",
                "bad name",
                "[]",
                "unknown",
                DispatchOutcomeCode.UNKNOWN_TOOL,
                "bad binding",
                PreDispatchDenialKind.FRAMEWORK_REJECTED,
                "original intent",
                origin,
            )
        assertEquals(DispatchOutcomeCode.UNKNOWN_TOOL, result.code)
        assertEquals(
            PreDispatchDenialCommand(
                "turn",
                "call",
                "bad name",
                "[]",
                "unknown",
                DispatchOutcomeCode.UNKNOWN_TOOL,
                "bad binding",
                PreDispatchDenialKind.FRAMEWORK_REJECTED,
                "original intent",
                origin,
            ),
            store.denied,
        )
        assertEquals(listOf("deny", "read", "publish"), store.events)
    }

    private fun settlement(store: RecordingStore) =
        ToolSettlement(
            store,
            ToolPresentationSink { store.events += "publish" },
            { null },
        )

    private class RecordingStore : ToolSettlementStore {
        val events = mutableListOf<String>()
        var command: ToolSettlementCommand? = null
        var denied: PreDispatchDenialCommand? = null
        var failure: RuntimeException? = null

        override fun persist(command: ToolSettlementCommand) {
            events += "commit"
            failure?.let { throw it }
            this.command = command
        }

        override fun persistDenied(command: PreDispatchDenialCommand) {
            events += "deny"
            denied = command
        }

        override fun callFact(
            rowId: String,
            callId: String,
            name: String,
        ): ToolCallFact {
            events += "read"
            return ToolCallFact("session", "turn", callId, name, "{}", null)
        }
    }
}
