package com.hilex.app.infrastructure.conversation

import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.chat.UserQuestionService
import com.hilex.core.storage.entity.MessageEntity
import com.hilex.feature.conversation.presentation.MessagePresentationFact
import com.hilex.feature.conversation.presentation.PresentationMessageKind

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
