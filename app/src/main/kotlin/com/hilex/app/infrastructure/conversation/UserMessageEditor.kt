package com.hilex.app.infrastructure.conversation

import com.hilex.core.storage.HelixStorage
import com.hilex.feature.conversation.application.ConversationMessageEditor
import com.hilex.feature.conversation.application.MessageEditSnapshot
import com.hilex.feature.conversation.application.attachment.AttachmentContext

private const val MAX_EDIT_BYTES = 8 * 1024 * 1024

internal class UserMessageEditor(
    private val storage: HelixStorage,
) : ConversationMessageEditor {
    override fun load(
        sessionId: String,
        messageId: String,
    ): MessageEditSnapshot {
        var result: MessageEditSnapshot? = null
        storage.withTransaction { result = loadSnapshot(sessionId, messageId) }
        return requireNotNull(result)
    }

    private fun loadSnapshot(
        sessionId: String,
        messageId: String,
    ): MessageEditSnapshot {
        val row = requireNotNull(storage.messages.revisionTarget(sessionId, messageId))
        val body =
            row.contentRef
                ?.let {
                    requireNotNull(storage.messages.readContentBounded(row, MAX_EDIT_BYTES))
                }.orEmpty()
        val count = storage.messageAttachments.listByMessage(messageId).size
        val input = storage.sessionInputs.forMessage(messageId)
        val references = input?.knowledgeReferences.orEmpty()
        val prefix =
            com.hilex.core.model.input.KnowledgeReferences.authoredPrefix(
                AttachmentContext.authoredPrefix(body, count),
                references,
                input?.inputId.orEmpty(),
            )
        val hasBoundMaterials =
            count > 0 || references.isNotEmpty() || !input?.skillActivations.isNullOrEmpty() ||
                storage.messageReferenceSnapshots.forMessage(messageId).isNotEmpty()
        return MessageEditSnapshot(
            storage.messages.contentVersion(row),
            prefix,
            hasBoundMaterials,
        )
    }
}
