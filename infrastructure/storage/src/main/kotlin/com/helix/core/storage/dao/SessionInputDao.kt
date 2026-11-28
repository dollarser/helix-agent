package com.helix.core.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.helix.core.storage.entity.SessionInputAttachmentEntity
import com.helix.core.storage.entity.SessionInputEntity

/** Repository owns the transaction covering reads, bounds, revisions and writes. */
@Dao
@Suppress("TooManyFunctions") // Room requires explicit bounded reads and writes for both related tables.
interface SessionInputDao {
    @Query("SELECT * FROM session_delegation_receipts WHERE sourceSessionId = :source AND requestKey = :key")
    fun delegationReceipt(
        source: String,
        key: String,
    ): com.helix.core.storage.entity.SessionDelegationReceiptEntity?

    @Insert
    fun insertDelegationReceipt(receipt: com.helix.core.storage.entity.SessionDelegationReceiptEntity)

    @Query(
        "SELECT EXISTS(SELECT 1 FROM session_inputs WHERE consumedTurnId = :turnId " +
            "AND inputOrigin = 'MODEL_DELEGATION')",
    )
    fun isDelegatedTurn(turnId: String): Boolean

    @Query(
        "SELECT DISTINCT delegationSourceSessionId AS sessionId, delegationSourceTurnId AS turnId " +
            "FROM session_inputs WHERE consumedTurnId = :turnId AND inputOrigin = 'MODEL_DELEGATION'",
    )
    fun delegationParents(turnId: String): List<SessionDelegationParent>

    @Query("SELECT * FROM session_inputs WHERE inputId = :id")
    fun byId(id: String): SessionInputEntity?

    @Query(
        "SELECT * FROM session_inputs WHERE sessionId = :sessionId AND consumedTurnId IN (:turnIds) " +
            "AND state = 'APPENDED' AND skillActivationsRevoked = 0 ORDER BY sequence",
    )
    fun skillActivations(
        sessionId: String,
        turnIds: List<String>,
    ): List<SessionInputEntity>

    @Query(
        "UPDATE session_inputs SET skillActivationsRevoked = 1 WHERE consumedTurnId IN (:turnIds) " +
            "AND skillActivationsJson != '[]'",
    )
    fun revokeSkillActivations(turnIds: List<String>): Int

    /** One Room snapshot: question visibility, originating call settlement and latest answer attempt. */
    @Query(
        """SELECT q.*, a.state AS answerState, a.sequence AS answerSequence FROM messages q
        LEFT JOIN session_inputs a ON a.inputId = (
            SELECT i.inputId FROM session_inputs i WHERE i.sessionId = q.sessionId AND
            (i.inputId = 'answer:' || q.id OR instr(i.inputId, 'answer:' || q.id || ':retry:') = 1)
            ORDER BY i.sequence DESC LIMIT 1)
        WHERE q.sessionId = :sessionId AND q.kind = :kind AND q.supersededBy IS NULL
        AND NOT EXISTS (SELECT 1 FROM messages d WHERE d.id = 'dismiss:' || q.id
            AND d.sessionId = q.sessionId AND d.kind = :dismissed AND d.supersededBy IS NULL)
        AND (q.turnId IS NULL OR EXISTS (SELECT 1 FROM tool_calls c WHERE c.turnId = q.turnId
            AND c.name = 'ask_user' AND c.state = 'COMPLETED'
            AND q.id = 'question:' || q.sessionId || ':' || q.turnId || ':' || c.id))
        ORDER BY q.sequence""",
    )
    fun observeQuestionRows(
        sessionId: String,
        kind: String,
        dismissed: String,
    ): kotlinx.coroutines.flow.Flow<List<QuestionRow>>

    @Query(
        "SELECT COALESCE(SUM(revision + 1), 0) + COUNT(requestModelCallId) FROM session_inputs " +
            "WHERE sessionId = :sessionId",
    )
    fun observeDeliveryRevision(sessionId: String): kotlinx.coroutines.flow.Flow<Long>

    @Query("SELECT * FROM session_inputs WHERE messageId = :messageId")
    fun byMessage(messageId: String): SessionInputEntity?

    @Insert
    fun insert(input: SessionInputEntity)

    @Update
    fun update(input: SessionInputEntity): Int

    @Query("SELECT COALESCE(MAX(sequence), 0) FROM session_inputs WHERE sessionId = :sessionId")
    fun lastSequence(sessionId: String): Long

    @Query(
        "SELECT COUNT(*) FROM session_inputs WHERE sessionId = :sessionId AND state IN ('PENDING','NEEDS_ATTENTION')",
    )
    fun pendingCount(sessionId: String): Int

