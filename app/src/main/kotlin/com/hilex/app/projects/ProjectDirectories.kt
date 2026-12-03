package com.hilex.app.projects

import com.helix.core.storage.repository.WorkspaceRepository
import com.helix.core.workspace.FileScopePath
import com.helix.core.workspace.ScopeRootResolver
import com.helix.core.workspace.resolveFileScopePath
import com.hilex.app.APP_SCOPE_ID
import com.hilex.app.chat.SessionWorkspaceService
import com.hilex.app.files.SafManualFileBackend
import com.hilex.app.files.SharedStorageAccess

sealed interface ProjectDirectoryTarget {
    data class UnderParent(
        val reference: String,
    ) : ProjectDirectoryTarget

    data class Existing(
        val reference: String,
    ) : ProjectDirectoryTarget
}

sealed interface ProjectCreationResult {
    data class Created(
        val projectId: String,
        val reference: String,
    ) : ProjectCreationResult

    data class Matched(
        val project: com.helix.core.storage.entity.ProjectEntity,
    ) : ProjectCreationResult

    data class NeedsConfirmation(
        val confirmation: ProjectDirectoryConfirmation,
    ) : ProjectCreationResult
}

class ProjectDirectoryConfirmation internal constructor(
    val reference: String,
    internal val witness: String,
    internal val target: ProjectDirectoryTarget,
    internal val name: String,
)

fun projectFolderName(name: String): String? =
    name.trim().takeIf { leaf ->
        leaf.isNotEmpty() && leaf.length <= 120 && leaf.none { it == '/' || it == '\\' || it.isISOControl() } &&
            runCatching { FileScopePath("folder", leaf).relativePath == leaf }.getOrDefault(false)
    }

internal data class ProjectDirectoryIdentity(
    val witness: String,
    val actual: String,
    val local: String? = null,
) {
    fun matches(other: ProjectDirectoryIdentity): Boolean =
        actual == other.actual || (local != null && local == other.local)
}

internal class ProjectDirectoryAccess(
    val bind: (FileScopePath) -> FileScopePath,
    val identity: (FileScopePath) -> ProjectDirectoryIdentity,
    val sameLocation: (FileScopePath, FileScopePath) -> Boolean?,
    val child: (FileScopePath, Boolean) -> Pair<String, Boolean>,
)

internal fun projectDirectoryAccess(
    workspaces: WorkspaceRepository,
    sessions: SessionWorkspaceService,
    roots: ScopeRootResolver,
    saf: (String) -> SafManualFileBackend,
    localAlternative: (FileScopePath) -> String?,
    primaryLocation: (FileScopePath) -> FileScopePath? = { null },
): ProjectDirectoryAccess {
    fun localIdentity(path: FileScopePath): ProjectDirectoryIdentity {
        val local = resolveFileScopePath(path, roots)
        if (!SharedStorageAccess.isScope(path.scopeId)) {
            val witness = "path:${workspaces.directoryWitness(local)}"
            return ProjectDirectoryIdentity(witness, witness, witness)
        }
        val stat = android.system.Os.stat(local.toString())
        require(android.system.OsConstants.S_ISDIR(stat.st_mode)) { "PROJECT_DIRECTORY_NOT_FOLDER" }
        val location = path.toModelReference()
        // Compare observable changes during confirmation; only the volume and location survive reopen.
        return ProjectDirectoryIdentity("$location:${stat.st_dev}:${stat.st_ino}", location, location)
    }

    fun identify(path: FileScopePath): ProjectDirectoryIdentity {
        val workspace = workspaces.find(path.scopeId)
        require(path.scopeId != APP_SCOPE_ID && workspace?.ownership != "MANAGED") { "PROJECT_DIRECTORY_PRIVATE" }
        // For an already bound resource, verify its root witness before following the stored locator.
        if (workspace != null) sessions.bind(path.toModelReference())
        val source = sessions.source(path)
        require(source.scopeId != APP_SCOPE_ID)
        return if (source.scopeId.startsWith("saf-")) {
            val witness = saf(source.scopeId).directoryIdentity(source.relativePath)
            val alternative = localAlternative(source)?.let(FileScopePath::fromModelReference)
            val local = alternative?.toModelReference()
            ProjectDirectoryIdentity(
                witness,
                "document:${witness.substringBeforeLast(':')}",
                local,
            )
        } else {
            localIdentity(source)
        }
    }

    // Pin the selected leaf, not just a registered ancestor that currently contains it.
    fun bind(path: FileScopePath): FileScopePath =
        FileScopePath.fromModelReference(sessions.bindProject(sessions.source(path)))

    return ProjectDirectoryAccess(
        ::bind,
        ::identify,
        { a, b -> workspaces.sameProjectLocation(a, b, primaryLocation) },
    ) { path, allowCreate ->
        require(!path.isRoot)
        if (path.scopeId.startsWith("saf-")) {
            saf(path.scopeId).projectChild(path.relativePath, allowCreate)
        } else {
            require(SharedStorageAccess.isScope(path.scopeId))
            val local = resolveFileScopePath(path, roots)
            val missing =
                java.nio.file.Files
                    .notExists(local)
            if (missing) {
                check(allowCreate) { "PROJECT_DIRECTORY_CHANGED" }
                java.nio.file.Files
                    .createDirectory(local)
            }
            require(
                java.nio.file.Files
                    .isDirectory(local),
            ) { "PROJECT_DIRECTORY_NOT_FOLDER" }
            localIdentity(path).witness to missing
        }
    }
}

private fun WorkspaceRepository.sameProjectLocation(
    first: FileScopePath,
    second: FileScopePath,
    primaryLocation: (FileScopePath) -> FileScopePath?,
): Boolean? {
    fun locator(path: FileScopePath): FileScopePath {
        val resource = find(path.scopeId)?.takeUnless { it.ownership == "MANAGED" } ?: return path
        val root = FileScopePath.fromModelReference(resource.locator)
        return if (path.isRoot) root else root.below(path.relativePath)
    }

    val a = locator(first)
    val b = locator(second)
    if (a == b) return true
    val localA = if (SharedStorageAccess.isScope(a.scopeId)) a else primaryLocation(a)
    val localB = if (SharedStorageAccess.isScope(b.scopeId)) b else primaryLocation(b)
    return if (localA != null && localB != null) localA == localB else null
}
