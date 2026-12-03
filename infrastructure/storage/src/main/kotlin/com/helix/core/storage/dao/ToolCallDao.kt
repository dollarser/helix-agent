package com.helix.core.storage.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.helix.core.storage.entity.ToolCallEntity

data class ToolCallMessagePosition(
    val sequence: Long,
    val callIndex: Int,
)

data class WindowToolCall(
    @Embedded val call: ToolCallEntity,
    val turnState: String,
    val resultSummary: String?,
    val messageSequence: Long?,
)

@Dao
@Suppress("TooManyFunctions") // One durable tool-call table, including read-only command history.
interface ToolCallDao {
    @Query(
        "SELECT c.* FROM tool_calls c JOIN turns t ON c.turnId = t.id " +
            "WHERE t.state IN ('COMPLETED', 'FAILED', 'CANCELLED', 'INTERRUPTED') " +
            "AND c.state NOT IN ('NEEDS_REVIEW', 'INTERRUPTED') " +
            "AND (c.state NOT IN ('COMPLETED', 'FAILED', 'CANCELLED', 'DENIED') " +
            "OR NOT EXISTS (SELECT 1 FROM tool_results r WHERE r.toolCallId = c.id) " +
            "OR (c.state = 'COMPLETED' AND EXISTS " +
            "(SELECT 1 FROM tool_results r WHERE r.toolCallId = c.id AND r.verified = 0)))",
    )
    fun unsettledUnderTerminalTurns(): List<ToolCallEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insert(call: ToolCallEntity)

    @Query("SELECT * FROM tool_calls WHERE id = :id")
    fun byId(id: String): ToolCallEntity?

    @Query("SELECT * FROM tool_calls WHERE turnId = :turnId ORDER BY ordinal ASC")
    fun listByTurn(turnId: String): List<ToolCallEntity>

    @Query(
        "SELECT * FROM tool_calls WHERE name IN ('bash','code_linux_job_start') " +
            "AND (createdAt < :beforeTime OR (createdAt = :beforeTime AND id < :beforeId)) " +
            "ORDER BY createdAt DESC, id DESC LIMIT :limit",
    )
    fun commandHistoryPage(
        beforeTime: Long,
        beforeId: String,
        limit: Int,
    ): List<ToolCallEntity>

    @Query("SELECT COALESCE(MAX(ordinal), -1) FROM tool_calls WHERE turnId = :turnId")
    fun maxOrdinal(turnId: String): Long

    @Query(
        "SELECT c.*, t.state AS turnState, r.summary AS resultSummary, src.sequence AS messageSequence " +
            "FROM tool_calls c JOIN turns t ON t.id = c.turnId " +
            "LEFT JOIN tool_results r ON r.toolCallId = c.id " +
            "LEFT JOIN model_calls mc ON mc.id = c.modelCallId " +
            "LEFT JOIN messages src ON src.id = mc.toolMessageId " +
            "WHERE t.sessionId = :sessionId " +
            "AND NOT EXISTS (SELECT 1 FROM messages m WHERE m.turnId = t.id AND m.supersededBy IS NOT NULL) " +
            "AND ((:throughSequence = 9223372036854775807 AND " +
            "((t.state NOT IN ('COMPLETED','FAILED','CANCELLED','INTERRUPTED') AND " +
            "c.state IN ('PENDING','RUNNING','AWAITING_APPROVAL','NEEDS_REVIEW','INTERRUPTED')) OR " +
            "(c.modelCallId IS NULL AND (c.state IN " +
            "('PENDING','RUNNING','AWAITING_APPROVAL','NEEDS_REVIEW','INTERRUPTED') OR " +
            "NOT EXISTS (SELECT 1 FROM messages m WHERE m.turnId = t.id))))) OR " +
            "src.sequence BETWEEN :fromSequence AND :throughSequence OR " +
            "(c.modelCallId IS NULL AND EXISTS (SELECT 1 FROM messages m WHERE m.turnId = t.id " +
            "AND m.sequence BETWEEN :fromSequence AND :throughSequence))) " +
            "ORDER BY t.startedAt, t.id, c.ordinal",
    )
    fun inMessageWindow(
        sessionId: String,
        fromSequence: Long,
        throughSequence: Long,
    ): List<WindowToolCall>

    @Query("SELECT * FROM tool_calls WHERE turnId = :turnId ORDER BY ordinal DESC LIMIT :limit")
    fun recentByTurn(
        turnId: String,
        limit: Int,
    ): List<ToolCallEntity>

    @Query("SELECT * FROM tool_calls WHERE turnId = :turnId AND callId = :callId")
    fun byTurnAndCallId(
        turnId: String,
        callId: String,
    ): ToolCallEntity?

    @Query(
        "SELECT m.sequence, c.callIndex FROM tool_calls c " +
            "JOIN model_calls mc ON mc.id = c.modelCallId AND mc.turnId = c.turnId " +
            "JOIN turns t ON t.id = c.turnId " +
            "JOIN messages m ON m.id = mc.toolMessageId AND m.turnId = t.id AND m.sessionId = t.sessionId " +
            "WHERE c.turnId = :turnId AND c.callId = :callId AND c.callIndex >= 0 " +
            "AND m.supersededBy IS NULL AND m.role = 'ASSISTANT' AND m.kind = 'TOOL_CALLS'",
    )
    fun messagePosition(
        turnId: String,
        callId: String,
    ): ToolCallMessagePosition?

    /** Pending background work survives the recent-Turn window; settled history stays bounded. */
    @Query(
        "SELECT c.* FROM tool_calls c WHERE c.name = 'code_linux_job_start' " +
            "AND EXISTS (SELECT 1 FROM audit_events p WHERE p.id = 'proot-job-' || c.callId " +
            "AND p.type = 'proot.job_prepared' AND p.actor = 'platform') " +
            "AND (((c.state NOT IN ('FAILED', 'DENIED') OR EXISTS " +
            "(SELECT 1 FROM audit_events t WHERE t.id = 'proot-terminal-' || c.callId " +
            "AND t.type = 'proot.job_terminal' AND t.actor = 'platform')) AND NOT EXISTS " +
            "(SELECT 1 FROM audit_events s WHERE s.id = 'proot-settled-' || c.callId " +
            "AND s.type = 'proot.job_settled' AND s.actor = 'platform') AND NOT EXISTS " +
            "(SELECT 1 FROM audit_events d WHERE d.id = 'proot-disposed-' || c.callId " +
            "AND d.type = 'proot.job_disposed' AND d.actor = 'platform')) " +
            "OR c.id IN (SELECT id FROM tool_calls WHERE name = 'code_linux_job_start' " +
            "ORDER BY rowid DESC LIMIT :recentLimit)) ORDER BY c.rowid DESC",
    )
    fun detachedJobCandidates(recentLimit: Int): List<ToolCallEntity>

    @Query("UPDATE tool_calls SET state = :state WHERE id = :id")
    fun updateState(
        id: String,
        state: String,
    )
}
