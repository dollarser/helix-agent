package com.hilex.feature.conversation.application

import com.hilex.core.model.input.KnowledgeReference

/** Explicit user library operations; neither validation nor saving a reply grants tool authority. */
interface ConversationKnowledge {
    suspend fun valid(items: List<KnowledgeReference>): Boolean

    suspend fun saveReply(
        sessionId: String,
        messageId: String,
        asKnowledge: Boolean = false,
    ): Boolean
}
