package com.hilex.core.agent.runtime

import com.hilex.core.agent.CancelResult
import com.hilex.core.agent.turn.TurnCancellationReceipt
import com.hilex.core.agent.turn.TurnStopSource
import com.hilex.core.model.TurnId
import com.hilex.core.model.TurnState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Application cancellation commands; callers identify the original Turn, never a UI selection. */
fun interface TurnStopCommands {
    suspend fun cancel(turnId: TurnId): CancelResult
}

/** Cancels pending authorization for this Turn, without granting or executing any tool. */
fun interface PendingTurnApprovalCancellation {
    fun cancel(turnId: String)
}

/** Revokes only the targeted Turn's live delivery activation; it never creates a successor. */
interface TurnDeliveryControl {
    fun handoffOwner(sessionId: String): String?

    fun disarmTurn(
        sessionId: String,
        turnId: String,
    )

    fun disarm(sessionId: String)

    fun forgetUserRequests(turnId: String)
}

/**
 * Owns stop admission and live signalling. The durable store commits before signals are sent; accepted stop
 * never claims executor exit, terminal settlement or rollback of an external effect.
 */
class StopTurnCommandHandler(
    private val turnEngine: TurnEngine,
    private val delivery: TurnDeliveryControl,
    private val pendingApprovals: PendingTurnApprovalCancellation,
) : TurnStopCommands {
    override suspend fun cancel(turnId: TurnId): CancelResult = cancel(turnId, TurnStopSource.RUNTIME_COMMAND)

    suspend fun cancel(
        turnId: TurnId,
        source: TurnStopSource,
    ): CancelResult = requireNotNull(stop(turnId.value, "USER_STOP", source))

    suspend fun stopTask(
        turnId: String,
        pause: Boolean,
        systemReason: String?,
        source: TurnStopSource = TurnStopSource.RUNTIME_COMMAND,
    ): Unit =
        withContext(Dispatchers.IO + NonCancellable) {
            val stopSource = systemReason?.let(TurnStopSource::valueOf) ?: source
            require(systemReason == null || stopSource.isForegroundServiceFailure)
            if (pause) {
                if (!turnEngine.store.requestGoalPause(turnId)) {
                    return@withContext
                }
            }
            stop(turnId, "USER_STOP", stopSource)
            Unit
        }

    suspend fun stopScheduled(
        turnId: String,
        sessionId: String,
        reason: String,
    ): CancelResult {
        require(reason in SCHEDULED_REASONS)
        return requireNotNull(stop(turnId, reason, TurnStopSource.valueOf(reason), expectedSessionId = sessionId))
    }

    private suspend fun stop(
        turnId: String,
        reason: String,
        source: TurnStopSource,
        expectedSessionId: String? = null,
    ): CancelResult? =
        withContext(Dispatchers.IO + NonCancellable) {
            synchronized(turnEngine.executionGate) {
                val task = turnEngine.store.findTurn(turnId) ?: return@synchronized CancelResult.NotFound
                check(expectedSessionId == null || task.sessionId == expectedSessionId) { "turn/session mismatch" }
                val owner = turnEngine.liveExecution.active(task.sessionId)
                val handoffOwner = delivery.handoffOwner(task.sessionId)
                val ownsHandoff = owner == null && handoffOwner == turnId
                val ownsDelivery = owner?.turnId == turnId || ownsHandoff
                val active = owner?.takeIf { it.turnId == turnId }
                val decision =
                    turnEngine.requestCancel(
                        turnId = turnId,
                        sessionId = task.sessionId,
                        hasLiveDriver = active != null,
                        parkTerminalDelivery = ownsDelivery,
                        reason = reason,
                        source = source,
                    )
                if (decision != TurnCancellationReceipt.TransportNoLongerActive) {
                    if (ownsDelivery || (owner == null && handoffOwner == null)) {
                        delivery.disarmTurn(task.sessionId, turnId)
                    }
                    delivery.forgetUserRequests(turnId)
                }
                finishStop(decision, ownsDelivery, active, task.sessionId, turnId, source)
            }
        }

    private fun finishStop(
        decision: TurnCancellationReceipt,
        ownsDelivery: Boolean,
        active: LiveTurnHandle?,
        sessionId: String,
        turnId: String,
        source: TurnStopSource,
    ): CancelResult? =
        when (decision) {
            TurnCancellationReceipt.TransportNoLongerActive -> {
                null
            }

            TurnCancellationReceipt.NotFound -> {
                CancelResult.NotFound
            }

            is TurnCancellationReceipt.AlreadyTerminal -> {
                if (ownsDelivery) delivery.disarm(sessionId)
                CancelResult.AlreadyTerminal(decision.phase)
            }

            TurnCancellationReceipt.ReviewRequired -> {
                CancelResult.ReviewRequired
            }

            TurnCancellationReceipt.SignalLive -> {
                if (source.isForegroundServiceFailure) turnEngine.requestSystemStop(turnId, source.name)
                delivery.disarm(sessionId)
                turnEngine.publishObservation(TurnObservation(turnId, TurnState.CANCELLING))
                active?.signalCancel()
                pendingApprovals.cancel(turnId)
                active?.job?.cancel()
                CancelResult.StopAccepted
            }
        }

    private companion object {
        val SCHEDULED_REASONS = setOf("SCHEDULED_USER_STOP", "SCHEDULED_TIMEOUT", "SCHEDULED_INTERRUPTED")
    }
}
