package com.hilex.app.infrastructure.agent

import com.helix.core.agent.GoalRecovery
import com.helix.core.agent.PersistedGoal
import com.helix.core.agent.PersistedToolCall
import com.helix.core.agent.PersistedTurn
import com.helix.core.agent.RecoveryCoordinator
import com.helix.core.agent.ToolCallRecovery
import com.helix.core.agent.turn.TurnRecoveryReport
import com.helix.core.model.Clock
import com.helix.core.model.GoalId
import com.helix.core.model.GoalState
import com.helix.core.model.ToolCallId
import com.helix.core.model.ToolCallState
import com.helix.core.model.TurnId
import com.helix.core.model.TurnState
import com.helix.core.storage.HelixStorage
import com.helix.core.storage.mapping.enumByName
import com.hilex.app.recovery.GoalUsageReservations
import java.util.UUID
import com.helix.core.agent.TurnRecovery as CoreTurnRecovery

/**
 * Process-restart recovery (HXA-015): runs when the app starts after any kind of process death
 * (crash, kill, power loss; doc 02 section 5.2, section 11 "强制停止后无法自恢复" — the app
 * recovers its state at the next start, it never resurrects mid-death).
 *
 * [RecoveryCoordinator] (core:agent) makes the decisions from the persisted facts; this class
 * pairs the resulting writes with their audit events in a single [HelixStorage.withTransaction]
 * (doc 9.2: a Turn/ToolCall state update and its audit event commit together).
 *
 * Invariants (asserted by the process-recovery fixture):
 * - a leftover non-terminal Turn is marked INTERRUPTED; RUNNING calls are parked INTERRUPTED,
 *   PENDING and AWAITING_APPROVAL calls are cancelled as never-started (both sit before the
 *   execution-start boundary);
 * - a RUNNING Goal parks in PAUSED with its checkpoint kept and in-flight wake tracking reset
 *   (ADR-0004); every run row still open for that goal is closed with outcome `INTERRUPTED`
 *   and the usage it had already persisted;
 * - nothing is re-executed: the plan only marks/parks/closes, and a recovered turn or goal may
 *   only continue through the explicit resume/wake gates (core:agent `RecoveryCoordinator`
 *   + the reducers);
 * - the operation is idempotent: a second start finds no active turns, no RUNNING goals and no
 *   open runs, and writes nothing.
 */
