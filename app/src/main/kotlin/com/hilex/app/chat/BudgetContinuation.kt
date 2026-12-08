package com.hilex.app.chat

import com.hilex.core.agent.BudgetStopReasons
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.TurnEntity

/** Explicit user continuation of settled ordinary work. Goal activation keeps its own path. */
internal object BudgetContinuation {
    fun blocksRetry(
        storage: HelixStorage,
        turn: TurnEntity,
        eligible: Boolean,
    ): Boolean =
        !eligible && turn.errorCode in BudgetStopReasons.continuable && storage.goalTurnBindings.byTurn(turn.id) == null

    fun eligible(
        storage: HelixStorage,
        turn: TurnEntity,
    ): Boolean =
        turn.state == TurnState.FAILED.name && turn.errorCode in BudgetStopReasons.continuable &&
            storage.goalTurnBindings.byTurn(turn.id) == null &&
            storage.turns.budgetContinuationClear(turn.id)
}
