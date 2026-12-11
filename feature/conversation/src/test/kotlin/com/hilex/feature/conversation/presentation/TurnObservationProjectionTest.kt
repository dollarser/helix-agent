package com.hilex.feature.conversation.presentation

import com.hilex.core.model.TurnState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class TurnObservationProjectionTest {
    private fun screen(turn: TurnUi? = null) =
        ChatScreenState(emptyList(), "s", null, emptyList(), emptyList(), turn, null, null, null)

    private fun turn(
        id: String,
        state: TurnState = TurnState.RECEIVING_MODEL,
    ) = TurnUi(id, state, "chunk", null, false, modelStep = 1)

    @Test fun otherSessionStreamCannotReachVisibleConversation() {
        val current = screen(turn("old"))
        assertSame(
            current,
            applyTurnObservation(current, "old", "other", "old", TurnState.RECEIVING_MODEL, 1, turn("old")),
        )
    }

    @Test fun newerTurnPublishedDuringReadWins() {
        val current = screen(turn("new"))
        assertSame(current, applyTurnObservation(current, "old", "s", "old", TurnState.RECEIVING_MODEL, 1, turn("old")))
    }

    @Test fun oldTurnIsNotLatestCannotReplaceSameSession() {
        val current = screen(turn("new"))
        assertSame(current, applyTurnObservation(current, "new", "s", "new", TurnState.RECEIVING_MODEL, 1, turn("old")))
    }

    @Test fun lateTextCannotResurrectDurablySettledTurn() {
        val current = screen(turn("t", TurnState.FAILED))
        assertSame(current, applyTurnObservation(current, "t", "s", "t", TurnState.FAILED, 1, turn("t")))
    }

    @Test fun replacementClearsPreviewWhileWaitingAndRejectsLatePreviousAttempt() {
        val old = turn("t")
        val reset = old.copy(state = TurnState.WAITING_MODEL, streamingText = "", modelStep = 2)
        val waiting = applyTurnObservation(screen(old), "t", "s", "t", reset.state, 2, reset)
        assertEquals(reset, waiting.activeTurn)
        assertSame(waiting, applyTurnObservation(waiting, "t", "s", "t", TurnState.RECEIVING_MODEL, 2, reset))
        assertSame(waiting, applyTurnObservation(waiting, "t", "s", "t", old.state, 2, old))
        assertSame(waiting, applyTurnObservation(waiting, "t", "s", "t", old.state, 1, old))
        val replacement = old.copy(streamingText = "replacement", modelStep = 2)
        assertEquals(
            replacement,
            applyTurnObservation(waiting, "t", "s", "t", replacement.state, 2, replacement).activeTurn,
        )
    }

    @Test fun newlyAdmittedTurnCanReplacePriorVisibleTurn() {
        val current = screen(turn("old", TurnState.FAILED))
        val admitted = turn("new", TurnState.WAITING_MODEL).copy(streamingText = null)
        val projected = applyTurnObservation(current, "old", "s", "new", admitted.state, 2, admitted)
        assertEquals(admitted.copy(modelStep = 2), projected.activeTurn)
    }
}
