package com.hilex.core.storage.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import com.hilex.core.storage.entity.MessageEntity

/** Bounded to the requested turn by indexed keys. Never selects tool arguments or result bodies. */
@Dao
interface TurnTraceDao : SessionLogQueries {
    @Query("SELECT EXISTS(SELECT 1 FROM turns WHERE id = :turnId)")
    fun hasTurn(turnId: String): Boolean

    @Query("SELECT id, sessionId FROM turns WHERE id = :turnId")
    fun turn(turnId: String): TraceTurnRow?

    @Query(
        "SELECT id, ordinal, state, createdAt, settledAt, providerSnapshot, requestManifest, usage " +
            "FROM model_calls WHERE turnId = :turnId ORDER BY ordinal",
    )
    fun models(turnId: String): List<TraceModelRow>

    @Query(
        "SELECT id, callId, name, state, modelCallId FROM tool_calls " +
            "WHERE turnId = :turnId ORDER BY ordinal",
    )
    fun tools(turnId: String): List<TraceToolRow>

    @Query(
        "SELECT * FROM messages WHERE turnId = :turnId AND sessionId = :sessionId " +
            "AND role = 'TOOL' AND kind = 'TOOL_RESULT'",
    )
    fun resultMessages(
        turnId: String,
        sessionId: String,
    ): List<MessageEntity>

    @Transaction
    fun snapshot(turnId: String): TraceRows? =
        turn(turnId)?.let {
            TraceRows(it, models(turnId), tools(turnId), resultMessages(turnId, it.sessionId))
        }
}

data class TraceRows(
    val turn: TraceTurnRow,
    val models: List<TraceModelRow>,
    val tools: List<TraceToolRow>,
    val resultMessages: List<MessageEntity>,
)

data class TraceTurnRow(
    val id: String,
    val sessionId: String,
)

data class TraceModelRow(
    val id: String,
    val ordinal: Long,
    val state: String,
    val createdAt: Long,
    val settledAt: Long?,
    val providerSnapshot: String,
    val requestManifest: String?,
    val usage: String?,
)

data class TraceToolRow(
    val id: String,
    val callId: String,
    val name: String,
    val state: String,
    val modelCallId: String?,
)
