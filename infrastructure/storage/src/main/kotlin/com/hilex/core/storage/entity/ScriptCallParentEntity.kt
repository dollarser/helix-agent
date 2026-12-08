package com.hilex.core.storage.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/** Bridge provenance is recorded before the child row is prepared. */
@Entity(
    tableName = "script_call_parents",
    primaryKeys = ["turnId", "childCallId"],
    foreignKeys = [
        ForeignKey(
            entity = ToolCallEntity::class,
            parentColumns = ["id"],
            childColumns = ["parentToolCallId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("parentToolCallId")],
)
data class ScriptCallParentEntity(
    val turnId: String,
    val childCallId: String,
    val parentToolCallId: String,
)
