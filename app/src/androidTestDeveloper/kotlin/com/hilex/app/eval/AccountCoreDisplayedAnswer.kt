package com.hilex.app.eval

import com.hilex.app.AppContainer
import com.hilex.feature.conversation.presentation.MessagePresentation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeoutOrNull

/** Read only the settled turn's final text after its ID appears as an answer in the UI projection. */
internal suspend fun AppContainer.accountCoreDisplayedAnswer(
    session: String,
    turnId: String,
): String {
    val messageId =
        storage.messages
            .listBySession(session)
            .lastOrNull { it.turnId == turnId && it.role == "ASSISTANT" && it.kind == "TEXT" }
            ?.id ?: return ""
    return withTimeoutOrNull(10_000) {
        chatService.screen
            .mapNotNull { screen ->
                if (screen.openSessionId != session) return@mapNotNull null
                screen.messages
                    .lastOrNull {
                        it.id == messageId && it.turnId == turnId && it.role == "assistant" &&
                            it.presentation == MessagePresentation.NORMAL
                    }?.content
            }.first()
    }.orEmpty()
}
