package com.hilex.app.infrastructure.conversation

import com.helix.core.storage.entity.MessageEntity
import com.helix.feature.conversation.presentation.MessagePresentationFact
import com.helix.feature.conversation.presentation.PresentationMessageKind
import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.chat.UserQuestionService

/** Interpret durable protocol rows once; presentation receives no Room entity or content handle. */
internal fun messagePresentationFact(row: MessageEntity): MessagePresentationFact =
    MessagePresentationFact(
        row.id,
        row.turnId,
        row.sequence,
        row.role,
        when (row.kind) {
            ChatHistoryBuilder.KIND_TEXT -> {
                PresentationMessageKind.TEXT
            }

            ChatHistoryBuilder.KIND_TOOL_PROGRESS, ChatHistoryBuilder.REVIEW_NOTE -> {
                PresentationMessageKind.TOOL_PROGRESS
            }

            ChatHistoryBuilder.KIND_TOOL_CALLS -> {
                PresentationMessageKind.TOOL_CALLS
            }

            UserQuestionService.KIND -> {
                PresentationMessageKind.USER_QUESTION
            }

            else -> {
                PresentationMessageKind.OTHER
            }
        },
        row.supersededBy != null,
    )
