package com.hilex.app.infrastructure.agent

import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticContext
import com.hilex.app.diagnostics.DiagnosticKind
import com.hilex.app.recovery.GoalUsageReservations
import com.hilex.core.agent.GoalRecovery
import com.hilex.core.agent.PersistedGoal
import com.hilex.core.agent.PersistedToolCall
import com.hilex.core.agent.PersistedTurn
import com.hilex.core.agent.RecoveryCoordinator
import com.hilex.core.agent.ToolCallRecovery
import com.hilex.core.agent.turn.TurnRecoveryReport
import com.hilex.core.model.Clock
import com.hilex.core.model.GoalId
import com.hilex.core.model.GoalState
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.ToolCallState
import com.hilex.core.model.TurnId
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.mapping.enumByName
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import com.hilex.core.agent.TurnRecovery as CoreTurnRecovery

/**
 * Process-restart recovery (HXA-015): runs when the app starts after any kind of process death
 * (crash, kill, power loss; doc 02 section 5.2, section 11 "强制停止后无法自恢复" — the app
 * recovers its state at the next start, it never resurrects mid-death).
 *
 * [RecoveryCoordinator] (core:agent) makes the decisions from the persisted facts; this class
 * commits the resulting state changes together and publishes observations after the commit.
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
        val observations = RecoveryObservations()
        storage.withTransaction {
            val turns = scanPersistedTurns(unreadableTurns)
            reconcileUnsettledUnderTerminalTurns(now, unreadableTurns, observations)
            val affectedGoals =
                unreadableTurns
                    .mapNotNull { turnId ->
                        storage.goalTurnBindings.byTurn(turnId)?.let { storage.goalRuns.resolve(it.runId).goalId }
                    }.toSet()
            val goals = scanPersistedGoals().filterNot { it.goalId.value in affectedGoals }
            val plan = RecoveryCoordinator.plan(turns, goals)
            unreadableTurns.forEach { turnId ->
                observations.add(turnId, "recovery.turn_unreadable", buildJsonObject {})
            }
            storage.sessionInputs.parkAllPending("PROCESS_INTERRUPTED", now)
            storage.goalControls.allPending().forEach { control ->
                if (control.goalId in affectedGoals) return@forEach
                check(storage.goalControls.settle(control.goalId, control.revision) == 1)
                observations.add(
                    storage.goals.resolve(control.goalId).correlationId,
                    "goal.edit_interrupted",
                    buildJsonObject { put("revision", control.revision) },
                )
            }
            plan.interruptedTurns.forEach { interrupt ->
                appliedTurns += applyTurnInterruption(interrupt, now, observations)
            }
            plan.parkedGoals.forEach { park ->
                appliedGoals += applyGoalPark(park, now, observations)
            }
            val interruptedModels = storage.modelCalls.interruptForInterruptedTurns(now)
            if (interruptedModels > 0) {
                val body = buildJsonObject { put("count", interruptedModels) }
                observations.add("process-recovery", "recovery.model_calls_interrupted", body)
            }
        }
        observations.publish()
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
        observations: RecoveryObservations,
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
            observations.add(
                call.turnId,
                "recovery.tool_settlement_incomplete",
                buildJsonObject { put("callId", call.id) },
                turnId = call.turnId,
            )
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
        observations: RecoveryObservations,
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
        observations.recoveredTurn(turn.id, turn.sessionId, uncertain, calls)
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

    private fun RecoveryObservations.recoveredTurn(
        turnId: String,
        correlationId: String,
        uncertain: List<String>,
        calls: ToolCallsApplied,
    ) {
        fun recordCalls(
            event: String,
            key: String,
            callIds: List<String>,
        ) {
            val body =
                buildJsonObject {
                    put("turn", turnId)
                    put(key, JsonArray(callIds.map(::JsonPrimitive)))
                }
            add(correlationId, event, body, turnId)
        }
        recordCalls("recovery.turn_interrupted", "uncertainToolCalls", uncertain)
        if (calls.cancelled.isNotEmpty()) {
            recordCalls("recovery.tool_calls_cancelled_before_start", "toolCalls", calls.cancelled)
        }
        if (calls.parked.isNotEmpty()) recordCalls("recovery.tool_calls_parked", "toolCalls", calls.parked)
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
        observations: RecoveryObservations,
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
                observations.add(
                    correlationId = goal.correlationId,
                    type = "recovery.run_closed",
                    payload =
                        buildJsonObject {
                            put("goal", goal.id)
                            put("run", run.id)
                            put("outcome", outcome)
                        },
                )
                run.id
            }
        observations.add(
            correlationId = goal.correlationId,
            type = "recovery.goal_parked",
            payload = buildJsonObject { put("goal", goal.id) },
        )
        return GoalApplied(goal.id, (closedRuns + recoveringRuns.map { it.id }).distinct())
    }

    private fun toolCallState(name: String): ToolCallState {
        val state = enumByName(name, ToolCallState::class.java, "tool call state")
        return state
    }

    private class RecoveryObservations {
        private val pending = mutableListOf<() -> Unit>()

        fun add(
            correlationId: String,
            type: String,
            payload: JsonObject,
            turnId: String? = null,
        ) {
            pending += {
                val context =
                    DiagnosticContext(
                        sessionId =
                            correlationId.takeIf {
                                turnId != null && it != turnId && DiagnosticContext.ID.matches(it)
                            },
                        turnId = turnId?.takeIf(DiagnosticContext.ID::matches),
                    )
                DiagnosticArchives.record(
                    DiagnosticKind.LOG,
                    type,
                    payload.toString(),
                    owner = (turnId ?: correlationId).takeIf(DiagnosticContext.ID::matches),
                    context = context,
                )
            }
        }

        fun publish() = pending.forEach { it() }
    }

    private companion object {
        const val OUTCOME_INTERRUPTED = "INTERRUPTED"
    }
}
