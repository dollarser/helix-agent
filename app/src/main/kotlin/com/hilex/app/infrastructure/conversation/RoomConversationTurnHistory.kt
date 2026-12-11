package com.hilex.app.infrastructure.conversation

import com.hilex.app.chat.BudgetContinuation
import com.hilex.app.chat.RetryMessageSource
import com.hilex.app.infrastructure.agent.recoveryInspectionPromptIds
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.TurnEntity
import com.hilex.feature.conversation.application.ConversationHistoryFocus
import com.hilex.feature.conversation.application.ConversationRetrySource
import com.hilex.feature.conversation.application.ConversationSteeringTarget
import com.hilex.feature.conversation.application.ConversationTurnHistory
import com.hilex.feature.conversation.application.ConversationTurnStatus
import com.hilex.feature.conversation.application.MessageRevisionAvailability

/** Every multi-table decision is made from one Room snapshot. Runtime admission rechecks mutations. */
@Suppress("TooManyFunctions") // One history port keeps cross-table decisions within owning Room snapshots.
internal class RoomConversationTurnHistory(
    private val storage: HelixStorage,
) : ConversationTurnHistory {
    override fun turn(
        turnId: String,
        runningModelCallId: String?,
    ): ConversationTurnStatus? {
        if (runningModelCallId == null) return storage.turns.find(turnId)?.status()
        var result: ConversationTurnStatus? = null
        storage.withTransaction {
            val call = storage.modelCalls.find(runningModelCallId) ?: return@withTransaction
            if (call.turnId == turnId && call.state == "RUNNING") result = storage.turns.find(turnId)?.status()
        }
        return result
    }

    override fun visibleObservationTarget(turnId: String): ConversationTurnStatus? {
        var result: ConversationTurnStatus? = null
        storage.withTransaction {
            val turn = storage.turns.find(turnId) ?: return@withTransaction
            if (storage.turns.latestVisible(turn.sessionId)?.id == turnId) result = turn.status()
        }
        return result
    }

    override fun latest(sessionId: String): ConversationTurnStatus? =
        storage.turns
            .listBySession(sessionId)
            .lastOrNull()
            ?.status()

    override fun latestVisible(sessionId: String): ConversationTurnStatus? =
        storage.turns.latestVisible(sessionId)?.status()

    override fun recoveryTurnIds(): List<String> = storage.turns.latestForUnarchivedSessions().map { it.id }

    override fun revisionAvailability(
        sessionId: String,
        messageId: String,
        expectedVersion: String?,
    ): MessageRevisionAvailability {
        var result = MessageRevisionAvailability.TARGET_CHANGED
        storage.withTransaction {
            storage.messages.revisionTarget(sessionId, messageId, expectedVersion) ?: return@withTransaction
            result =
                if (storage.turns.admissionBlockers(sessionId).isNotEmpty() ||
                    storage.sessionInputs.listPending(sessionId).isNotEmpty()
                ) {
                    MessageRevisionAvailability.BUSY
                } else {
                    MessageRevisionAvailability.READY
                }
        }
        return result
    }

    override fun retrySource(
        sessionId: String,
        targetTurnId: String,
    ): ConversationRetrySource? {
        var result: ConversationRetrySource? = null
        storage.withTransaction {
            val target = storage.turns.find(targetTurnId) ?: return@withTransaction
            if (target.sessionId != sessionId) return@withTransaction
            val continuation = BudgetContinuation.eligible(storage, target)
            if (BudgetContinuation.blocksRetry(storage, target, continuation)) return@withTransaction
            result = inputTurn(sessionId, targetTurnId)?.let { ConversationRetrySource(it, continuation) }
        }
        return result
    }

    override fun regenerateSource(
        sessionId: String,
        assistantMessageId: String,
    ): String? {
        var result: String? = null
        storage.withTransaction {
            val assistant = storage.messages.find(assistantMessageId) ?: return@withTransaction
            if (assistant.sessionId != sessionId || assistant.role != "ASSISTANT" ||
                assistant.supersededBy != null
            ) {
                return@withTransaction
            }
            result = assistant.turnId?.let { inputTurn(sessionId, it) }
        }
        return result
    }

    private fun inputTurn(
        sessionId: String,
        targetTurnId: String,
    ): String? {
        val inputs = storage.messages.listBySession(sessionId).filter { it.role == "USER" }
        val prompts = storage.recoveryInspectionPromptIds(inputs)
        return RetryMessageSource.resolve(
            targetTurnId,
            storage.turns.listBySession(sessionId).map { it.id },
            inputs.filterNot { it.id in prompts }.mapNotNull { it.turnId }.toSet(),
        )
    }

    override fun locate(
        sessionId: String,
        query: String,
        before: Long?,
        after: Long?,
    ): ConversationHistoryFocus? {
        var focus: ConversationHistoryFocus? = null
        storage.withTransaction {
            val match = storage.sessionSearch.locateMessage(sessionId, query, before, after) ?: return@withTransaction
            val following = storage.messages.pageAfter(sessionId, match.sequence, 50)
            focus =
                ConversationHistoryFocus(
                    match.id,
                    if (following.size <
                        50
                    ) {
                        Long.MAX_VALUE
                    } else {
                        following.last().sequence
                    },
                )
        }
        return focus
    }

    override fun steeringTarget(turnId: String): ConversationSteeringTarget? {
        var result: ConversationSteeringTarget? = null
        storage.withTransaction {
            val turn = storage.turns.find(turnId) ?: return@withTransaction
            result =
                ConversationSteeringTarget(
                    TurnState.valueOf(turn.state),
                    storage.modelCalls
                        .listByTurn(turnId)
                        .firstOrNull()
                        ?.providerSnapshot,
                )
        }
        return result
    }

    private fun TurnEntity.status() = ConversationTurnStatus(id, sessionId, TurnState.valueOf(state), stepCount)
}
