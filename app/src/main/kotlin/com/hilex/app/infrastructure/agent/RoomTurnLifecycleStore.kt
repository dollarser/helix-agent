package com.hilex.app.infrastructure.agent

import com.hilex.app.agent.AutomaticGoalContinuation
import com.hilex.app.diagnostics.runObservationSink
import com.hilex.app.foreground.DataSyncForegroundController
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.agent.TerminalCommitCommand
import com.hilex.core.agent.TurnReviewCheckpoint
import com.hilex.core.agent.turn.CancelTurnCommand
import com.hilex.core.agent.turn.ReviewResolutionCommand
import com.hilex.core.agent.turn.TurnAdmissionCommand
import com.hilex.core.agent.turn.TurnCancellationReceipt
import com.hilex.core.agent.turn.TurnLifecycleSnapshot
import com.hilex.core.agent.turn.TurnLifecycleStore
import com.hilex.core.agent.turn.TurnTerminalReleaseReceipt
import com.hilex.core.model.Clock
import com.hilex.core.model.ModelRole
import com.hilex.core.model.RunLogScope
import com.hilex.core.model.TurnState
import com.hilex.core.model.observe
import com.hilex.core.storage.HelixStorage
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The single Room lifecycle adapter. Durable facts commit before Core signals or releases owners. */
@Suppress("TooManyFunctions") // Implements one closed durable lifecycle port.
internal class RoomTurnLifecycleStore(
    private val storage: HelixStorage,
    private val clock: Clock,
    private val idGenerator: () -> String,
    private val beforeAdmission: () -> Unit = {},
) : TurnLifecycleStore {
    private val admission = TurnAdmission(storage, clock, idGenerator)
    private val settlement = TurnSettlement(storage, clock, idGenerator)
    private val reviewParking = TurnReviewParking(storage)
    private val reviewResolution = TurnReviewResolution(storage, clock)

    override fun admit(command: TurnAdmissionCommand) =
        synchronized(com.hilex.app.backup.ProfileReplacement.lock) {
            beforeAdmission()
            admission.start(command)
        }

    override fun submissionReceipt(
        clientRequestId: String,
        sessionId: String,
        inputFingerprint: String,
    ) = admission.receipt(clientRequestId, sessionId, inputFingerprint)

    override fun recoveryPredecessor(
        sessionId: String,
        clientRequestId: String,
    ) = admission.recoveryPredecessor(sessionId, clientRequestId)

    override fun sessionBlocker(sessionId: String) = DurableSessionGate(storage).blocker(sessionId)

    override suspend fun commitTerminal(command: TerminalCommitCommand) = settlement.commitTerminal(command)

    override suspend fun resolveReview(command: ReviewResolutionCommand) = reviewResolution.resolve(command)

    override fun recoverOnStartup() = TurnRecovery(storage, clock).recover()

    override fun finishAutomaticRecovery(
        parentId: String,
        reason: String,
        inspectionFailed: Boolean,
    ) = AutomaticRecoverySettlement(storage, clock).finish(parentId, reason, inspectionFailed)

    override fun findTurn(turnId: String): TurnLifecycleSnapshot? =
        storage.turns.find(turnId)?.let {
            TurnLifecycleSnapshot(it.id, it.sessionId, TurnState.valueOf(it.state))
        }

    override fun persistedPhase(turnId: String): TurnState? = findTurn(turnId)?.phase

    override fun persistedAssistantText(turnId: String): String? {
        val turn = storage.turns.find(turnId) ?: return null
        return storage.messages
            .listBySession(turn.sessionId)
            .lastOrNull { it.turnId == turnId && it.role == ModelRole.ASSISTANT.name }
            ?.let(storage.messages::readContent)
            ?.takeIf(String::isNotBlank)
    }

    override fun requestGoalPause(turnId: String): Boolean =
        storage.goalTurnBindings.byTurn(turnId) != null &&
            storage.turns.requestPause(turnId, clock.now().toEpochMilli())

    override fun parkForReview(checkpoint: TurnReviewCheckpoint) {
        storage.withTransaction {
            reviewParking.persist(checkpoint)
            storage.sessionInputs.parkSessionInputs(
                checkpoint.sessionId,
                "TURN_NEEDS_REVIEW",
                clock.now().toEpochMilli(),
            )
        }
        runObservationSink.observe(
            RunLogScope(checkpoint.sessionId, checkpoint.turnId),
            "turn.needs_review",
            buildJsonObject { put("count", checkpoint.reviewCallIds.size) },
        )
    }

    override fun prepareTerminalRelease(
        turnId: String,
        sessionId: String,
        outcome: ModelStreamTerminal,
    ): TurnTerminalReleaseReceipt {
        var receipt: TurnTerminalReleaseReceipt? = null
        storage.withTransaction {
            val turn = storage.turns.resolve(turnId)
            require(turn.sessionId == sessionId) { "turn/session mismatch" }
            val goalLocalLimit =
                storage.goalTurnBindings.byTurn(turnId) != null &&
                    AutomaticGoalContinuation.accepts(outcome.state.name, outcome.errorCode, turn.pauseRequestedAt)
            if (outcome.state != TurnState.COMPLETED && !goalLocalLimit) {
                storage.sessionInputs.parkSessionInputs(sessionId, "TURN_NOT_COMPLETED", clock.now().toEpochMilli())
            }
            val goalsToReconcile =
                buildSet {
                    storage.goalTurnBindings.byTurn(turnId)?.let { add(storage.goalRuns.resolve(it.runId).goalId) }
                    storage.goalControls.pendingForTurn(turnId).forEach { add(it.goalId) }
                }
            val discarded = RoomGoalEditSettlement(storage).settle(turnId)
            goalsToReconcile.forEach {
                com.hilex.app.infrastructure.agent
                    .RoomGoalRoundAllowance(
                        storage,
                    ).blockIfExhausted(it)
            }
            storage.sessionInputs
                .listPending(sessionId)
                .filter {
                    it.delivery == com.hilex.core.model.input.SessionInputDelivery.STEER &&
                        it.expectedTurnId == turnId &&
                        it.state == com.hilex.core.storage.repository.SessionInputState.PENDING
                }.forEach {
                    storage.sessionInputs.markNeedsAttention(
                        it.inputId,
                        it.revision,
                        "STEER_TARGET_FINISHED",
                        clock.now().toEpochMilli(),
                    )
                }
            val parent = turn.recoveryFromTurnId.takeIf { AutomaticRecoveryPolicy.isInspection(turn) }
            if (parent !=
                null
            ) {
                AutomaticRecoverySettlement(storage, clock).finish(
                    parent,
                    "RECOVERY_INSPECTION_FINISHED",
                    outcome.state != TurnState.COMPLETED,
                )
            }
            receipt = TurnTerminalReleaseReceipt(discarded, parent)
        }
        return requireNotNull(receipt)
    }

    override fun parkFailedTerminalDelivery(
        turnId: String,
        sessionId: String,
    ) {
        storage.withTransaction {
            val turn = storage.turns.resolve(turnId)
            require(turn.sessionId == sessionId && TurnState.valueOf(turn.state).isTerminal)
            storage.sessionInputs.parkSessionInputs(sessionId, "TURN_RELEASE_FAILED", clock.now().toEpochMilli())
        }
    }

    override fun parkUnknownDelivery(
        turnId: String,
        sessionId: String,
    ) {
        storage.withTransaction {
            require(storage.turns.resolve(turnId).sessionId == sessionId) { "turn/session mismatch" }
            storage.sessionInputs.parkSessionInputs(sessionId, "TURN_NEEDS_REVIEW", clock.now().toEpochMilli())
        }
    }

    override fun cancel(command: CancelTurnCommand): TurnCancellationReceipt {
        var stoppedFrom: TurnState? = null
        var decision: TurnCancellationReceipt = TurnCancellationReceipt.NotFound
        storage.withTransaction {
            val turn = storage.turns.find(command.turnId) ?: return@withTransaction
            require(turn.sessionId == command.sessionId) { "turn/session mismatch" }
            val phase = TurnState.valueOf(turn.state)
            if (transportStopIsStale(command, phase)) {
                decision = TurnCancellationReceipt.TransportNoLongerActive
                return@withTransaction
            }
            stoppedFrom = phase
            recordUserStop(turn, phase, command.reason, command.parkTerminalDelivery)
            decision =
                when {
                    phase.isTerminal -> {
                        if (command.parkTerminalDelivery) {
                            storage.sessionInputs.parkSessionInputs(
                                command.sessionId,
                                command.reason,
                                clock.now().toEpochMilli(),
                            )
                        }
                        TurnCancellationReceipt.AlreadyTerminal(phase)
                    }

                    phase == TurnState.NEEDS_REVIEW -> {
                        TurnCancellationReceipt.ReviewRequired
                    }

                    command.hasLiveDriver -> {
                        storage.sessionInputs.parkSessionInputs(
                            command.sessionId,
                            command.reason,
                            clock.now().toEpochMilli(),
                        )
                        if (phase !=
                            TurnState.CANCELLING
                        ) {
                            storage.turns.updateState(turn, TurnState.CANCELLING, turn.stepCount, null, null)
                        }
                        TurnCancellationReceipt.SignalLive
                    }

                    else -> {
                        error("non-terminal Turn has no live driver and is not parked: $phase")
                    }
                }
        }
        stoppedFrom?.let { phase ->
            runObservationSink.observe(
                RunLogScope(command.sessionId, command.turnId),
                "turn.stop_requested",
                buildJsonObject {
                    put("source", command.source.name)
                    put("phase", phase.name)
                },
            )
        }
        return decision
    }

    private fun transportStopIsStale(
        command: CancelTurnCommand,
        phase: TurnState,
    ): Boolean {
        if (!command.source.isForegroundServiceFailure) return false
        val facts = storage.turns.backgroundMetadata(listOf(command.turnId)).single()
        return facts.runId == null &&
            !DataSyncForegroundController.usesDataSync(phase, facts.awaitingApproval, facts.executingTool)
    }

    private fun recordUserStop(
        turn: com.hilex.core.storage.entity.TurnEntity,
        phase: TurnState,
        reason: String,
        ownsDelivery: Boolean,
    ) {
        if (reason != "USER_STOP") return
        if (!phase.isTerminal || ownsDelivery) storage.sessionInputs.revokeSkillActivations(turn.id)
        if (phase == TurnState.NEEDS_REVIEW || phase == TurnState.INTERRUPTED) {
            storage.turns.updateState(turn, phase, turn.stepCount, turn.endedAt, reason)
            storage.sessionInputs.parkSessionInputs(turn.sessionId, reason, clock.now().toEpochMilli())
        } else if (!phase.isTerminal) {
            storage.turns.requestPause(turn.id, clock.now().toEpochMilli())
        }
    }
}
