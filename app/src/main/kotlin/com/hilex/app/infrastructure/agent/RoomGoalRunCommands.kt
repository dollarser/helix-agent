package com.hilex.app.infrastructure.agent

import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.goal.toRuntimeGoal
import com.hilex.app.goal.toStoredGoal
import com.hilex.core.agent.Criterion
import com.hilex.core.agent.Goal
import com.hilex.core.agent.GoalEffect
import com.hilex.core.agent.GoalEvent
import com.hilex.core.agent.GoalReducer
import com.hilex.core.agent.GoalWakeReason
import com.hilex.core.agent.turn.TurnRoundCoordinator
import com.hilex.core.model.Clock
import com.hilex.core.model.CorrelationId
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.GoalId
import com.hilex.core.model.PlanId
import com.hilex.core.model.Sha256
import com.hilex.core.model.TurnBudgets
import com.hilex.core.storage.HelixStorage

internal data class GoalTurnStart(
    val goalId: String,
    val wakeReason: GoalWakeReason,
    val turn: TurnStartSpec,
    val turnLimits: TurnBudgets,
    val recoveryInspection: Boolean = false,
)

internal data class StartedGoalTurn(
    val runId: String,
    val coordinator: TurnRoundCoordinator,
    val budgets: TurnBudgets,
)

/**
 * Durable Goal commands. Each mutation joins the caller's admission/plan transaction or opens
 * its own; no process-local activation or external work happens inside this boundary.
 */
internal class RoomGoalRunCommands(
    private val storage: HelixStorage,
    private val clock: Clock,
    private val idGenerator: () -> String,
) {
    fun create(
        objective: String,
        criteria: List<String>,
        budgets: GoalBudgets,
        planId: PlanId? = null,
        planHash: Sha256? = null,
    ): String {
        var created: String? = null
        storage.withTransaction {
            created = saveReadyGoal(objective, criteria, budgets, planId, planHash)
        }
        return created ?: error("a new goal must be saved")
    }

    /** Internal write; create always joins an existing transaction or opens its own. */
    private fun saveReadyGoal(
        objective: String,
        criteria: List<String>,
        budgets: GoalBudgets,
        planId: PlanId?,
        planHash: Sha256?,
    ): String {
        require((planId == null) == (planHash == null)) { "planId and planHash must be set together" }
        val goal =
            Goal.initial(
                GoalId(idGenerator()),
                objective,
                criteria.mapIndexed { index, description -> Criterion("criterion-$index", description) },
                budgets,
                CorrelationId(idGenerator()),
                planId,
                planHash,
            )
        val ready = GoalReducer.reduce(goal, GoalEvent.Ready(null, null)).state
        storage.goals.save(ready.toStoredGoal())
        audit(ready, "goal.created")
        return ready.id.value
    }

    /**
     * Null means this wake is refused and no run/Turn is created. A budget-exhausted Goal
     * may persist its BLOCKED diagnosis in the caller's transaction.
     * Production calls this only from TurnAdmission's outer admission transaction; direct uses in
     * Android tests are fixture construction, not a second runtime admission seam.
     */
    fun start(request: GoalTurnStart): StartedGoalTurn? {
        var started: StartedGoalTurn? = null
        storage.withTransaction {
            if (request.recoveryInspection) {
                started = RoomRecoveryGoalRunStart(storage, clock, idGenerator).start(request)
                return@withTransaction
            }
            if (RoomGoalRoundAllowance(storage).blockIfExhausted(request.goalId)) return@withTransaction
            val previous = storage.goals.resolve(request.goalId).toRuntimeGoal()
            if (com.hilex.core.agent.GoalDriver.admit(
                    previous,
                    request.wakeReason,
                    com.hilex.core.agent.GoalWakePolicy.FOREGROUND,
                ) !is com.hilex.core.agent.GoalRunAdmission.Admitted
            ) {
                return@withTransaction
            }
            val step = GoalReducer.reduce(previous, GoalEvent.Continued(request.wakeReason))
            val effect = step.effects.filterIsInstance<GoalEffect.StartRun>().singleOrNull()
            if (effect != null && !storage.goalTurnBindings.hasUnresolvedCalls(request.goalId)) {
                require(
                    storage.goalRuns.listOpenByGoal(request.goalId).isEmpty(),
                ) { "Goal has an unreconciled open run" }
                val limits = request.turnLimits
                val runId = idGenerator()
                storage.goals.updateGoal(step.state.toStoredGoal())
                storage.goalRuns.open(runId, request.goalId, request.wakeReason.name, clock.now().toEpochMilli())
                val turn =
                    RoomTurnRoundStore.start(
                        storage,
                        clock,
                        idGenerator,
                        request.turn.copy(goalRunId = runId),
                    )
                audit(step.state, "goal.run_started")
                started = StartedGoalTurn(runId, turn, limits)
            }
        }
        return started
    }

    /** Updating a parked budget does not itself continue or start any model/tool work. */
    fun updateBudgets(
        goalId: String,
        budgets: GoalBudgets,
        expectedRevision: Long? = null,
    ): Boolean {
        var changed = false
        storage.withTransaction {
            val control = storage.goalControls.find(goalId)
            if (control?.pendingJson != null) return@withTransaction
            if (expectedRevision != null && (control?.revision ?: 0L) != expectedRevision) return@withTransaction
            if (storage.goals.find(goalId) == null) return@withTransaction
            val step =
                GoalReducer.reduce(
                    storage.goals.resolve(goalId).toRuntimeGoal(),
                    GoalEvent.BudgetsUpdated(budgets),
                )
            if (!step.ignored) {
                storage.goals.updateGoal(step.state.toStoredGoal())
                if (control != null) check(storage.goalControls.settle(goalId, control.revision) == 1)
                audit(step.state, "goal.budgets_updated")
                changed = true
            }
        }
        return changed
    }

    fun setCheckpoint(
        goalId: String,
        checkpoint: com.hilex.core.agent.Checkpoint?,
    ): Boolean {
        var changed = false
        storage.withTransaction {
            val event = checkpoint?.let { GoalEvent.CheckpointScheduled(it) } ?: GoalEvent.CheckpointCleared
            val step = GoalReducer.reduce(storage.goals.resolve(goalId).toRuntimeGoal(), event)
            if (!step.ignored) {
                storage.goals.updateGoal(step.state.toStoredGoal())
                audit(step.state, "goal.checkpoint_updated")
                changed = true
            }
        }
        return changed
    }

    private fun audit(
        goal: Goal,
        type: String,
    ) {
        storage.auditEvents.append(
            idGenerator(),
            goal.correlationId.value,
            type,
            "USER",
            """{"runCount":${goal.runCount},"state":"${goal.state.name}"}""",
            clock.now().toEpochMilli(),
        )
    }
}
