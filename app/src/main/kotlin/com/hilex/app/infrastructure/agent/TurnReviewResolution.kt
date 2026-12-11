package com.hilex.app.infrastructure.agent

import com.hilex.app.diagnostics.runObservationSink
import com.hilex.core.agent.turn.ReviewResolutionCommand
import com.hilex.core.agent.turn.TurnReviewResolutionResult
import com.hilex.core.model.Clock
import com.hilex.core.model.RunLogScope
import com.hilex.core.model.ToolCallState
import com.hilex.core.model.ToolEffectReviewDecision
import com.hilex.core.model.TurnState
import com.hilex.core.model.observe
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.TurnEntity
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Engine-owned immutable effect-review settlement. Review resolves facts; it never revives an old Turn. */
internal class TurnReviewResolution(
    private val storage: HelixStorage,
    private val clock: Clock,
) {
    private val receipts = ReviewResolutionReceipt()
    private val batches = ReviewBatchReconciler(storage, clock)
    private val goals = ReviewGoalRunSettlement(storage, clock)

    suspend fun resolve(command: ReviewResolutionCommand): TurnReviewResolutionResult {
        validateCommand(command)
        val fingerprint = receipts.fingerprint(command)
        val before = storage.turns.resolve(command.turnId)
        val receiptBefore = storage.turnReviewReceipts.find(command.turnId)
        receipts.replay(receiptBefore, before, command, fingerprint)?.let { return it }
        requireReviewable(before, command.expectedTurnState)
        val batch =
            if (storage.goalTurnBindings.byTurn(before.id) != null || AutomaticRecoveryPolicy.isInspection(before)) {
                batches.capture(before)
            } else {
                null
            }
        var committed: TurnReviewResolutionResult? = null
        var resolvedUnknown: Boolean? = null
        storage.withTransaction {
            committed = resolveTransaction(command, fingerprint, batch) { resolvedUnknown = it }
        }
        resolvedUnknown?.let { unknown ->
            runObservationSink.observe(
                RunLogScope(before.sessionId, before.id),
                "turn.review_resolved",
                buildJsonObject { put("acknowledgedUnknown", unknown) },
            )
        }
        return requireNotNull(committed)
    }

    private fun resolveTransaction(
        command: ReviewResolutionCommand,
        fingerprint: String,
        batch: ReviewParkedBatch?,
        resolved: (Boolean) -> Unit,
    ): TurnReviewResolutionResult {
        val turn = storage.turns.resolve(command.turnId)
        val receipt = storage.turnReviewReceipts.find(command.turnId)
        receipts.replay(receipt, turn, command, fingerprint)?.let { return it }
        requireReviewable(turn, command.expectedTurnState)
        batch?.let { batches.revalidate(it, turn) }
        // The UI reviews original execution identities across the entire Turn. Later observation
        // batches and model-visible results neither create nor discharge an effect review.
        val uncertainIds =
            if (batch == null) {
                storage.toolCalls
                    .listByTurn(turn.id)
                    .filter { ToolCallState.valueOf(it.state).isParked }
                    .map { it.id }
            } else {
                batch.calls.filter { it.state.isParked }.map { it.entity.id }
            }.toSet()
        require(uncertainIds.isNotEmpty()) { "REVIEW_NOT_REQUIRED: no uncertain calls" }
        batches.applySubmissions(command, uncertainIds)
        val acknowledgedUnknown = ToolEffectReviewDecision.ACKNOWLEDGED_UNKNOWN in batches.decisions(uncertainIds)

        storage.turnReviewReceipts.claim(
            turn.id,
            command.clientActionId,
            fingerprint,
        )
        val closed = closeOldAttempt(turn, acknowledgedUnknown)
        goals.closeForContinuation(closed, acknowledgedUnknown)
        resolved(acknowledgedUnknown)
        return TurnReviewResolutionResult.Resolved(closed.id)
    }

    private fun closeOldAttempt(
        turn: TurnEntity,
        acknowledgedUnknown: Boolean,
    ): TurnEntity =
        if (turn.state == TurnState.NEEDS_REVIEW.name) {
            storage.turns.updateState(
                turn,
                TurnState.INTERRUPTED,
                turn.stepCount,
                clock.now().toEpochMilli().coerceAtLeast(turn.startedAt),
                if (acknowledgedUnknown) ACKNOWLEDGED_UNKNOWN_REASON else REVIEW_RESOLVED_REASON,
            )
        } else {
            turn
        }

    private fun requireReviewable(
        turn: TurnEntity,
        expected: TurnState?,
    ) {
        require(turn.state in ReviewResolutionConstants.parkedTurnStates) {
            "STALE_TURN_STATE: expected reviewable turn, was ${turn.state}"
        }
        expected?.let {
            require(turn.state == it.name) { "STALE_TURN_STATE: expected $it, was ${turn.state}" }
        }
    }

    private fun validateCommand(command: ReviewResolutionCommand) {
        require(command.turnId.isNotBlank()) { "turnId must not be blank" }
        require(command.clientActionId.isNotBlank()) { "clientActionId must not be blank" }
        require(
            command.submissions
                .map { it.toolCallId }
                .distinct()
                .size == command.submissions.size,
        ) {
            "duplicate review submission"
        }
    }

    private companion object {
        const val REVIEW_RESOLVED_REASON = "EFFECT_REVIEW_RESOLVED"
        const val ACKNOWLEDGED_UNKNOWN_REASON = "EFFECT_STATE_ACKNOWLEDGED_UNKNOWN"
    }
}
