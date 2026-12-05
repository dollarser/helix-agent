package com.hilex.core.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.hilex.core.storage.entity.ScriptCallParentEntity

@Dao
interface ScriptCallParentDao {
    @Insert
    fun insert(parent: ScriptCallParentEntity)

    @Query("SELECT parentToolCallId FROM script_call_parents WHERE turnId = :turnId AND childCallId = :childCallId")
    fun parentId(
        turnId: String,
        childCallId: String,
    ): String?
}
