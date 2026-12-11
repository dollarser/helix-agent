package com.hilex.core.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.hilex.core.storage.entity.ToolCallReviewEntity

@Dao
interface ToolCallReviewDao {
    /**
     * First writer wins. A duplicate insert is resolved by the repository from durable truth,
     * so same-decision re-drives stay idempotent and conflicting decisions return a stable
     * domain conflict instead of leaking a SQLite uniqueness exception.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertIfAbsent(review: ToolCallReviewEntity): Long

    /** Replacing conversation text does not settle an original operation's external effects. */
    @Query(
        "SELECT t.id FROM turns t WHERE t.sessionId = :sessionId " +
            "AND EXISTS (SELECT 1 FROM messages m WHERE m.turnId = t.id AND m.supersededBy IS NOT NULL) " +
            "AND EXISTS (SELECT 1 FROM tool_calls c WHERE c.turnId = t.id " +
            "AND c.state IN ('INTERRUPTED','NEEDS_REVIEW') " +
            "AND NOT EXISTS (SELECT 1 FROM tool_call_reviews r WHERE r.toolCallId = c.id)) " +
            "ORDER BY t.startedAt, t.rowid",
    )
    fun supersededUnresolvedTurns(sessionId: String): List<String>

    @Query("SELECT * FROM tool_call_reviews WHERE toolCallId = :toolCallId")
    fun byToolCallId(toolCallId: String): ToolCallReviewEntity?

    @Query("SELECT * FROM tool_call_reviews WHERE toolCallId IN (:toolCallIds)")
    fun byToolCallIds(toolCallIds: List<String>): List<ToolCallReviewEntity>

    @Query(
        "SELECT r.* FROM tool_call_reviews r " +
            "INNER JOIN tool_calls c ON r.toolCallId = c.id " +
            "WHERE c.turnId = :turnId",
    )
    fun listByTurn(turnId: String): List<ToolCallReviewEntity>
}
