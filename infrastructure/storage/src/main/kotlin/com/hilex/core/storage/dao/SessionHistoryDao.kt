package com.hilex.core.storage.dao

import androidx.room.Dao
import androidx.room.Query
import com.hilex.core.storage.entity.MessageEntity
import com.hilex.core.storage.entity.MessageReferenceSnapshotEntity
import com.hilex.core.storage.entity.SessionEntity

/** Queries for the caller's effective conversation, never a global transcript inventory. */
@Dao
interface SessionHistoryDao {
    @Query("SELECT * FROM sessions WHERE id = :sessionId")
    fun sourceSession(sessionId: String): SessionEntity?

    @Query(
        "SELECT s.* FROM sessions s JOIN turns t ON t.sessionId = s.id " +
            "JOIN tool_calls c ON c.turnId = t.id WHERE s.id = :sessionId AND t.id = :turnId " +
            "AND c.id = :callId AND c.name = :toolName AND c.state = 'RUNNING' " +
            "AND t.state = 'RUNNING_TOOL'",
    )
    fun caller(
        sessionId: String,
        turnId: String,
        callId: String,
        toolName: String,
    ): SessionEntity?

    @Query(
        "SELECT m.* FROM messages m WHERE sessionId = :sessionId AND supersededBy IS NULL " +
            "AND kind = 'TEXT' AND role IN ('USER','ASSISTANT') AND sequence < :beforeSequence AND NOT " +
            INITIAL_INSPECTION_INPUT + " " +
            "ORDER BY sequence DESC LIMIT :limit",
    )
    fun page(
        sessionId: String,
        beforeSequence: Long,
        limit: Int,
    ): List<MessageEntity>

    @Query(
        "SELECT m.* FROM messages m WHERE sessionId = :sessionId AND id = :messageId " +
            "AND supersededBy IS NULL AND kind = 'TEXT' AND role IN ('USER','ASSISTANT') AND NOT " +
            INITIAL_INSPECTION_INPUT,
    )
    fun message(
        sessionId: String,
        messageId: String,
    ): MessageEntity?

    @Query("SELECT * FROM message_reference_snapshots WHERE messageId = :messageId ORDER BY ordinal")
    fun references(messageId: String): List<MessageReferenceSnapshotEntity>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM session_inputs i JOIN messages m ON m.id = i.messageId " +
            "WHERE i.sessionId = :sessionId AND i.state = 'APPENDED' AND m.sessionId = :sessionId " +
            "AND m.role = 'USER' AND m.supersededBy IS NULL AND i.knowledgeReferencesJson != '[]')",
    )
    fun hasKnowledgeReferences(sessionId: String): Boolean

    @Query(
        "SELECT EXISTS(SELECT 1 FROM message_reference_snapshots r JOIN messages m ON m.id = r.messageId " +
            "WHERE m.sessionId = :sessionId AND m.role = 'USER' AND m.supersededBy IS NULL)",
    )
    fun hasConversationReferences(sessionId: String): Boolean
}
