package com.hilex.app.infrastructure.agent

import com.hilex.core.agent.RecoveryInspectionSnapshot
import com.hilex.core.model.ToolCallState
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.feature.conversation.application.recovery.TurnRecoveryClaim
import com.hilex.feature.conversation.application.recovery.TurnRecoveryStore

/** Admission/Stop share the executor gate. A claim and original binding are read in one Room snapshot. */
internal class RoomTurnRecoveryStore(
    private val storage: HelixStorage,
    private val executionGate: Any,
    private val finishTask: (String, String, Boolean) -> Unit,
) : TurnRecoveryStore {
    override fun claim(
        turnId: String,
        at: Long,
    ): TurnRecoveryClaim =
        command {
            val turn = storage.turns.find(turnId) ?: return@command TurnRecoveryClaim.Unavailable
            val session = storage.sessions.find(turn.sessionId) ?: return@command TurnRecoveryClaim.Unavailable
            if (session.archivedAt != null) return@command TurnRecoveryClaim.Unavailable
            val inspection = AutomaticRecoveryPolicy.isInspection(turn)
            if (!inspection && !AutomaticRecoveryPolicy.eligible(turn)) return@command TurnRecoveryClaim.Unavailable
            if (!hasReadableStates(turnId, turn.state)) return@command TurnRecoveryClaim.Unavailable
            if (inspection) {
                return@command if (turn.state in TERMINAL) {
                    TurnRecoveryClaim.InspectionFinished(turn.state != "COMPLETED")
                } else {
                    TurnRecoveryClaim.Unavailable
                }
            }
            if (storage.turns
                    .listBySession(turn.sessionId)
                    .lastOrNull()
                    ?.id != turn.id || hasSuccessor(turnId)
            ) {
                return@command TurnRecoveryClaim.Unavailable
            }
            val id = AutomaticRecoveryPolicy.requestId(turnId)
            if (storage.auditEvents.find(id) != null) return@command TurnRecoveryClaim.AlreadyClaimed
            storage.auditEvents.append(id, turn.sessionId, "recovery.claimed", "SYSTEM", "{}", at)
            TurnRecoveryClaim.Claimed(inspectionSnapshot(turnId))
        }

    private fun inspectionSnapshot(turnId: String): RecoveryInspectionSnapshot? {
        val record = storage.turnRuntimeRecords.find(turnId) ?: return null
        return try {
            val snapshot = TurnRuntimeRecordCodec.decode(record)
            RecoveryInspectionSnapshot(
                snapshot.providerId,
                snapshot.modelId,
                snapshot.providerSnapshot,
                snapshot.control,
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun hasReadableStates(
        turnId: String,
        state: String,
    ): Boolean =
        TurnState.entries.any { it.name == state } &&
            storage.toolCalls.listByTurn(turnId).all { call -> ToolCallState.entries.any { it.name == call.state } }

    override fun hasSuccessor(parentTurnId: String): Boolean =
        storage.turns.resolveByClientRequestId(AutomaticRecoveryPolicy.requestId(parentTurnId)) != null

    override fun finish(
        turnId: String,
        reason: String,
        inspectionFailed: Boolean,
    ) = command {
        val turn = storage.turns.find(turnId) ?: return@command
        if (reason in setOf("RECOVERY_INTERRUPTED", "RECOVERY_UNAVAILABLE", "RECOVERY_HOST_FINISHED") &&
            hasSuccessor(turnId)
        ) {
            return@command
        }
        finishTask(turnId, reason, inspectionFailed)
        if (AutomaticRecoveryPolicy.isInspection(turn)) {
            finishTask(requireNotNull(turn.recoveryFromTurnId), reason, inspectionFailed)
        }
    }

    private fun <T> command(block: () -> T): T =
        synchronized(executionGate) {
            var result: T? = null
            storage.withTransaction { result = block() }
            @Suppress("UNCHECKED_CAST")
            result as T
        }

    private companion object {
        val TERMINAL = setOf("COMPLETED", "FAILED", "CANCELLED", "INTERRUPTED", "NEEDS_REVIEW")
    }
}
