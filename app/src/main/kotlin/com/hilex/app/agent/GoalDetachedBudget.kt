package com.hilex.app.agent

import com.hilex.app.recovery.GoalUsageReservations
import com.hilex.core.model.Clock
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.feature.conversation.application.goals.DetachedGoalBudget

/** Host bridge from one authorized Job to the original Goal clock. No new run, wake or authorization. */
internal class GoalDetachedBudget(
    private val storage: HelixStorage,
    private val clock: Clock,
    private val timerFor: (String) -> GoalLeaseControl?,
    private val monotonicMillis: () -> Long = android.os.SystemClock::elapsedRealtime,
) : DetachedGoalBudget {
    @Suppress("ReturnCount") // Ordinary Turn, missing live Goal clock and accepted lease have distinct outcomes.
    override fun prepare(
        sessionId: String,
        turnId: String,
        executionId: String,
        requestedMillis: Long,
    ): Long {
        check(storage.turns.resolve(turnId).sessionId == sessionId)
        val binding = storage.goalTurnBindings.byTurn(turnId) ?: return requestedMillis
        val timer = timerFor(turnId) ?: return 0
        val allocation =
            timer.transferToLease(reservationId(executionId), requestedMillis) { lease ->
                check(lease.runId == binding.runId)
                storage.goalUsageReservations.bindLease(
                    lease.id,
                    lease.runId,
                    turnId,
                    lease.startedElapsedMs,
                    lease.durationMs,
                )
            }
        return allocation?.durationMs ?: 0
    }

    /** Original live launcher only; the Job is proven not to have started. */
    override fun reject(
        sessionId: String,
        turnId: String,
        executionId: String,
    ) = settle(sessionId, turnId, executionId, monotonicMillis())

    /** Caller must verify the original Job terminal and finish its result effects before this step. */
    override fun settle(
        sessionId: String,
        turnId: String,
        executionId: String,
        terminalElapsedMs: Long?,
    ) {
        val allocation = allocation(sessionId, turnId, executionId)
        if (allocation != null) {
            check(terminalElapsedMs == null || terminalElapsedMs >= allocation.startedElapsedMs) {
                "Job terminal clock predates its host allocation"
            }
            if (timerFor(turnId)?.completeLease(allocation) != true) {
                val reservations = GoalUsageReservations(storage)
                if (terminalElapsedMs == null) {
                    reservations.recoverLease(allocation.id, clock.now().toEpochMilli())
                } else {
                    reservations.checkpointLease(
                        allocation.id,
                        terminalElapsedMs - allocation.startedElapsedMs,
                        clock.now().toEpochMilli(),
                        terminal = true,
                    )
                }
            }
        }
        // Retry run settlement even if a previous attempt already settled its lease.
        if (TurnState.valueOf(storage.turns.resolve(turnId).state).isTerminal) {
            GoalRunSettlement(storage, clock).settle(turnId)
        }
    }

    @Suppress("ReturnCount") // No Goal, no allocation and a settled allocation carry no remaining lease.
    private fun allocation(sessionId: String, turnId: String, executionId: String): GoalLeaseAllocation? {
        check(storage.turns.resolve(turnId).sessionId == sessionId)
        val binding = storage.goalTurnBindings.byTurn(turnId) ?: return null
        val reservation = storage.goalUsageReservations.byId(reservationId(executionId)) ?: return null
        if (reservation.state != "PENDING") return null
        check(reservation.runId == binding.runId && reservation.kind == "TIME_LEASE")
        check(reservation.leaseTurnId == turnId)
        return GoalLeaseAllocation(
            reservation.id,
            binding.runId,
            checkNotNull(reservation.leaseStartedElapsedMs),
            checkNotNull(reservation.leaseDurationMs),
        )
    }

    private fun reservationId(executionId: String) = "proot-lease-$executionId"
}
