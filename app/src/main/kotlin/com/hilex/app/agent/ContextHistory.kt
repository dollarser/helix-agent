package com.hilex.app.agent

import com.hilex.core.agent.ContextCapacityException
import com.hilex.core.agent.ContextCheckpoint
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.content.ContentRef
import com.hilex.core.storage.entity.MessageEntity

/** Page metadata, then check retained body sizes before reading any body. */
internal object ContextHistory {
    const val MAX_BODY_BYTES = com.hilex.core.agent.ContextSourceSnapshot.MAX_BODY_BYTES
    private const val MAX_RETAINED_ROWS = com.hilex.core.agent.ContextSourceSnapshot.MAX_ROWS
    private const val PAGE_SIZE = 256

    data class Snapshot(
        val rows: List<MessageEntity>,
        val checkpoint: ContextCheckpoint?,
        val contents: Map<String, String?>,
    )

    fun checkpoint(
        storage: HelixStorage,
        sessionId: String,
    ): ContextCheckpoint? =
        ContextCompaction.checkpoint(
            storage,
            listOfNotNull(storage.messages.latestOfKind(sessionId, ContextCompaction.KIND)),
        )

    fun load(
        storage: HelixStorage,
        sessionId: String,
    ): Snapshot = loadPageRange(storage, sessionId, checkpoint(storage, sessionId), -1L)

    fun loadAfter(
        storage: HelixStorage,
        sessionId: String,
        messageId: String,
    ): Snapshot? {
        val checkpoint = checkpoint(storage, sessionId)
        val boundary = storage.messages.find(messageId) ?: return null
        val valid = boundary.sessionId == sessionId && boundary.supersededBy == null && !displayCopy(boundary)
        return if (valid && ContextCompaction.retained(listOf(boundary), checkpoint).isNotEmpty()) {
            loadPageRange(storage, sessionId, checkpoint, boundary.sequence)
        } else {
            null
        }
    }

    private fun displayCopy(row: MessageEntity): Boolean =
        row.kind == ChatHistoryBuilder.KIND_TOOL_PROGRESS && row.role == "ASSISTANT"

    private fun loadPageRange(
        storage: HelixStorage,
        sessionId: String,
        checkpoint: ContextCheckpoint?,
        afterSequence: Long,
    ): Snapshot {
        val retained = mutableListOf<MessageEntity>()
        val contents = linkedMapOf<String, String?>()
        var after = afterSequence
        var bytes = 0L
        while (true) {
            val page = storage.messages.pageAfter(sessionId, after, PAGE_SIZE)
            if (page.isEmpty()) break
            for (row in ContextCompaction.retained(page, checkpoint)) {
                // Display copies have no independent model content or budget; the tool
                // step owns the same response text and is materialized atomically.
                if (displayCopy(row)) continue
                val size = row.contentRef?.let { ContentRef.parse(it).size } ?: 0
                if (size > MAX_BODY_BYTES - bytes || retained.size >= MAX_RETAINED_ROWS) {
                    throw ContextCapacityException("CONTEXT_MATERIALIZATION_LIMIT")
                }
                val content = ContextHistoryContent.read(storage, row)
                val materializedBytes =
                    com.hilex.core.agent.TokenEstimator
                        .utf8Bytes(content.orEmpty())
                if (materializedBytes > MAX_BODY_BYTES - bytes) {
                    throw ContextCapacityException("CONTEXT_MATERIALIZATION_LIMIT")
                }
                bytes += materializedBytes
                contents[row.id] = content
                retained.add(row)
            }
            after = page.last().sequence
        }
        return Snapshot(retained.toList(), checkpoint, contents.toMap())
    }

    fun read(
        storage: HelixStorage,
        row: MessageEntity,
    ): String? = storage.messages.readContentBounded(row, MAX_BODY_BYTES)
}
