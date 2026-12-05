package com.hilex.app.projects

import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticContext
import com.hilex.app.diagnostics.DiagnosticKind
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.ProjectEntity
import com.hilex.core.workspace.FileScopePath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/** User-driven project facade. All persistence and directory validation stay off the UI thread. */
class ProjectService internal constructor(
    private val storage: HelixStorage,
    private val directories: ProjectDirectoryAccess,
) {
    val projects get() = storage.projects.projects
    val memberships get() = storage.projects.memberships

    private companion object {
        // Serialize check/create on the external folder across service instances, not file/tool operations.
        val changes = Mutex()
    }

    suspend fun create(
        name: String,
        target: ProjectDirectoryTarget,
        confirmation: ProjectDirectoryConfirmation? = null,
        description: String = "",
        instructions: String = "",
    ): ProjectCreationResult =
        withContext(Dispatchers.IO) {
            changes.withLock {
                validate(name, description, instructions)
                val title = name.trim()
                val observed = storage.projects.admissionCandidates()
                val destination = destination(title, target, confirmation, observed)
                val (path, identity, needsConsent) = destination
                val match = directories.creationMatch(observed, path, identity)
                when {
                    match != null -> {
                        ProjectCreationResult.Matched(match)
                    }

                    needsConsent && confirmation == null -> {
                        ProjectCreationResult.NeedsConfirmation(
                            ProjectDirectoryConfirmation(path.toModelReference(), identity.witness, target, title),
                        )
                    }

                    else -> {
                        val bound = bind(path, identity)
                        val now = System.currentTimeMillis()
                        val record =
                            ProjectEntity(
                                "project-${UUID.randomUUID()}",
                                title,
                                description,
                                instructions,
                                bound.scopeId,
                                bound.relativePath,
                                1,
                                now,
                                now,
                                null,
                            )
                        storage.projects.create(record, observed)
                        recordProjectChange(record.id, "project.created")
                        ProjectCreationResult.Created(record.id, path.toModelReference())
                    }
                }
            }
        }

    private data class Destination(
        val path: FileScopePath,
        val identity: ProjectDirectoryIdentity,
        val needsConsent: Boolean,
    )

    private fun destination(
        title: String,
        target: ProjectDirectoryTarget,
        confirmation: ProjectDirectoryConfirmation?,
        observed: List<ProjectEntity>,
    ): Destination {
        require(confirmation == null || (confirmation.target == target && confirmation.name == title))
        return when (target) {
            is ProjectDirectoryTarget.Existing -> {
                val path = FileScopePath.fromModelReference(target.reference)
                Destination(path, directories.identity(path), false)
            }

            is ProjectDirectoryTarget.UnderParent -> {
                val root = FileScopePath.fromModelReference(target.reference)
                require(
                    root.scopeId.startsWith("saf-") ||
                        com.hilex.app.files.SharedStorageAccess
                            .isScope(root.scopeId),
                )
                val path = root.below(requireNotNull(projectFolderName(title)))
                // Never recreate a missing folder at a location already owned by a project.
                val registered = observed.any { directories.sameLocation(it.path(), path) == true }
                val (witness, created) = directories.child(path, confirmation == null && !registered)
                val identity = directories.identity(path)
                check(identity.witness == witness && (confirmation == null || confirmation.witness == witness)) {
                    "PROJECT_DIRECTORY_CHANGED"
                }
                Destination(path, identity, !created)
            }
        }
    }

    private fun bind(
        path: FileScopePath,
        expected: ProjectDirectoryIdentity,
    ): FileScopePath {
        val bound = directories.bind(path)
        check(directories.identity(bound).witness == expected.witness) { "PROJECT_DIRECTORY_CHANGED" }
        return bound
    }

    private fun matching(
        rows: List<ProjectEntity>,
        identity: ProjectDirectoryIdentity,
    ): ProjectEntity? =
        rows.firstOrNull { directories.identity(FileScopePath(it.workspaceId, it.relativePath)).matches(identity) }

    suspend fun save(
        existing: ProjectEntity,
        name: String,
        description: String,
        instructions: String,
        directory: String?,
    ): String =
        withContext(Dispatchers.IO) {
            changes.withLock {
                validate(name, description, instructions)
                val path =
                    directory?.let(FileScopePath::fromModelReference)
                        ?: FileScopePath(existing.workspaceId, existing.relativePath)
                val identity = directories.identity(path)
                val bound = bind(path, identity)
                val observed = storage.projects.named(name.trim())
                check(
                    matching(observed.filterNot { it.id == existing.id }, identity) == null,
                ) { "PROJECT_ALREADY_EXISTS" }
                val record =
                    existing.copy(
                        name = name.trim(),
                        description = description,
                        instructions = instructions,
                        workspaceId = bound.scopeId,
                        relativePath = bound.relativePath,
                        updatedAt = System.currentTimeMillis(),
                    )
                storage.projects.update(record, observed)
                recordProjectChange(record.id, "project.updated")
                record.id
            }
        }

    private fun validate(
        name: String,
        description: String,
        instructions: String,
    ) {
        require(name.isNotBlank() && name.length <= 120 && description.length <= 2_000 && instructions.length <= 16_000)
        require(listOf(name, description, instructions).none { '\u0000' in it })
    }

    suspend fun archive(
        project: ProjectEntity,
        archived: Boolean,
    ) = withContext(Dispatchers.IO) {
        storage.projects.archive(project.id, project.revision, archived, System.currentTimeMillis())
        recordProjectChange(project.id, if (archived) "project.archived" else "project.restored")
    }

    suspend fun delete(project: ProjectEntity) =
        withContext(Dispatchers.IO) {
            storage.projects.delete(project.id, project.revision)
            recordProjectChange(project.id, "project.deleted")
        }

    suspend fun assign(
        sessionId: String,
        projectId: String?,
    ) = withContext(Dispatchers.IO) {
        storage.projects.assign(sessionId, projectId)
        recordProjectMembership(sessionId)
    }

    internal val sessions get() = projectSessionRows(storage.sessions.observeSummaries())

    internal suspend fun records(members: Set<String>) =
        withContext(Dispatchers.IO) {
            readProjectRecords(storage, members)
        }
}

