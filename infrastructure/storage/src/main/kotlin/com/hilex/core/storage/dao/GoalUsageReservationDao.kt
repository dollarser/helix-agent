package com.hilex.core.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.hilex.core.storage.entity.GoalUsageReservationEntity

@Dao
interface GoalUsageReservationDao {
    @Query(
        "UPDATE goal_usage_reservations SET leaseTurnId = :turnId, leaseStartedElapsedMs = :started, " +
            "leaseDurationMs = :duration WHERE id = :id AND runId = :runId AND state = 'PENDING' " +
            "AND kind = 'TIME_LEASE' AND leaseTurnId IS NULL AND reservedMillis >= :duration",
    )
    fun bindLease(
        id: String,
        runId: String,
        turnId: String,
        started: Long,
        duration: Long,
    ): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insert(value: GoalUsageReservationEntity)

    @Query("SELECT * FROM goal_usage_reservations WHERE id = :id")
    fun byId(id: String): GoalUsageReservationEntity?

    @Query("SELECT * FROM goal_usage_reservations WHERE runId = :runId AND state = 'PENDING' ORDER BY rowid")
    fun pendingForRun(runId: String): List<GoalUsageReservationEntity>

    @Query(
        "UPDATE goal_usage_reservations SET reservedMillis = :remainingMillis, chargedMillis = :chargedMillis " +
            "WHERE id = :id AND state = 'PENDING' AND kind = 'TIME_LEASE'",
    )
    fun checkpointLease(
        id: String,
        remainingMillis: Long,
        chargedMillis: Long,
    ): Int

    @Query(
        "UPDATE goal_usage_reservations SET state = :state, chargedTokens = :tokens, chargedMillis = :millis " +
            "WHERE id = :id AND state = 'PENDING'",
    )
    fun settle(
        id: String,
        state: String,
        tokens: Long,
        millis: Long,
    ): Int
}
