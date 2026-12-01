package com.helix.app.chat

import com.helix.app.agent.ChatHistoryBuilder
import com.helix.app.agent.ContextCompaction
import com.helix.app.agent.ContextHistory
import com.helix.core.agent.ContextCheckpoint
import com.helix.core.model.ModelRole
import com.helix.core.storage.HelixStorage
import com.helix.core.storage.content.ContentRef
import com.helix.core.storage.entity.MessageEntity
import com.helix.feature.conversation.application.ForkPrefixException

/** A fork contains a protocol-complete prefix, not an execution snapshot. */
internal data class SessionForkPlan(
    val rows: List<MessageEntity>,
    val checkpoint: ContextCheckpoint?,
    val checkpointId: String?,
    val boundaryId: String,
) {
    companion object {
        const val KIND = "SESSION_FORK"
        const val MAX_ROWS = 8192

        fun prepare(
            storage: HelixStorage,
            sessionId: String,
            messageId: String,
            checkActive: () -> Unit,
        ): SessionForkPlan {
            val target = storage.messages.find(messageId) ?: throw ForkPrefixException()
            requireForkPrefix(
                target.sessionId == sessionId && target.kind != KIND && target.supersededBy == null,
            )
            val rows = prefix(storage, sessionId, target.sequence, checkActive)
            val checkpointRow = rows.lastOrNull { it.kind == ContextCompaction.KIND }
            val checkpoint =
                checkpointRow?.let { row ->
                    val content = ContextHistory.read(storage, row)
                    decodeForkCheckpoint(content, row.sequence)
                }
            val active = ContextCompaction.retained(rows, checkpoint).filter { it.kind != KIND }
            val boundary = completeBoundary(active, checkActive) { ContextHistory.read(storage, it) }
            val copied = rows.filter { it.sequence <= boundary && it.kind != KIND }
            requireForkPrefix(checkpointRow == null || checkpointRow.sequence <= boundary)
            return SessionForkPlan(copied, checkpoint, checkpointRow?.id, copied.last().id)
        }

        private fun decodeForkCheckpoint(
            content: String?,
            sequence: Long,
        ): ContextCheckpoint =
            try {
                ContextCompaction.decodeCheckpoint(content, sequence)
            } catch (invalid: IllegalArgumentException) {
                throw ForkPrefixException(invalid)
            } catch (invalid: IllegalStateException) {
                throw ForkPrefixException(invalid)
            }

        private fun prefix(
            storage: HelixStorage,
            sessionId: String,
            through: Long,
            checkActive: () -> Unit,
        ): List<MessageEntity> {
            val rows = mutableListOf<MessageEntity>()
            var after = -1L
            while (after < through) {
                checkActive()
                val page = storage.messages.pageAfter(sessionId, after, 256).takeWhile { it.sequence <= through }
                requireForkPrefix(page.isNotEmpty())
                requireForkPrefix(rows.size + page.size <= MAX_ROWS)
                rows.addAll(page)
                after = page.last().sequence
            }
            return rows
        }

        fun completeBoundary(
            rows: List<MessageEntity>,
            checkActive: () -> Unit,
            read: (MessageEntity) -> String?,
        ): Long {
            val pending = mutableSetOf<String>()
            var boundary = -1L
            var bytes = 0L
            for (row in rows) {
                checkActive()
                val size = row.contentRef?.let { ContentRef.parse(it).size } ?: 0
                requireForkPrefix(size <= ContextHistory.MAX_BODY_BYTES - bytes)
                bytes += size
                val persisted =
                    ChatHistoryBuilder.PersistedRow(
                        null,
                        row.role,
                        row.kind,
                        read(row),
                    )
                val mapped =
                    try {
                        ChatHistoryBuilder.toModelMessagesStrict(listOf(persisted)).singleOrNull()
                    } catch (invalid: IllegalArgumentException) {
                        throw ForkPrefixException(invalid)
                    }
                if (row.kind in setOf(ChatHistoryBuilder.KIND_TOOL_CALLS, ChatHistoryBuilder.KIND_TOOL_RESULT)) {
                    requireForkPrefix(mapped != null)
                }
                if (mapped != null) {
                    if (mapped.role == ModelRole.TOOL) {
                        requireForkPrefix(pending.remove(mapped.toolCallId?.value))
                    } else {
                        requireForkPrefix(pending.isEmpty())
                        val callIds = mapped.toolCalls.map { it.id.value }
                        requireForkPrefix(callIds.distinct().size == callIds.size)
                        pending.addAll(mapped.toolCalls.map { it.id.value })
                    }
                }
                if (pending.isEmpty()) boundary = row.sequence
            }
            requireForkPrefix(boundary >= 0)
            return boundary
        }
    }
}

private fun requireForkPrefix(complete: Boolean) {
    if (!complete) throw ForkPrefixException()
}
