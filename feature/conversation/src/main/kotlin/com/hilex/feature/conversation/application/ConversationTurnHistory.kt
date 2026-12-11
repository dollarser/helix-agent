package com.hilex.feature.conversation.application

import com.hilex.core.model.TurnState

/** Small use-case facts, not persisted rows or a second execution owner. */
data class ConversationTurnStatus(
    val id: String,
    val sessionId: String,
    val state: TurnState,
    val modelStep: Int,
)

data class ConversationRetrySource(
    val inputTurnId: String,
    val continueResults: Boolean,
)

data class ConversationHistoryFocus(
    val messageId: String,
    val through: Long,
)

/** A verified read-only location in the conversation timeline, not an execution request. */
data class ConversationTurnLocation(
    val sessionId: String,
    val turnId: String,
    val messageId: String,
    val through: Long,
)

data class ConversationSteeringTarget(
    val state: TurnState,
    val providerSnapshot: String?,
)

enum class MessageRevisionAvailability { READY, TARGET_CHANGED, BUSY }

interface ConversationTurnHistory {
    fun turn(
        turnId: String,
        runningModelCallId: String? = null,
    ): ConversationTurnStatus?

    fun visibleObservationTarget(turnId: String): ConversationTurnStatus?

    fun latest(sessionId: String): ConversationTurnStatus?

    fun latestVisible(sessionId: String): ConversationTurnStatus?

    fun recoveryTurnIds(): List<String>

    fun revisionAvailability(
        sessionId: String,
        messageId: String,
        expectedVersion: String? = null,
    ): MessageRevisionAvailability

    fun retrySource(
        sessionId: String,
        targetTurnId: String,
    ): ConversationRetrySource?

    fun regenerateSource(
        sessionId: String,
        assistantMessageId: String,
    ): String?

    fun locate(
        sessionId: String,
        query: String,
        before: Long?,
        after: Long?,
    ): ConversationHistoryFocus?

    fun steeringTarget(turnId: String): ConversationSteeringTarget?
}
