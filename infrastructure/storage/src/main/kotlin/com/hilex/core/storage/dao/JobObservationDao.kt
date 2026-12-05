package com.hilex.core.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.hilex.core.storage.entity.JobObservationEntity

@Dao
interface JobObservationDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun record(observation: JobObservationEntity)

    @Query("SELECT * FROM job_observations WHERE sessionId = :sessionId ORDER BY sequence DESC LIMIT :limit")
    fun recent(
        sessionId: String,
        limit: Int,
    ): List<JobObservationEntity>
}
