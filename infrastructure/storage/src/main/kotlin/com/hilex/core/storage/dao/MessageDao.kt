package com.hilex.core.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.hilex.core.storage.entity.MessageEntity

/** Predicate for a messages row aliased m. Never infer origin from the body or a request prefix alone. */
internal const val INITIAL_INSPECTION_INPUT =
    "(m.role = 'USER' AND EXISTS (SELECT 1 FROM turns t WHERE t.id = m.turnId AND t.sessionId = m.sessionId " +
        "AND t.clientRequestId = ('auto-recovery:' || t.recoveryFromTurnId)) AND m.id = " +
        "(SELECT i.id FROM messages i WHERE i.turnId = m.turnId AND i.sessionId = m.sessionId " +
        "ORDER BY i.sequence LIMIT 1))"

@Dao
@Suppress("TooManyFunctions") // One table exposes both effective history and retained revision evidence.
interface MessageDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insert(message: MessageEntity)

    /** Retained evidence includes superseded and compacted rows, not just effective history. */
    @Query(
        "SELECT * FROM messages WHERE kind = :kind " +
            "AND (:afterId IS NULL OR id > :afterId) ORDER BY id ASC LIMIT :limit",
    )
    fun retainedByKindAfter(
        kind: String,
        afterId: String?,
        limit: Int,
    ): List<MessageEntity>

    @Query(
        "UPDATE messages SET contentRef = :replacement WHERE id = :id AND sessionId = :sessionId " +
            "AND role = 'USER' AND kind = 'TEXT' AND supersededBy IS NULL AND contentRef IS :expected",
    )
    fun replaceUserContent(
        id: String,
        sessionId: String,
        expected: String?,
        replacement: String,
    ): Int

    @Query(
        "UPDATE messages SET supersededBy = :editId WHERE sessionId = :sessionId AND kind = :kind " +
            "AND supersededBy IS NULL",
    )
    fun invalidateDerivedKind(
        sessionId: String,
        kind: String,
        editId: String,
    )

    @Query("SELECT m.id FROM messages m WHERE m.id IN (:ids) AND m.kind = 'TEXT' AND " + INITIAL_INSPECTION_INPUT)
    fun inspectionInputs(ids: List<String>): List<String>

    @Query("SELECT * FROM messages WHERE id = :id")
    fun byId(id: String): MessageEntity?

    @Query("SELECT * FROM messages WHERE sessionId = :sessionId AND supersededBy IS NULL ORDER BY sequence ASC")
    fun listBySession(sessionId: String): List<MessageEntity>

    @Query(
        "SELECT * FROM messages WHERE sessionId = :sessionId AND supersededBy IS NULL " +
            "AND sequence <= :through ORDER BY sequence DESC LIMIT :limit",
    )
    fun recentBySession(
        sessionId: String,
        limit: Int,
        through: Long,
    ): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE turnId = :turnId AND supersededBy IS NULL ORDER BY sequence ASC")
    fun byTurn(turnId: String): List<MessageEntity>

    @Query(
        "SELECT * FROM messages WHERE sessionId = :sessionId AND supersededBy IS NULL " +
            "AND sequence > :after ORDER BY sequence ASC LIMIT :limit",
    )
    fun pageAfter(
        sessionId: String,
        after: Long,
        limit: Int,
    ): List<MessageEntity>

    @Query(
        "SELECT * FROM messages WHERE sessionId = :sessionId AND (:includeSuperseded OR supersededBy IS NULL) " +
            "AND kind = :kind ORDER BY sequence DESC LIMIT 1",
    )
    fun latestOfKind(
        sessionId: String,
        kind: String,
        includeSuperseded: Boolean = false,
    ): MessageEntity?

    @Query(
        "SELECT m.* FROM messages m WHERE m.sessionId = :sessionId AND m.role = 'USER' AND m.kind = 'TEXT' " +
            "AND m.supersededBy IS NULL AND NOT " + INITIAL_INSPECTION_INPUT + " ORDER BY m.sequence DESC LIMIT 1",
    )
    fun latestUser(sessionId: String): MessageEntity?

    @Query(
        "SELECT * FROM messages WHERE sessionId = :sessionId AND role = 'ASSISTANT' " +
            "AND supersededBy IS NULL ORDER BY sequence DESC LIMIT 1",
    )
    fun latestAssistant(sessionId: String): MessageEntity?

    @Query(
        "UPDATE messages SET supersededBy = :requestId WHERE sessionId = :sessionId " +
            "AND sequence >= :from AND supersededBy IS NULL",
    )
    fun supersedeFrom(
        sessionId: String,
        from: Long,
        requestId: String,
    )

    @Query("SELECT * FROM messages WHERE sessionId = :sessionId ORDER BY sequence ASC")
    fun allRevisions(sessionId: String): List<MessageEntity>

    @Query(
        "SELECT DISTINCT turnId FROM messages WHERE sessionId = :sessionId " +
            "AND supersededBy IS NOT NULL AND turnId IS NOT NULL",
    )
    fun supersededTurns(sessionId: String): List<String>

    @Query("SELECT supersededBy FROM messages WHERE turnId = :turnId AND supersededBy IS NOT NULL LIMIT 1")
    fun supersededRequest(turnId: String): String?

    @Query("SELECT COALESCE(MAX(sequence), -1) FROM messages WHERE sessionId = :sessionId")
    fun maxSequence(sessionId: String): Long

    @Query("SELECT contentRef FROM messages WHERE sessionId = :sessionId AND contentRef IS NOT NULL")
    fun contentRefsBySession(sessionId: String): List<String>

    @Query("SELECT COUNT(*) FROM messages WHERE contentRef = :contentRef")
    fun countByContentRef(contentRef: String): Int
}