// Project text and workspace paths never enter diagnostics. Call only after the owning Room transaction returns.
private const val PROJECT_USER = """{"actor":"USER"}"""

private fun recordProjectChange(
    projectId: String,
    event: String,
) {
    DiagnosticArchives.record(DiagnosticKind.NORMAL, event, PROJECT_USER, owner = projectId)
}

internal fun recordProjectMembership(sessionId: String) {
    val id = sessionId.takeIf(DiagnosticContext.ID::matches)
    DiagnosticArchives.record(
        DiagnosticKind.NORMAL,
        "project.membership.changed",
        PROJECT_USER,
        owner = id,
        context = DiagnosticContext(sessionId = id),
    )
}

private fun ProjectEntity.path() = FileScopePath(workspaceId, relativePath)

private fun ProjectDirectoryAccess.creationMatch(
    rows: List<ProjectEntity>,
    path: FileScopePath,
    selected: ProjectDirectoryIdentity,
): ProjectEntity? =
    rows.firstOrNull { project ->
        val candidate = project.path()
        when (sameLocation(candidate, path)) {
            true -> {
                check(identity(candidate).matches(selected)) { "PROJECT_DIRECTORY_CHANGED" }
                true
            }

            false -> {
                false
            }

            null -> {
                availableIdentity(candidate)?.matches(selected) == true
            }
        }
    }

// An opaque alias requires a live lookup. An unavailable unrelated grant is not a match;
// the selected directory and known matching locators always use the strict path above.
@Suppress("SwallowedException")
private fun ProjectDirectoryAccess.availableIdentity(path: FileScopePath): ProjectDirectoryIdentity? =
    try {
        identity(path)
    } catch (_: com.hilex.core.workspace.ScopeNotAvailable) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: java.io.IOException) {
        null
    } catch (_: android.system.ErrnoException) {
        null
    }
