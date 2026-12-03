package com.hilex.app.infrastructure.tools

import com.helix.core.model.Clock
import com.helix.core.storage.HelixStorage
import com.hilex.app.recovery.GoalUsageReservations

/** Tool-call attempts reserve Goal capacity before entering the scheduler, including denied attempts. */
internal class RoomGoalToolCallBudget(
    private val storage: HelixStorage,
    private val clock: Clock,
) {
    fun reserve(
        turnId: String,
        callId: String,
    ): Boolean {
        val binding = storage.goalTurnBindings.byTurn(turnId) ?: return true
        return GoalUsageReservations(storage).reserve(
            GoalUsageReservations.Request(reservationId(callId), binding.runId, GoalUsageReservations.Kind.TOOL),
        )
    }

    fun finish(callId: String) {
        val id = reservationId(callId)
        if (storage.goalUsageReservations.byId(id) != null) {
            GoalUsageReservations(storage).settle(id, 0, 0, clock.now().toEpochMilli())
        }
    }

    private fun reservationId(callId: String): String = "goal-tool:$callId"
}
