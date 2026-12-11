package com.hilex.app.infrastructure.agent

import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.agent.GoalRunSettlement
import com.hilex.core.agent.AgentTurnStore
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.agent.StoredTurnCommitState
import com.hilex.core.agent.TerminalCommitCommand
import com.hilex.core.agent.TerminalCommitResult
import com.hilex.core.agent.TurnCommitDecision
import com.hilex.core.agent.TurnCommitExpectation
import com.hilex.core.agent.TurnCommitPolicy
import com.hilex.core.agent.TurnTerminalCheckpoint
import com.hilex.core.agent.requireOutcome
import com.hilex.core.model.Clock
import com.hilex.core.model.ModelRole
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.MessageEntity
import com.hilex.core.storage.entity.TurnEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Engine-owned Room adapter. Core sees one command and no database/entity/transaction callbacks. */
internal class TurnSettlement(
    private val storage: HelixStorage,
    private val clock: Clock,
    private val idGenerator: () -> String,
) : AgentTurnStore {
    // The Engine invokes this on its IO scope. No suspension is inserted inside the bounded local
    // commit: even a cancelled live driver must durably finish its cancellation/uncertainty facts.
    override suspend fun commitTerminal(command: TerminalCommitCommand): TerminalCommitResult = commitBlocking(command)

    private fun commitBlocking(command: TerminalCommitCommand): TerminalCommitResult {
        var result: TerminalCommitResult? = null
        storage.withTransaction { result = commitInTransaction(command) }
        return requireNotNull(result)
    }

    /** Parent transaction owns Steer-vs-final-answer linearization; never start a separate commit. */
    fun settleInTransaction(
        checkpoint: TurnTerminalCheckpoint,
        outcome: ModelStreamTerminal,
    ): ModelStreamTerminal = commitInTransaction(TerminalCommitCommand(checkpoint, outcome)).requireOutcome()

    private fun commitInTransaction(command: TerminalCommitCommand): TerminalCommitResult {
        val checkpoint = command.checkpoint
        val durable = storage.turns.find(checkpoint.turnId)
        val model = storage.modelCalls.find(checkpoint.modelCallId)
        val actual =
            durable?.let {
                StoredTurnCommitState(
                    sessionId = it.sessionId,
                    turnId = it.id,
                    phase = TurnState.valueOf(it.state),
                    modelStep = it.stepCount,
                    modelCallTurnId = model?.turnId,
                    modelCallState = model?.state,
                    errorCode = it.errorCode,
                    hasOtherRunningModelCall = storage.modelCalls.hasOtherRunning(it.id, checkpoint.modelCallId),
                    modelCallId = model?.id,
                )
            }
        val expected =
            TurnCommitExpectation(
                checkpoint.sessionId,
                checkpoint.turnId,
                checkpoint.phase,
                checkpoint.modelCallId,
                checkpoint.modelStep,
                checkpoint.modelCallClosed,
            )
        return when (val decision = TurnCommitPolicy.terminal(expected, actual)) {
            TurnCommitDecision.Apply -> {
                TerminalCommitResult.Applied(persist(command, requireNotNull(durable), model?.failureFacts))
            }

            is TurnCommitDecision.AlreadyApplied -> {
                TerminalCommitResult.AlreadyApplied(ModelStreamTerminal(decision.phase, decision.errorCode))
            }

            is TurnCommitDecision.Conflict -> {
                TerminalCommitResult.Conflict(decision.reason)
            }

            is TurnCommitDecision.Unavailable -> {
                TerminalCommitResult.Unavailable(decision.reason)
            }
        }
    }

    private fun persist(
        command: TerminalCommitCommand,
        durable: TurnEntity,
        failureFacts: String?,
    ): ModelStreamTerminal {
        val checkpoint = command.checkpoint
        var turn = durable
        val modelOutcome = TurnCommitPolicy.outcome(command.outcome, TurnState.valueOf(turn.state))
        appendAssistantResponse(checkpoint, modelOutcome.state, failureFacts)
        if (modelOutcome.state == TurnState.CANCELLED && turn.state != TurnState.CANCELLING.name) {
            turn = storage.turns.updateState(turn, TurnState.CANCELLING, checkpoint.modelStep, null, null)
        }
        val needsReview = needsEffectReview(turn)
        val settled =
            if (needsReview) {
                modelOutcome.copy(
                    state = TurnState.INTERRUPTED,
                    errorCode = modelOutcome.errorCode ?: "TURN_NEEDS_REVIEW",
                )
            } else {
                modelOutcome
            }
        storage.turns.updateState(
            turn,
            settled.state,
            checkpoint.modelStep,
            clock.now().toEpochMilli().coerceAtLeast(turn.startedAt),
            settled.errorCode,
        )
        persistModelOutcome(checkpoint, modelOutcome)
        if (needsReview && modelOutcome.state == TurnState.COMPLETED) {
            AutomaticRecoverySettlement(storage, clock).finish(turn.id, "RECOVERY_HOST_FINISHED", false)
        }
        GoalRunSettlement(storage, clock).settle(checkpoint.turnId)
        return settled
    }

    private fun needsEffectReview(turn: TurnEntity): Boolean =
        storage.toolCallReviews.hasUnresolvedEffects(turn.id) &&
            storage.goalTurnBindings.byTurn(turn.id) == null && !AutomaticRecoveryPolicy.isInspection(turn)

    private fun appendAssistantResponse(
        checkpoint: TurnTerminalCheckpoint,
        state: TurnState,
        failureFacts: String?,
    ) {
        if (!checkpoint.modelCallClosed && !checkpoint.summaryStream && checkpoint.assistantText.isNotBlank()) {
            storage.messages.append(
                idGenerator(),
                checkpoint.sessionId,
                checkpoint.turnId,
                ModelRole.ASSISTANT.name,
                terminalResponseKind(storage.messages.byTurn(checkpoint.turnId), state, failureFacts),
                checkpoint.assistantText,
            )
        }
    }

    private fun persistModelOutcome(
        checkpoint: TurnTerminalCheckpoint,
        modelOutcome: ModelStreamTerminal,
    ) {
        modelOutcome.reviewFailure?.let { failure ->
            storage.messages.append(
                idGenerator(),
                checkpoint.sessionId,
                checkpoint.turnId,
                ModelRole.ASSISTANT.name,
                ChatHistoryBuilder.REVIEW_NOTE,
                failure,
            )
        }
        if (!checkpoint.modelCallClosed) {
            val reviewFailed = modelOutcome.reviewFailure != null && modelOutcome.state == TurnState.COMPLETED
            storage.modelCalls.update(
                storage.modelCalls.resolve(checkpoint.modelCallId),
                if (reviewFailed) "FAILED" else callState(modelOutcome.state),
                checkpoint.usageJson,
                null,
            )
        }
    }

    companion object {
        private fun callState(turn: TurnState): String =
            when (turn) {
                TurnState.COMPLETED -> "COMPLETED"
                TurnState.CANCELLED -> "CANCELLED"
                else -> "FAILED"
            }
    }
}

internal fun terminalResponseKind(
    rows: List<MessageEntity>,
    state: TurnState,
    failureFacts: String?,
): String {
    if (state == TurnState.FAILED && failureFacts != null) {
        val facts = Json.parseToJsonElement(failureFacts).jsonObject
        if (facts["streamCompleted"] == JsonPrimitive(false)) {
            return ChatHistoryBuilder.KIND_TOOL_PROGRESS
        }
    }
    return assistantResponseKind(rows)
}

/** A learning decision is recorded separately so the user's original answer remains the final TEXT reply. */
internal fun assistantResponseKind(rows: List<MessageEntity>): String =
    if (activeResponseReview(rows) == null) ChatHistoryBuilder.KIND_TEXT else ChatHistoryBuilder.REVIEW_NOTE

internal fun activeResponseReview(rows: List<MessageEntity>) =
    rows
        .lastOrNull {
            it.role == ModelRole.USER.name ||
                (it.role == ModelRole.SYSTEM.name && it.kind.startsWith(ChatHistoryBuilder.REVIEW_PREFIX))
        }?.takeIf { it.role == ModelRole.SYSTEM.name }
