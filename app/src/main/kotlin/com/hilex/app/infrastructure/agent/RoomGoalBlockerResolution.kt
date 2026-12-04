package com.hilex.app.infrastructure.agent

import com.hilex.app.goal.toRuntimeGoal
import com.hilex.app.goal.toStoredGoal
import com.hilex.core.agent.GoalEvent
import com.hilex.core.agent.GoalReducer
import com.hilex.core.model.GoalState
import com.hilex.core.storage.HelixStorage

/** Explicit repair action. No run, model call, budget reset or evidence completion is created. */
internal class RoomGoalBlockerResolution(
    private val storage: HelixStorage,
    private val clock: com.hilex.core.model.Clock,
    private val idGenerator: () -> String,
) {
    fun resolve(
        goalId: String,
        sessionId: String,
        contextFits: Boolean,
    ): Boolean {
        var resolved = false
        storage.withTransaction {
            if (storage.goalTurnBindings.sessionForGoal(goalId) != sessionId) return@withTransaction
            val goal = storage.goals.resolve(goalId).toRuntimeGoal()
            if (goal.state != GoalState.BLOCKED) return@withTransaction
            if (storage.goalRuns.listOpenByGoal(goalId).isNotEmpty() ||
                storage.goalTurnBindings.hasUnsettledCalls(goalId)
            ) {
                return@withTransaction
            }
            val outcome =
                storage.goalRuns
                    .listByGoal(goalId)
                    .lastOrNull()
                    ?.outcome
            if (outcome == "BLOCKED(CONTEXT_WINDOW_LIMIT)" && !contextFits) return@withTransaction
            if (!RoomGoalRoundAllowance(storage).available(goalId)) return@withTransaction
            val step = GoalReducer.reduce(goal, GoalEvent.BlockerResolved)
            if (!step.ignored) {
                storage.goals.updateGoal(step.state.toStoredGoal())
                storage.auditEvents.append(
                    idGenerator(),
                    goal.correlationId.value,
                    "goal.blocker_resolved",
                    "USER",
                    """{"state":"PAUSED","runCount":${goal.runCount}}""",
                    clock.now().toEpochMilli(),
                )
                resolved = true
            }
        }
        return resolved
    }
}
