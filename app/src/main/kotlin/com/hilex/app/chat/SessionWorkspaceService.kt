package com.hilex.app.chat

import com.hilex.app.files.SharedStorageAccess
import com.hilex.core.storage.entity.WorkspaceEntity
import com.hilex.core.storage.repository.WorkspaceRepository
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ScopeNotAvailable
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.resolveFileScopePath
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

private const val PROJECT_LOCATION = "project-location:"

private val WorkspaceEntity.isProjectLocation: Boolean
    get() = backend == "PATH" && witness?.startsWith(PROJECT_LOCATION) == true

/** Application boundary for user-selected resources. Registration does not grant tool permission. */
internal class SessionWorkspaceService(
    private val workspaces: WorkspaceRepository,
    private val roots: ScopeRootResolver,
    private val selectedRoots: ScopeRootResolver = roots,
    private val safIdentity: (FileScopePath) -> String,
) {
    /** A shared-storage project follows its selected volume and canonical directory location. */
    fun bindProject(path: FileScopePath): String {
        val selected = source(path)
        if (!SharedStorageAccess.isScope(selected.scopeId)) return bind(selected.toModelReference())
        val root = resolveFileScopePath(selected, selectedRoots)
        val resource =
            workspaces.register(
                "PATH",
                selected.toModelReference(),
                projectLocation(selected, root),
                System.currentTimeMillis(),
            )
        return FileScopePath(resource.id, "").toModelReference()
    }

    private fun projectLocation(
        path: FileScopePath,
        canonical: Path,
    ): String {
        require(SharedStorageAccess.isScope(path.scopeId)) { "Expected a shared storage volume" }
        requireAccessibleDirectory(canonical)
        return "$PROJECT_LOCATION${path.scopeId}:$canonical"
    }

    private fun requireAccessibleDirectory(path: Path) {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) || !Files.isReadable(path) ||
            !Files.isExecutable(path)
        ) {
            throw ScopeNotAvailable("Project directory is unavailable")
        }
    }

    fun bind(reference: String): String {
        val path = FileScopePath.fromModelReference(reference)
        require(path.scopeId != com.hilex.app.APP_SCOPE_ID) { "Internal storage is not a working directory" }
        if (workspaces.find(path.scopeId) != null) {
            val resource = requireNotNull(workspaces.find(path.scopeId))
            if (resource.ownership != "MANAGED") {
                require(FileScopePath.fromModelReference(resource.locator).scopeId != com.hilex.app.APP_SCOPE_ID) {
                    "Internal storage is not a working directory"
                }
            }
            if (resource.backend == "PATH") {
                val root = resolveRoot(path.scopeId)
                val directory = resolveFileScopePath(path, ScopeRootResolver { root })
                if (resource.isProjectLocation) {
                    requireAccessibleDirectory(
                        directory,
                    )
                } else {
                    workspaces.directoryWitness(directory)
                }
            } else {
                safIdentity(source(path))
            }
            return path.toModelReference()
        }
        val saf = path.scopeId.startsWith("saf-")
        val witness =
            if (saf) {
                safIdentity(
                    path,
                )
            } else {
                workspaces.directoryWitness(resolveFileScopePath(path, selectedRoots))
            }
        val resource =
            workspaces.register(
                if (saf) "SAF" else "PATH",
                path.toModelReference(),
                witness,
                System.currentTimeMillis(),
                identityLocator =
                    if (saf) {
                        witness
                    } else {
                        resolveFileScopePath(
                            path,
                            selectedRoots,
                        ).toRealPath().toString()
                    },
            )
        return FileScopePath(resource.id, "").toModelReference()
    }

    @Suppress("ReturnCount") // Direct, managed and external backends resolve independently.
    fun resolveRoot(scopeId: String): Path {
        val resource = workspaces.find(scopeId) ?: return roots.resolveRoot(scopeId)
        require(resource.availability == "READY") { "Workspace unavailable; explicit rebind required" }
        if (resource.backend !=
            "PATH"
        ) {
            throw ScopeNotAvailable("This workspace backend does not provide a local filesystem directory")
        }
        if (resource.ownership == "MANAGED") return workspaces.managedDirectory(scopeId)
        return verify(resource.id) {
            val locator = FileScopePath.fromModelReference(resource.locator)
            val root = resolveFileScopePath(locator, selectedRoots)
            val witness =
                if (resource.isProjectLocation) {
                    projectLocation(
                        locator,
                        root,
                    )
                } else {
                    workspaces.directoryWitness(root)
                }
            require(witness == resource.witness) { "Workspace identity changed" }
            root
        }
    }

    /** A live SAF binding is not a POSIX root; a broken binding must not silently fall through. */
    fun currentFileRoot(directory: FileScopePath): Path? {
        if (directory.scopeId.startsWith("saf-") || workspaces.find(directory.scopeId)?.backend == "SAF") {
            safIdentity(source(directory))
            return null
        }
        return resolveRoot(directory.scopeId)
    }

    /** A verified volume-relative identity for comparing a workspace target and a volume target. */
    fun sharedFileIdentity(path: FileScopePath): FileScopePath? {
        val resource = workspaces.find(path.scopeId)
        if (resource != null && (resource.backend != "PATH" || resource.ownership != "EXTERNAL")) return null
        return source(path).takeIf { SharedStorageAccess.isScope(it.scopeId) }?.also {
            resolveFileScopePath(it, selectedRoots)
        }
    }

    /** SAF keeps the same document-tree adapter and live grants; never manufacture a POSIX path. */
    @Suppress("ReturnCount") // Managed and direct sources do not require external translation.
    fun source(path: FileScopePath): FileScopePath {
        val resource = workspaces.find(path.scopeId) ?: return path
        require(resource.availability == "READY") { "Workspace unavailable" }
        if (resource.ownership == "MANAGED") return path
        val root = FileScopePath.fromModelReference(resource.locator)
        when (resource.backend) {
            "SAF" -> {
                verify(
                    resource.id,
                ) { require(safIdentity(root) == resource.witness) { "Workspace document changed" } }
            }

            "PATH" -> {
                resolveFileScopePath(path, ScopeRootResolver { resolveRoot(resource.id) })
            }

            else -> {
                throw ScopeNotAvailable("Unsupported workspace backend")
            }
        }
        val relative = listOf(root.relativePath, path.relativePath).filter(String::isNotEmpty).joinToString("/")
        return FileScopePath(root.scopeId, relative)
    }

    // Record observed loss; every failure is rethrown, never treated as success.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun <T> verify(
        id: String,
        operation: () -> T,
    ): T =
        try {
            operation()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            workspaces.markUnavailable(id)
            throw ScopeNotAvailable("Workspace unavailable; select the source again to bind a new resource")
        }
}
