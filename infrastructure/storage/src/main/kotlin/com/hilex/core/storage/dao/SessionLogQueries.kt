package com.hilex.core.storage.dao

import androidx.room.Embedded
import androidx.room.Query
import androidx.room.Transaction

// Use the turn index: scanning session sequence order once per turn is quadratic on long conversations.
private const val LOG_SUMMARY =
    "(SELECT substr(x.body, 1, 120) FROM messages m INDEXED BY index_messages_turnId " +
        "JOIN message_search x ON x.messageId = m.id AND x.contentRef = m.contentRef AND x.sessionId = m.sessionId " +
        "WHERE m.sessionId = t.sessionId AND m.turnId = t.id AND m.role = 'USER' AND m.kind = 'TEXT' " +
        "AND m.supersededBy IS NULL AND NOT " + INITIAL_INSPECTION_INPUT + " ORDER BY m.sequence LIMIT 1) AS summary "

interface SessionLogQueries {
    @Query("SELECT id, title, lastActivityAt FROM sessions ORDER BY lastActivityAt DESC, id DESC LIMIT :limit")
    fun recentLogSessions(limit: Int): List<LogSessionRow>

    @Query(
        "SELECT id, title, lastActivityAt FROM (SELECT id, title, lastActivityAt FROM sessions " +
            "WHERE instr(searchTitle, :folded) > 0 OR instr(lower(id), lower(:query)) > 0 " +
            "ORDER BY (id = :query) DESC, lastActivityAt DESC, id DESC LIMIT :limit) " +
            "ORDER BY lastActivityAt DESC, id DESC",
    )
    fun findLogSessions(
        query: String,
        folded: String,
        limit: Int,
    ): List<LogSessionRow>

    @Query("SELECT id, title, lastActivityAt FROM sessions WHERE id IN (:ids)")
    fun logSessionsById(ids: List<String>): List<LogSessionRow>

    @Query("SELECT id, title, lastActivityAt FROM sessions WHERE id = :sessionId")
    fun logSession(sessionId: String): LogSessionRow?

    @Query(
        "SELECT t.id, t.startedAt, " + LOG_SUMMARY +
            "FROM turns t WHERE t.sessionId = :sessionId ORDER BY t.startedAt, t.id",
    )
    fun logTurns(sessionId: String): List<LogTurnRow>

    @Transaction
    fun sessionLog(sessionId: String): SessionLogRows? =
        logSession(sessionId)?.let { SessionLogRows(it, logTurns(sessionId)) }

    @Query(
        "SELECT s.id AS sessionId, s.title AS sessionTitle, t.id, t.startedAt, " + LOG_SUMMARY +
            ", (SELECT count(*) FROM turns p WHERE p.sessionId = t.sessionId AND " +
            "(p.startedAt < t.startedAt OR (p.startedAt = t.startedAt AND p.id <= t.id))) AS number " +
            "FROM turns t JOIN sessions s ON s.id = t.sessionId WHERE t.id = :turnId",
    )
    fun logTurnContext(turnId: String): LogTurnContextRow?
}

data class LogSessionRow(
    val id: String,
    val title: String,
    val lastActivityAt: Long,
)

data class LogTurnRow(
    val id: String,
    val startedAt: Long,
    val summary: String?,
)

data class SessionLogRows(
    val session: LogSessionRow,
    val turns: List<LogTurnRow>,
)

data class LogTurnContextRow(
    val sessionId: String,
    val sessionTitle: String,
    val number: Int,
    @Embedded val turn: LogTurnRow,
)
