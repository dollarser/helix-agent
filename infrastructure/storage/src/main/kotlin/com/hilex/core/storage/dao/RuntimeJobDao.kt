package com.hilex.core.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.hilex.core.storage.entity.ProotJobEntity
import com.hilex.core.storage.entity.SubscriptionJobEntity

@Dao
@Suppress("TooManyFunctions") // Keep distinct write-once job receipts and original binding lookups explicit.
interface RuntimeJobDao {
    @Insert
    fun prepare(job: ProotJobEntity)

    @Insert
    fun prepare(job: SubscriptionJobEntity)

    @Query("SELECT * FROM proot_jobs WHERE toolCallId = :callId")
    fun proot(callId: String): ProotJobEntity?

    @Query(
        "SELECT p.* FROM proot_jobs p JOIN turns t ON t.id = p.turnId " +
            "WHERE t.sessionId = :sessionId ORDER BY p.rowid",
    )
    fun prootForSession(sessionId: String): List<ProotJobEntity>

    @Query("SELECT * FROM subscription_jobs WHERE modelCallId = :callId")
    fun subscription(callId: String): SubscriptionJobEntity?

    @Query(
        "SELECT s.modelCallId FROM subscription_jobs s JOIN model_calls m ON m.id = s.modelCallId " +
            "JOIN turns t ON t.id = m.turnId WHERE t.sessionId = :sessionId ORDER BY s.rowid",
    )
    fun subscriptionIds(sessionId: String): List<String>

    @Query("UPDATE proot_jobs SET observedBoot = :value WHERE toolCallId = :callId AND observedBoot IS NULL")
    fun observeBoot(
        callId: String,
        value: Int,
    ): Int

    @Query("UPDATE proot_jobs SET savedResult = :value WHERE toolCallId = :callId AND savedResult IS NULL")
    fun saveResult(
        callId: String,
        value: String,
    ): Int

    @Query("UPDATE proot_jobs SET terminal = :value WHERE toolCallId = :callId AND terminal IS NULL")
    fun recordTerminal(
        callId: String,
        value: String,
    ): Int

    @Query("UPDATE proot_jobs SET settledCommit = :value WHERE toolCallId = :callId AND settledCommit IS NULL")
    fun settle(
        callId: String,
        value: String,
    ): Int

    @Query("UPDATE proot_jobs SET disposed = :value WHERE toolCallId = :callId AND disposed IS NULL")
    fun dispose(
        callId: String,
        value: String,
    ): Int

    @Query("UPDATE proot_jobs SET collectedCommit = :value WHERE toolCallId = :callId AND collectedCommit IS NULL")
    fun collect(
        callId: String,
        value: String,
    ): Int
}
