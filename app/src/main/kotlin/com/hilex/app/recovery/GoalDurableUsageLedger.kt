package com.hilex.app.recovery

import com.hilex.core.model.GoalState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.mapping.StoredGoal

/**
 * Atomic, monotonic Goal usage accounting required by ADR-0004.
 *
 * The run row and goal lifetime counters commit in one Room transaction.
 * Each supplied duration delta is bounded by [MAX_UNACCOUNTED_MILLIS]. This validation alone
 * does not prove a bounded crash window: production callers must persist admission before
 * execution and reconcile outstanding usage. Post-call checkpoints can be lost before commit.
 */
class GoalDurableUsageLedger(
    private val storage: HelixStorage,
) {
    enum class Boundary {
        MODEL,
        TOOL,
        SIDE_EFFECT,
        HEARTBEAT,
    }

    data class Delta(
        val modelCalls: Int = 0,
        val toolCalls: Int = 0,
        val tokens: Long = 0,
        val durationMillis: Long = 0,
    )

    fun checkpoint(
        goalId: String,
        runId: String,
        boundary: Boundary,
        delta: Delta,
        atMillis: Long,
    ) {
        validate(boundary, delta, atMillis)
        storage.withTransaction { persist(goalId, runId, delta) }
    }

    private fun validate(
        boundary: Boundary,
        delta: Delta,
        atMillis: Long,
    ) {
        require(atMillis >= 0) { "atMillis must be >= 0" }
        require(delta.modelCalls >= 0 && delta.toolCalls >= 0 && delta.tokens >= 0 && delta.durationMillis >= 0) {
            "usage delta must be non-negative"
        }
        require(delta.durationMillis <= MAX_UNACCOUNTED_MILLIS) {
            "duration checkpoint exceeds $MAX_UNACCOUNTED_MILLIS ms"
        }
        require(boundary != Boundary.MODEL || delta.modelCalls == 1) { "MODEL boundary accounts exactly one call" }
        require(boundary != Boundary.TOOL || delta.toolCalls == 1) { "TOOL boundary accounts exactly one call" }
        require(boundary != Boundary.HEARTBEAT || delta.modelCalls + delta.toolCalls == 0) {
            "HEARTBEAT cannot account calls"
        }
    }

    private fun persist(
        goalId: String,
        runId: String,
        delta: Delta,
    ) {
        val goal = storage.goals.resolve(goalId)
        val run = storage.goalRuns.resolve(runId)
        require(run.goalId == goalId) { "run does not belong to goal" }
        require(goal.state == GoalState.RUNNING.name) { "goal is not RUNNING" }
        val next = add(goal, delta)
        storage.goals.updateGoal(next)
        storage.goalRuns.checkpointUsage(
            run,
            Math.addExact(run.modelCalls, delta.modelCalls),
            Math.addExact(run.toolCalls, delta.toolCalls),
            Math.addExact(run.tokens, delta.tokens),
            Math.addExact(run.wakeDurationMillis ?: 0L, delta.durationMillis),
        )
    }

    private fun add(
        goal: StoredGoal,
        delta: Delta,
    ): StoredGoal =
        goal.copy(
            modelCalls = Math.addExact(goal.modelCalls, delta.modelCalls),
            toolCalls = Math.addExact(goal.toolCalls, delta.toolCalls),
            totalTokens = Math.addExact(goal.totalTokens, delta.tokens),
            runTimeMillis = Math.addExact(goal.runTimeMillis, delta.durationMillis),
            currentWakeMillis = Math.addExact(goal.currentWakeMillis, delta.durationMillis),
        )

    companion object {
        const val MAX_UNACCOUNTED_MILLIS: Long = 5_000
    }
}
