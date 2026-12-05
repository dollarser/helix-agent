package com.hilex.app.chat

import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.feature.conversation.application.HumanHandoffPort
import com.hilex.feature.conversation.presentation.HumanHandoffState
import com.hilex.feature.conversation.presentation.HumanHandoffUi

/** The original Turn owns the latest explicit human decision, independent of diagnostic retention. */
internal class HumanHandoff(
    private val storage: HelixStorage,
    private val now: () -> Long,
) : HumanHandoffPort {
    override fun state(turnId: String): HumanHandoffState? =
        parseHumanHandoffState(storage.turns.find(turnId)?.humanHandoffState)

    override fun record(
        turnId: String,
        state: HumanHandoffState,
    ) = storage.turns.recordHumanHandoff(turnId, state.name, now())

    override fun canReturn(
        sessionId: String,
        turnId: String,
    ): Boolean {
        val turn = storage.turns.find(turnId) ?: return false
        return turn.sessionId == sessionId && state(turnId) == HumanHandoffState.REQUESTED &&
            (TurnState.valueOf(turn.state).isTerminal || turn.state == TurnState.NEEDS_REVIEW.name) &&
            storage.turns.latestVisible(sessionId)?.id == turnId
    }

    override fun project(turnId: String): HumanHandoffUi? =
        storage.turns.find(turnId)?.let { turn ->
            state(turnId)?.let { decision ->
                HumanHandoffUi(turnId, decision, canReturn(turn.sessionId, turnId))
            }
        }

    override fun continuationContext(turnId: String): String = loadStopFacts(storage, turnId).continuationContext()
}

/** Unknown or absent decisions never admit a hand-back. */
internal fun parseHumanHandoffState(name: String?): HumanHandoffState? =
    HumanHandoffState.entries.firstOrNull { it.name == name }
