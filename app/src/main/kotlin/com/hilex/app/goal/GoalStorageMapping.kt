package com.hilex.app.goal

import com.hilex.core.agent.Checkpoint
import com.hilex.core.agent.Criterion
import com.hilex.core.agent.Goal
import com.hilex.core.agent.GoalWakeReason
import com.hilex.core.model.CorrelationId
import com.hilex.core.model.GoalId
import com.hilex.core.model.GoalState
import com.hilex.core.model.PlanId
import com.hilex.core.model.Sha256
import com.hilex.core.storage.criteria.StoredCriterion
import com.hilex.core.storage.mapping.StoredGoal

internal fun StoredGoal.toRuntimeGoal(): Goal =
    Goal(
        id = GoalId(id),
        objective = objective,
        criteria = criteria.map { Criterion(it.id, it.description) },
        state = GoalState.valueOf(state),
        planId = planId?.let(::PlanId),
        planHash = planHash?.let(::Sha256),
        budgets = budgets,
        nextCheckpoint = nextCheckpoint?.let(::Checkpoint),
        correlationId = CorrelationId(correlationId),
        runCount = runCount,
        modelCalls = modelCalls,
        toolCalls = toolCalls,
        totalTokens = totalTokens,
        runTimeMillis = runTimeMillis,
        currentWakeMillis = currentWakeMillis,
        lastWakeReason = lastWakeReason?.let(GoalWakeReason::valueOf),
        error = error,
        // Stored Goal rows may carry a non-terminal blocker/pause label for UI/audit. The runtime
        // domain reserves finishReason for terminal Goal states; per-run outcome remains durable.
        finishReason = finishReason.takeIf { GoalState.valueOf(state).isTerminal },
    )

internal fun Goal.toStoredGoal(): StoredGoal =
    StoredGoal(
        id = id.value,
        objective = objective,
        criteria = criteria.map { StoredCriterion(it.id, it.description, null) },
        state = state.name,
        planId = planId?.value,
        planHash = planHash?.hex,
        budgets = budgets,
        nextCheckpoint = nextCheckpoint?.atEpochMillis,
        correlationId = correlationId.value,
        runCount = runCount,
        modelCalls = modelCalls,
        toolCalls = toolCalls,
        totalTokens = totalTokens,
        runTimeMillis = runTimeMillis,
        currentWakeMillis = currentWakeMillis,
        lastWakeReason = lastWakeReason?.name,
        error = error,
        finishReason = finishReason,
    )
