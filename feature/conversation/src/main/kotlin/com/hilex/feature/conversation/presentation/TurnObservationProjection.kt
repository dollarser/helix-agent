package com.hilex.feature.conversation.presentation

import com.hilex.core.model.TurnState

/** A late stream or terminal callback cannot replace a newer visible Turn or resurrect settled text. */
fun applyTurnObservation(
    current: ChatScreenState,
    expectedTurnId: String?,
    sessionId: String,
    visibleTurnId: String,
    persistedState: TurnState,
    modelStep: Int,
    observed: TurnUi,
): ChatScreenState {
    if (current.openSessionId != sessionId || observed.id != visibleTurnId ||
        current.activeTurn?.id != expectedTurnId
    ) {
        return current
    }
    val previous = current.activeTurn
    val olderStep = previous?.id == observed.id && previous.modelStep > modelStep
    val matchesDurableStream = observed.modelStep == modelStep && observed.state == persistedState
    val staleStream = observed.streamingText != null && (olderStep || !matchesDurableStream)
    val contradictsSettlement = persistedState.isTerminal && observed.state != persistedState
    val resurrectsPrevious = previous?.id == observed.id && previous.state.isTerminal && !observed.state.isTerminal
    return if (staleStream || contradictsSettlement || resurrectsPrevious) {
        current
    } else {
        current.copy(activeTurn = observed.copy(modelStep = modelStep))
    }
}