internal class TurnRecovery(
    private val storage: HelixStorage,
    private val clock: Clock,
) {
    private data class TurnApplied(
        val turnId: String,
        val uncertainToolCalls: List<String>,
        val cancelledCalls: List<String>,
        val parkedCalls: List<String>,
    )

    private data class GoalApplied(
        val goalId: String,
        val closedRuns: List<String>,
    )

    private data class ToolCallsApplied(
        val cancelled: List<String>,
        val parked: List<String>,
    )

    /**
     * Scans the persisted state of the previous process and applies the recovery plan
     * atomically. Safe to run on every start; a pass over an already-recovered database is a
     * no-op (no rows written, no audit events).
     */
    fun recover(): TurnRecoveryReport {
        val now = clock.now().toEpochMilli()
        val unreadableTurns = mutableSetOf<String>()
        val appliedTurns = mutableListOf<TurnApplied>()
        val appliedGoals = mutableListOf<GoalApplied>()
        storage.withTransaction {
            val turns = scanPersistedTurns(unreadableTurns)
            reconcileUnsettledUnderTerminalTurns(now, unreadableTurns)
            val affectedGoals =
                unreadableTurns
                    .mapNotNull { turnId ->
                        storage.goalTurnBindings.byTurn(turnId)?.let { storage.goalRuns.resolve(it.runId).goalId }
                    }.toSet()
            val goals = scanPersistedGoals().filterNot { it.goalId.value in affectedGoals }
            val plan = RecoveryCoordinator.plan(turns, goals)
            unreadableTurns.forEach { turnId ->
                val id = "recovery-unreadable-turn:$turnId"
                if (storage.auditEvents.find(id) == null) {
                    storage.auditEvents.append(id, turnId, "recovery.turn_unreadable", "recovery", "{}", now)
                }
            }
            storage.sessionInputs.parkAllPending("PROCESS_INTERRUPTED", now)
            storage.goalControls.allPending().forEach { control ->
                if (control.goalId in affectedGoals) return@forEach
                check(storage.goalControls.settle(control.goalId, control.revision) == 1)
                audit(
                    storage.goals.resolve(control.goalId).correlationId,
                    "goal.edit_interrupted",
                    """{"revision":${control.revision}}""",
                    now,
                )
            }
            plan.interruptedTurns.forEach { interrupt ->
                appliedTurns += applyTurnInterruption(interrupt, now)
            }
            plan.parkedGoals.forEach { park ->
                appliedGoals += applyGoalPark(park, now)
            }
            val interruptedModels = storage.modelCalls.interruptForInterruptedTurns(now)
            if (interruptedModels > 0) {
                audit("process-recovery", "recovery.model_calls_interrupted", """{"count":$interruptedModels}""", now)
            }
        }
        return TurnRecoveryReport(
            interruptedTurns = appliedTurns.associate { applied -> applied.turnId to applied.uncertainToolCalls },
            cancelledToolCalls =
                appliedTurns
                    .filter { applied -> applied.cancelledCalls.isNotEmpty() }
                    .associate { applied -> applied.turnId to applied.cancelledCalls },
            parkedToolCalls =
                appliedTurns
                    .filter { applied -> applied.parkedCalls.isNotEmpty() }
                    .associate { applied -> applied.turnId to applied.parkedCalls },
            parkedGoals = appliedGoals.map { applied -> applied.goalId },
            closedRuns = appliedGoals.flatMap { applied -> applied.closedRuns },
            unreadableTurns = unreadableTurns,
        )
    }

    private fun reconcileUnsettledUnderTerminalTurns(
        now: Long,
        unreadableTurns: MutableSet<String>,
    ) {
        // A local settlement failure can precede a successfully persisted Turn failure.
        // Reconcile those children too; a terminal parent is not proof of settled effects.
        storage.toolCalls.unsettledUnderTerminalTurns().forEach { call ->
            if (ToolCallState.entries.none { it.name == call.state }) {
                unreadableTurns += call.turnId
                return@forEach
            }
            val neverStarted = call.state in setOf("PENDING", "AWAITING_APPROVAL")
            storage.toolCalls.updateState(
                call,
                if (neverStarted) ToolCallState.CANCELLED else ToolCallState.NEEDS_REVIEW,
            )
            if (neverStarted && storage.toolResults.byToolCall(call.id) == null) {
                storage.toolResults.append(
                    UUID.randomUUID().toString(),
                    call.id,
                    "CANCELLED",
                    "Cancelled before execution during recovery",
                    null,
                )
            }
            val reservation = "goal-tool:${call.callId}"
            if (storage.goalUsageReservations.byId(reservation) != null) {
                GoalUsageReservations(storage).settle(reservation, 0, 0, now)
            }
            audit(call.turnId, "recovery.tool_settlement_incomplete", """{"callId":"${call.callId}"}""", now)
        }
    }

    /** The persisted facts of every non-terminal turn (doc 9.1 `turns` + `tool_calls` rows). */
    private fun scanPersistedTurns(unreadableTurns: MutableSet<String>): List<PersistedTurn> =
        storage.turns.listActive().mapNotNull { turn ->
            val phase = TurnState.entries.firstOrNull { it.name == turn.state }
            val calls = storage.toolCalls.listByTurn(turn.id)
            if (phase == null || calls.any { call -> ToolCallState.entries.none { it.name == call.state } }) {
                unreadableTurns += turn.id
                return@mapNotNull null
            }
            PersistedTurn(
                turnId = TurnId(turn.id),
                phase = phase,
                toolCalls =
                    calls.map { call ->
                        PersistedToolCall(
                            callId = ToolCallId(call.callId),
                            state = toolCallState(call.state),
                        )
                    },
            )
        }

    private fun scanPersistedGoals(): List<PersistedGoal> =
        storage.goals
            .listByState(GoalState.RUNNING.name)
            .map { goal -> PersistedGoal(GoalId(goal.id), GoalState.RUNNING) }

    /** Marks the turn INTERRUPTED, cancels never-started calls, parks running calls, and audits both. */
    private fun applyTurnInterruption(
        interrupt: CoreTurnRecovery.Interrupt,
        now: Long,
    ): TurnApplied {
        val turn = storage.turns.resolve(interrupt.turnId.value)
        val calls = applyToolCallRecovery(turn.id, now)
        // A backward wall-clock step between the dead process and this start (manual time
        // change, NTP correction) must not wedge recovery: clamp endedAt to startedAt so the
        // repository invariant holds while the audit keeps the real `now`.
        storage.turns.updateState(
            turn,
            TurnState.INTERRUPTED,
            turn.stepCount,
            now.coerceAtLeast(turn.startedAt),
            if (turn.state == TurnState.CANCELLING.name) "USER_STOP" else turn.errorCode,
        )
        val uncertain = interrupt.uncertainToolCalls.map { it.value }
        auditRecoveredTurn(turn.id, turn.sessionId, uncertain, calls, now)
        return TurnApplied(turn.id, uncertain, calls.cancelled, calls.parked)
    }

    private fun applyToolCallRecovery(
        turnId: String,
        now: Long,
    ): ToolCallsApplied {
        val cancelled = mutableListOf<String>()
        val parked = mutableListOf<String>()
        storage.toolCalls.listByTurn(turnId).forEach { call ->
            when (
                RecoveryCoordinator.recoveryForToolCall(
                    PersistedToolCall(ToolCallId(call.callId), toolCallState(call.state)),
                )
            ) {
                ToolCallRecovery.CancelNotStarted -> {
                    storage.toolCalls.updateState(call, ToolCallState.CANCELLED)
                    if (storage.toolResults.byToolCall(call.id) == null) {
                        storage.toolResults.append(
                            UUID.randomUUID().toString(),
                            call.id,
                            "CANCELLED",
                            "Cancelled before execution during recovery",
                            null,
                        )
                    }
                    val reservation = "goal-tool:${call.callId}"
                    if (storage.goalUsageReservations.byId(reservation) != null) {
                        GoalUsageReservations(storage).settle(reservation, 0, 0, now)
                    }
                    cancelled += call.callId
                }

                ToolCallRecovery.ParkInterrupted -> {
                    storage.toolCalls.updateState(call, ToolCallState.INTERRUPTED)
                    parked += call.callId
                }

                ToolCallRecovery.Keep -> {
                    Unit
                }
            }
        }
        cancelled.sort()
        parked.sort()
        return ToolCallsApplied(cancelled, parked)
    }

    private fun auditRecoveredTurn(
        turnId: String,
        correlationId: String,
        uncertain: List<String>,
        calls: ToolCallsApplied,
        now: Long,
    ) {
        audit(
            correlationId = correlationId,
            type = "recovery.turn_interrupted",
            payload =
                """{"turn":"$turnId","uncertainToolCalls":[${uncertain.joinToString(",") { "\"$it\"" }}]}""",
            at = now,
        )
        if (calls.cancelled.isNotEmpty()) {
            audit(
                correlationId = correlationId,
                type = "recovery.tool_calls_cancelled_before_start",
                payload =
                    """{"turn":"$turnId","toolCalls":[${calls.cancelled.joinToString(",") { "\"$it\"" }}]}""",
                at = now,
            )
        }
        if (calls.parked.isNotEmpty()) {
            audit(
                correlationId = correlationId,
                type = "recovery.tool_calls_parked",
                payload =
                    """{"turn":"$turnId","toolCalls":[${calls.parked.joinToString(",") { "\"$it\"" }}]}""",
                at = now,
            )
        }
    }

    /**
     * Parks a RUNNING goal in PAUSED, or BLOCKED for unresolved effects/budget, and closes runs.
     * ADR-0004/0039: the checkpoint is kept
     * — it survives as a wake source; the in-flight wake is dropped, the same semantics as
     * `GoalReducer.afterProcessDeath` on the domain Goal).
     */
    private fun applyGoalPark(
        park: GoalRecovery.Park,
        now: Long,
    ): GoalApplied {
        val recoveringRuns = storage.goalRuns.listOpenByGoal(park.goalId.value)
        recoveringRuns.forEach { GoalUsageReservations(storage).recoverRun(it.id, now) }
        val goal = storage.goals.resolve(park.goalId.value)
        val uncertain = storage.goalTurnBindings.hasUnsettledCalls(goal.id)
        val parkedState = if (uncertain || goal.state == "BLOCKED") GoalState.BLOCKED else GoalState.PAUSED
        val outcome = if (uncertain) "BLOCKED(NEEDS_REVIEW)" else OUTCOME_INTERRUPTED
        storage.goals.updateGoal(goal.copy(state = parkedState.name, currentWakeMillis = 0L))
        val closedRuns =
            storage.goalRuns.listOpenByGoal(goal.id).map { run ->
                // Clock-rewind clamp: see the turn interruption above.
                val endedAt = now.coerceAtLeast(run.startedAt)
                storage.goalRuns.finish(
                    run,
                    outcome,
                    endedAt,
                    // Offline wall time after the last durable checkpoint is not execution
                    // usage. Keeping the persisted monotonic counter prevents a long offline
                    // interval or wall-clock change from minting/consuming Goal budget.
                    run.wakeDurationMillis ?: 0L,
                    run.modelCalls,
                    run.toolCalls,
                    run.tokens,
                )
                audit(
                    correlationId = goal.correlationId,
                    type = "recovery.run_closed",
                    payload =
                        """{"goal":"${goal.id}","run":"${run.id}","outcome":"$outcome"}""",
                    at = now,
                )
                run.id
            }
        audit(
            correlationId = goal.correlationId,
            type = "recovery.goal_parked",
            payload = """{"goal":"${goal.id}"}""",
            at = now,
        )
        return GoalApplied(goal.id, (closedRuns + recoveringRuns.map { it.id }).distinct())
    }

    private fun toolCallState(name: String): ToolCallState {
        val state = enumByName(name, ToolCallState::class.java, "tool call state")
        return state
    }

    private fun audit(
        correlationId: String,
        type: String,
        payload: String,
        at: Long,
    ) {
        storage.auditEvents.append(
            id = "recovery-${UUID.randomUUID()}",
            correlationId = correlationId,
            type = type,
            actor = "recovery",
            redactedPayload = payload,
            timestamp = at,
        )
    }

    private companion object {
        const val OUTCOME_INTERRUPTED = "INTERRUPTED"
    }
}