    /** Startup wakes only durable pending work; settled history needs no empty drain. */
    @Query(
        "SELECT DISTINCT i.sessionId FROM session_inputs i JOIN sessions s ON s.id = i.sessionId " +
            "WHERE s.archivedAt IS NULL AND i.state IN ('PENDING','NEEDS_ATTENTION') ORDER BY i.sessionId",
    )
    fun sessionsWithPending(): List<String>

    @Query(
        "SELECT COALESCE(SUM(textBytes + referenceContentBytes + " +
            "CASE WHEN skillActivationsJson = '[]' THEN 0 ELSE LENGTH(CAST(skillActivationsJson AS BLOB)) END + " +
            "CASE WHEN knowledgeReferencesJson = '[]' THEN 0 " +
            "ELSE LENGTH(CAST(knowledgeReferencesJson AS BLOB)) END), 0) " +
            "FROM session_inputs WHERE sessionId = :sessionId " +
            "AND state IN ('PENDING','NEEDS_ATTENTION')",
    )
    fun pendingBytes(sessionId: String): Long

    @Query(
        "SELECT * FROM session_inputs WHERE sessionId = :sessionId " +
            "AND state IN ('PENDING','NEEDS_ATTENTION') ORDER BY sequence LIMIT :limit",
    )
    fun listPending(
        sessionId: String,
        limit: Int,
    ): List<SessionInputEntity>

    @Query(
        "SELECT * FROM session_inputs WHERE sessionId = :sessionId AND state = 'APPENDED' " +
            "ORDER BY sequence DESC LIMIT :limit",
    )
    fun recentAppended(
        sessionId: String,
        limit: Int,
    ): List<SessionInputEntity>

    @Query(
        "SELECT * FROM session_inputs WHERE sessionId = :sessionId AND delivery = 'QUEUE' " +
            "AND state IN ('PENDING','NEEDS_ATTENTION') ORDER BY sequence LIMIT 1",
    )
    fun headQueue(sessionId: String): SessionInputEntity?

    @Query(
        "SELECT * FROM session_inputs WHERE sessionId = :sessionId AND delivery = 'STEER' " +
            "AND expectedTurnId = :turnId AND state IN ('PENDING','NEEDS_ATTENTION') ORDER BY sequence LIMIT 1",
    )
    fun headSteer(
        sessionId: String,
        turnId: String,
    ): SessionInputEntity?

    @Query(
        "SELECT * FROM session_inputs WHERE consumedTurnId = :turnId AND state = 'APPENDED' " +
            "AND requestModelCallId IS NULL ORDER BY sequence LIMIT :limit",
    )
    fun pendingRequest(
        turnId: String,
        limit: Int,
    ): List<SessionInputEntity>

    @Query(
        "SELECT * FROM session_inputs WHERE consumedTurnId = :turnId AND messageId IN (:messageIds) " +
            "AND state = 'APPENDED' ORDER BY sequence",
    )
    fun appendedForMessages(
        turnId: String,
        messageIds: List<String>,
    ): List<SessionInputEntity>

    @Insert
    fun insertAttachments(attachments: List<SessionInputAttachmentEntity>)

    @Query("SELECT * FROM session_input_attachments WHERE inputId = :inputId ORDER BY ordinal")
    fun attachments(inputId: String): List<SessionInputAttachmentEntity>

    @Query("DELETE FROM session_input_attachments WHERE inputId = :inputId")
    fun deleteAttachments(inputId: String)

    @Query(
        "UPDATE session_inputs SET state = 'NEEDS_ATTENTION', blockedReason = :reason, " +
            "revision = revision + 1, updatedAt = MAX(updatedAt, :at) " +
            "WHERE sessionId = :sessionId AND state = 'PENDING'",
    )
    fun parkSession(
        sessionId: String,
        reason: String,
        at: Long,
    ): Int

    @Query(
        "UPDATE session_inputs SET state = 'NEEDS_ATTENTION', blockedReason = :reason, " +
            "revision = revision + 1, updatedAt = MAX(updatedAt, :at) WHERE state = 'PENDING'",
    )
    fun parkAll(
        reason: String,
        at: Long,
    ): Int

    @Query(
        "SELECT textRef FROM session_inputs WHERE sessionId = :sessionId " +
            "UNION SELECT referenceContentRef FROM session_inputs " +
            "WHERE sessionId = :sessionId AND referenceContentRef IS NOT NULL",
    )
    fun contentRefsBySession(sessionId: String): List<String>

    @Query("SELECT COUNT(*) FROM session_inputs WHERE textRef = :contentRef OR referenceContentRef = :contentRef")
    fun countByContentRef(contentRef: String): Int
}

/** Only durable ancestry identity, never history bodies or mutable execution state. */
data class SessionDelegationParent(
    val sessionId: String,
    val turnId: String,
)

data class QuestionRow(
    @androidx.room.Embedded val message: com.helix.core.storage.entity.MessageEntity,
    val answerState: String?,
    val answerSequence: Long?,
)
