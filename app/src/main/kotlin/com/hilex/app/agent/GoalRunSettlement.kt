package com.hilex.app.agent

import com.hilex.app.goal.goalModelReport
import com.hilex.app.goal.toRuntimeGoal
import com.hilex.app.goal.toStoredGoal
import com.hilex.app.infrastructure.agent.AutomaticRecoveryPolicy
import com.hilex.app.infrastructure.agent.exhaustedPureInference
import com.hilex.core.agent.GoalEffect
import com.hilex.core.agent.GoalEvent
import com.hilex.core.agent.GoalReducer
import com.hilex.core.model.Clock
import com.hilex.core.model.CorrelationId
import com.hilex.core.model.ErrorCode
import com.hilex.core.model.GoalState
import com.hilex.core.model.HelixError
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.TurnEntity

/** Settles only a durably terminal Turn. Called inside TurnCoordinator's terminal transaction. */
internal class GoalRunSettlement(
    private val storage: HelixStorage,
    private val clock: Clock,
) {
    fun settle(turnId: String) {
        storage.withTransaction {
            val binding = storage.goalTurnBindings.byTurn(turnId)
            if (binding != null) settleBoundTurn(turnId, binding.runId)
        }
    }

    private fun pauseOutcome(errorCode: String?): String =
        errorCode?.takeIf { it.startsWith("FGS_") }?.let { "SYSTEM_PAUSED($it)" } ?: "USER_PAUSED"

    private fun settleBoundTurn(
        turnId: String,
        runId: String,
    ) {
        val turn = storage.turns.resolve(turnId)
        val state = TurnState.valueOf(turn.state)
        require(state.isTerminal) { "Goal settlement requires a terminal Turn" }
        com.hilex.app.recovery
            .GoalUsageReservations(storage)
            .recoverRun(runId, clock.now().toEpochMilli(), includeLeases = false)
        if (storage.goalUsageReservations.pendingForRun(runId).any { it.kind == "TIME_LEASE" }) return
        val run = storage.goalRuns.resolve(runId)
        val goal = storage.goals.resolve(run.goalId).toRuntimeGoal()
        // Ledger budget closure and repeated terminal notifications must preserve the first outcome.
        if (run.endedAt != null || goal.state != GoalState.RUNNING) return
        val uncertain = storage.goalTurnBindings.hasUnsettledCalls(goal.id.value)
        val (event, outcome) = terminalDecision(goal.correlationId, turn, state, uncertain)
        val next = GoalReducer.reduce(goal, event)
        check(!next.ignored) { "Goal settlement was not applicable" }
        val exhausted = next.effects.filterIsInstance<GoalEffect.BudgetExhausted>().firstOrNull()
        val settledOutcome = exhausted?.let { "BUDGET_EXHAUSTED(${it.limit})" } ?: outcome
        storage.goals.updateGoal(next.state.toStoredGoal())
        storage.goalRuns.finish(
            run,
            settledOutcome,
            clock.now().toEpochMilli().coerceAtLeast(run.startedAt),
            run.wakeDurationMillis ?: 0L,
            run.modelCalls,
            run.toolCalls,
            run.tokens,
        )
    }

    private fun terminalDecision(
        correlationId: CorrelationId,
        turn: TurnEntity,
        state: TurnState,
        uncertain: Boolean,
    ): Pair<GoalEvent, String> {
        val report =
            if (state == TurnState.COMPLETED && !uncertain && turn.pauseRequestedAt == null) {
                storage.goalModelReport(turn.id)
            } else {
                null
            }
        return when {
            AutomaticRecoveryPolicy.isInspection(turn) -> inspectionFinished(correlationId)
            uncertain -> GoalEvent.Blocked to "BLOCKED(NEEDS_REVIEW)"
            report?.status == "complete" -> GoalEvent.CompleteRequested to "MODEL_COMPLETED"
            report?.status == "blocked" -> GoalEvent.Blocked to "BLOCKED(MODEL_REPORTED)"
            turn.pauseRequestedAt != null -> GoalEvent.RunFinished to pauseOutcome(turn.errorCode)
            state == TurnState.FAILED && exhaustedInference(turn) -> GoalEvent.Blocked to "FAILED(${turn.errorCode})"
            else -> decision(correlationId, state, turn.errorCode, uncertain)
        }
    }

    private fun exhaustedInference(turn: TurnEntity): Boolean =
        storage.modelCalls
            .listByTurn(turn.id)
            .lastOrNull()
            ?.exhaustedPureInference(turn.errorCode) == true

    internal companion object {
        private fun inspectionFinished(correlationId: com.hilex.core.model.CorrelationId): Pair<GoalEvent, String> =
            GoalEvent.WakeFailed(
                HelixError(
                    ErrorCode.EXECUTION,
                    "Recovery inspection ended; original effects retained",
                    false,
                    emptyMap(),
                    correlationId,
                ),
            ) to "RECOVERY_INSPECTION_FINISHED"

        fun decision(
            correlationId: com.hilex.core.model.CorrelationId,
            state: TurnState,
            errorCode: String?,
            uncertain: Boolean,
        ): Pair<GoalEvent, String> =
            when {
                uncertain -> {
                    GoalEvent.Blocked to "BLOCKED(NEEDS_REVIEW)"
                }

                state == TurnState.CANCELLED -> {
                    GoalEvent.Cancelled to "CANCELLED"
                }

                state == TurnState.COMPLETED -> {
                    GoalEvent.RunFinished to "RUN_FINISHED"
                }

                errorCode in com.hilex.core.agent.BudgetStopReasons.capacity -> {
                    GoalEvent.Blocked to "BLOCKED(CONTEXT_WINDOW_LIMIT)"
                }

                errorCode == "GOAL_TIME_WINDOW_EXPIRED" -> {
                    GoalEvent.RunFinished to "INTERRUPTED"
                }

                errorCode == "TOOL_LOOP_NO_PROGRESS" -> {
                    GoalEvent.WakeFailed(
                        HelixError(
                            ErrorCode.EXECUTION,
                            "No progress after strategy warning",
                            false,
                            emptyMap(),
                            correlationId,
                        ),
                    ) to "FAILED(TOOL_LOOP_NO_PROGRESS)"
                }

                errorCode in TURN_LIMITS -> {
                    GoalEvent.RunFinished to "RUN_FINISHED"
                }

                else -> {
                    GoalEvent.WakeFailed(
                        HelixError(ErrorCode.EXECUTION, "Goal turn failed", false, emptyMap(), correlationId),
                    ) to "FAILED"
                }
            }

        private val TURN_LIMITS = com.hilex.core.agent.BudgetStopReasons.turn + "GOAL_BUDGET_LIMIT"
    }
}
