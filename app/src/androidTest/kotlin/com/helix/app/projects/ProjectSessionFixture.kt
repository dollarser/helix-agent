package com.helix.app.projects

import com.helix.core.storage.HelixStorage
import com.helix.core.storage.entity.ProjectEntity
import com.helix.core.workspace.FileScopePath
import java.util.UUID

/** Persistent synthetic membership for storage/memory tests, without invoking the chat UI. */
internal fun createProjectSessionFixture(
    storage: HelixStorage,
    projectId: String,
    providerId: String?,
    modelId: String?,
): String {
    val project = requireNotNull(storage.projects.find(projectId))
    val id = UUID.randomUUID().toString()
    storage.withTransaction {
        storage.sessions.create(
            id,
            project.name,
            providerId,
            modelId,
            System.currentTimeMillis(),
            FileScopePath(project.workspaceId, project.relativePath).toModelReference(),
        )
        storage.projects.assign(id, projectId)
    }
    return id
}

/** Seed a stored project for tests of membership, draft recovery and memory. */
internal fun HelixStorage.createProjectFixture(
    name: String,
    instructions: String = "",
    directory: String? = null,
): String {
    val id = "project-${UUID.randomUUID()}"
    val now = System.currentTimeMillis()
    val path = FileScopePath.fromModelReference(directory ?: workspaces.defaultDirectory("fixture:$id", now))
    projects.create(ProjectEntity(id, name, "", instructions, path.scopeId, path.relativePath, 1, now, now, null))
    return id
}
