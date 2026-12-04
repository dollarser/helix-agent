package com.hilex.core.storage.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "projects",
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspaceId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index("workspaceId")],
)
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val instructions: String,
    val workspaceId: String,
    val relativePath: String,
    val revision: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val archivedAt: Long?,
)

/** A local launch preference, not project membership or a workspace/permission snapshot. */
@Entity(
    tableName = "conversation_start_project",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [Index("projectId")],
)
data class ConversationStartProjectEntity(
    @PrimaryKey val slot: Int,
    val projectId: String?,
)

@Entity(
    tableName = "project_sessions",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("projectId")],
)
data class ProjectSessionEntity(
    @PrimaryKey val sessionId: String,
    val projectId: String,
)
