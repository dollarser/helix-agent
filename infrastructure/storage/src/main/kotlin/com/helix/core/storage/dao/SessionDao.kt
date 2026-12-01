package com.helix.core.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.helix.core.storage.SessionSummary
import com.helix.core.storage.entity.SessionEntity
import kotlinx.coroutines.flow.Flow

@Dao
@Suppress("TooManyFunctions") // Keep queries for the same Room table together; pagination must include archived rows.
interface SessionDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insert(session: SessionEntity)

    @Query("SELECT * FROM sessions WHERE id = :id")
    fun byId(id: String): SessionEntity?

    @Query("SELECT id FROM sessions WHERE :afterId IS NULL OR id > :afterId ORDER BY id ASC LIMIT :limit")
    fun pageIds(
        afterId: String?,
        limit: Int,
    ): List<String>

    @Query("SELECT * FROM sessions ORDER BY lastActivityAt DESC, id ASC")
    fun list(): List<SessionEntity>

    @Query(
        "SELECT s.*, COUNT(m.id) AS messageCount FROM sessions s LEFT JOIN messages m " +
            "ON m.sessionId = s.id AND m.supersededBy IS NULL AND m.kind = 'TEXT' " +
            "AND m.role IN ('USER','ASSISTANT') AND m.contentRef IS NOT NULL " +
            "AND m.contentRef NOT LIKE '%\"size\":0,%' " +
            "GROUP BY s.id ORDER BY s.lastActivityAt DESC, s.id ASC",
    )
    fun referenceDirectory(): List<com.helix.core.storage.ReferenceSessionSummary>

    @Query("SELECT id, title, archivedAt IS NOT NULL AS archived FROM sessions ORDER BY lastActivityAt DESC, id ASC")
    fun observeSummaries(): Flow<List<SessionSummary>>

    /** Affected row count is 0 when the session is missing or already archived. */
    @Query("UPDATE sessions SET archivedAt = :archivedAt WHERE id = :id AND archivedAt IS NULL")
    fun archive(
        id: String,
        archivedAt: Long,
    ): Int

    @Query("UPDATE sessions SET archivedAt = NULL WHERE id = :id AND archivedAt IS NOT NULL")
    fun restore(id: String): Int

    /**
     * Binds a provider to a session that has NONE (HXA-056 share-draft sessions are created
     * provider-free). Affected row count is 0 when the session is missing or ALREADY bound —
     * a session that ever carried a provider is never re-bound by this query.
     */
    @Query(
        "UPDATE sessions SET providerId = :providerId, modelId = :modelId " +
            "WHERE id = :id AND archivedAt IS NULL AND providerId IS NULL AND NOT EXISTS " +
            "(SELECT 1 FROM turns WHERE sessionId = :id AND state NOT IN " +
            "('COMPLETED', 'FAILED', 'CANCELLED', 'INTERRUPTED'))",
    )
    fun bindProvider(
        id: String,
        providerId: String,
        modelId: String,
    ): Int

    @Query(
        "UPDATE sessions SET providerId = :providerId, modelId = :modelId " +
            "WHERE id = :id AND archivedAt IS NULL AND NOT EXISTS " +
            "(SELECT 1 FROM turns WHERE sessionId = :id AND state NOT IN " +
            "('COMPLETED', 'FAILED', 'CANCELLED', 'INTERRUPTED'))",
    )
    fun selectModel(
        id: String,
        providerId: String,
        modelId: String,
    ): Int

    /** Only the currently executing, authorized settings call may change future defaults. */
    @Query(
        "SELECT EXISTS(SELECT 1 FROM sessions WHERE id = :id AND archivedAt IS NULL " +
            "AND providerId = :providerId AND modelId = :modelId " +
            "AND EXISTS (SELECT 1 FROM turns t JOIN turn_runtime_records r ON r.turnId = t.id " +
            "JOIN tool_calls c ON c.turnId = t.id WHERE t.id = :turnId AND t.sessionId = :id " +
            "AND t.state = 'RUNNING_TOOL' AND c.id = :toolCallId AND c.state = 'RUNNING' " +
            "AND c.name = 'settings_apply') " +
            "AND NOT EXISTS (SELECT 1 FROM session_inputs WHERE sessionId = :id " +
            "AND state IN ('PENDING','NEEDS_ATTENTION')))",
    )
    fun canApplyFutureControls(
        id: String,
        providerId: String,
        modelId: String,
        turnId: String,
        toolCallId: String,
    ): Boolean

    @Query(
        "UPDATE sessions SET title = :title, searchTitle = :searchTitle, directoryRef = :directoryRef WHERE id = :id",
    )
    fun updateDetails(
        id: String,
        title: String,
        directoryRef: String?,
        searchTitle: String,
    ): Int

    /** One-way initialization; a manual title (even the displayed placeholder) always wins. */
    @Query(
        "UPDATE sessions SET title = :title, searchTitle = :searchTitle " +
            "WHERE id = :id AND title = '' AND archivedAt IS NULL",
    )
    fun nameUntitled(
        id: String,
        title: String,
        searchTitle: String,
    ): Int

    /** Explicit privacy erase; normal UI removal continues to use [archive]. */
    @Query("DELETE FROM sessions WHERE id = :id")
    fun deletePermanently(id: String): Int
}
