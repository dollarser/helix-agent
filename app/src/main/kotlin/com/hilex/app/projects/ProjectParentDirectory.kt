package com.hilex.app.projects

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.hilex.app.AppContainer
import com.hilex.app.files.SafManualFileBackend
import com.hilex.app.files.SharedStorageAccess
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.resolveFileScopePath
import java.nio.file.Files

internal data class ProjectDirectoryDisplay(
    val label: String,
    val location: String?,
)

/** A default location is a preference, not an authorization. All operations run on IO. */
@Suppress("TooManyFunctions") // UI operations share one preference and authority boundary.
internal class ProjectParentDirectory(
    context: Context,
    private val container: AppContainer,
) {
    private val prefs = context.getSharedPreferences("project-parent-directory", Context.MODE_PRIVATE)
    private val publicRoot = PublicHelixRoot(context, container)
    private val resolver = context.contentResolver
    private val shared = SharedStorageAccess(context)
    private val store get() = container.featureFiles.grantStore

    fun root(write: Boolean = true) = publicRoot.access("", write)

    fun rootReference() = publicRoot.rootReference()

    fun rootPickerStart() = publicRoot.rootPickerStart()

    fun confirmRoot(result: Intent) = publicRoot.confirmRoot(result)

    fun rootRelative(result: Intent) = publicRoot.rootRelative(result)

    fun defaultReference(): String =
        prefs.getString("reference", null) ?: FileScopePath
            .fromModelReference(rootReference())
            .below(prefs.getString("rootRelative", null) ?: "Projects")
            .toModelReference()

    fun defaultLabel(): String = prefs.getString("label", null) ?: "$ROOT_PATH/Projects"

    fun displayDirectory(reference: String): ProjectDirectoryDisplay? =
        available {
            val path = FileScopePath.fromModelReference(reference)
            val text = container.fileManager.directoryClipboardText(path)
            val label = text?.takeIf { it.startsWith('/') } ?: location(source(path)).label
            ProjectDirectoryDisplay(label, text)
        }

    fun isInRoot(reference: String?): Boolean =
        relativeToRoot(source(FileScopePath.fromModelReference(reference ?: defaultReference()))) != null

    fun needsRoot(
        reference: String?,
        write: Boolean = true,
    ): Boolean {
        val path = FileScopePath.fromModelReference(reference ?: defaultReference())
        val source = source(path)
        val relative =
            relativeToRoot(source)
                ?: return SharedStorageAccess.isScope(source.scopeId) &&
                    !(if (write) shared.isWritable() else shared.isGranted())
        return publicRoot.access(relative, write) == null
    }

    /** Read the durable locator without touching the backend or marking a workspace unavailable. */
    private fun source(path: FileScopePath): FileScopePath {
        val record =
            container.storage.workspaces
                .find(path.scopeId)
                ?.takeUnless { it.ownership == "MANAGED" } ?: return path
        return FileScopePath.fromModelReference(record.locator).below(path.relativePath)
    }

    @Suppress("ReturnCount") // Only known public-storage identities map to this root.
    private fun relativeToRoot(path: FileScopePath): String? {
        val location =
            when (path.scopeId) {
                SharedStorageAccess.SCOPE_ID -> {
                    path.relativePath
                }

                FileScopePath.fromModelReference(rootReference()).scopeId -> {
                    return path.relativePath
                }

                else -> {
                    val tree = store.find(path.scopeId)?.treeUri?.toUri() ?: return null
                    if (tree.authority != LOCAL_DOCUMENTS) return null
                    val id = DocumentsContract.getTreeDocumentId(tree)
                    if (!id.startsWith("primary:")) return null
                    listOf(id.removePrefix("primary:"), path.relativePath).filter(String::isNotEmpty).joinToString("/")
                }
            }
        return when {
            location == ROOT_PATH -> ""
            location.startsWith("$ROOT_PATH/") -> location.removePrefix("$ROOT_PATH/")
            else -> null
        }
    }

    private fun rootLocation(
        relative: String,
        write: Boolean = true,
    ): ProjectParentLocation =
        requireNotNull(publicRoot.access(relative, write)) { "Project folder access is required" }

    fun withinRoot(
        relative: String,
        write: Boolean = false,
    ): ProjectParentLocation =
        rootLocation(relative, write).also {
            verify(it, write)
        }

    fun current(): ProjectParentLocation? = available { resolveDefault(prepare = false) }

    fun prepare(expectedDefault: String = defaultReference()): ProjectParentLocation {
        check(defaultReference() == expectedDefault) { "Project parent changed" }
        return resolveDefault(prepare = true)
    }

    private fun resolveDefault(prepare: Boolean): ProjectParentLocation {
        val outside = prefs.getString("reference", null)
        if (outside != null) return location(FileScopePath.fromModelReference(outside)).also { verify(it, true) }
        val selected = prefs.getString("rootRelative", null)
        val parent = rootLocation(selected ?: "Projects")
        if (selected == null && prepare) createDefault(FileScopePath.fromModelReference(parent.reference))
        if (selected != null || prepare) verify(parent, true)
        return parent
    }

    /** Only the built-in default may create missing segments, only during explicit project creation. */
    private fun createDefault(path: FileScopePath) {
        if (path.isRoot) return // An existing Projects subtree grant covers this operation, not Helix itself.
        var cursor = FileScopePath(path.scopeId, "")
        for (part in path.relativePath.split('/')) {
            cursor = cursor.below(part)
            if (cursor.scopeId == SharedStorageAccess.SCOPE_ID) {
                check(shared.isWritable())
                val local = resolveFileScopePath(cursor, ScopeRootResolver(shared::resolveRoot))
                if (Files.notExists(local)) Files.createDirectory(local)
                check(Files.isDirectory(local))
            } else {
                backend(cursor).projectChild(cursor.relativePath, true)
            }
        }
    }

    fun pickerStart(): Uri {
        val path = current()?.reference?.let(FileScopePath::fromModelReference)
        val tree = path?.let { store.find(it.scopeId) }?.treeUri?.toUri()
        if (tree == null || path == null) return rootPickerStart()
        val id = DocumentsContract.getTreeDocumentId(tree)
        return if (path.isRoot || tree.authority != LOCAL_DOCUMENTS) {
            DocumentsContract.buildDocumentUriUsingTree(tree, id)
        } else {
            val separator = if (id.endsWith(':')) "" else "/"
            DocumentsContract.buildDocumentUriUsingTree(tree, "$id$separator${path.relativePath}")
        }
    }

    fun choose(reference: String): ProjectParentLocation {
        val path = source(FileScopePath.fromModelReference(reference))
        val relative = relativeToRoot(path)
        return (if (relative == null) location(path) else rootLocation(relative)).also {
            verify(it, true)
            save(it, relative)
        }
    }

    fun confirm(result: Intent): ProjectParentLocation = fromPicker(result, true).also { save(it, null) }

    fun confirmExisting(result: Intent): ProjectParentLocation = fromPicker(result, false)

    /** Explicit DocumentsUI selection uses document identity even when shared storage is writable. */
    private fun fromPicker(
        result: Intent,
        write: Boolean,
    ): ProjectParentLocation {
        val covered = rootRelative(result)?.let { publicRoot.access(it, write) }
        if (covered != null && FileScopePath.fromModelReference(covered.reference).scopeId.startsWith("saf-")) {
            verify(covered, write)
            return covered
        }
        return location(publicRoot.register(result, write))
    }

    @SuppressLint("UseKtx") // A failed commit must not be reported as a saved preference.
    private fun save(parent: ProjectParentLocation, relative: String?) {
        check(
            prefs
                .edit()
                .putString("reference", parent.reference.takeIf { relative == null })
                .putString("rootRelative", relative)
                .putString("label", parent.label)
                .commit(),
        )
    }

    private fun location(path: FileScopePath): ProjectParentLocation {
        if (SharedStorageAccess.isScope(path.scopeId)) {
            val volume = shared.directories().single { it.scopeId == path.scopeId }
            val label = listOf(volume.displayName, path.relativePath).filter(String::isNotEmpty).joinToString("/")
            return ProjectParentLocation(
                path.toModelReference(),
                if (path.isRoot) volume.displayName else path.name,
                label,
            )
        }
        val grant = requireNotNull(store.find(path.scopeId))
        val uri = grant.treeUri.toUri()
        val name = if (path.isRoot) grant.displayName else path.name
        val rootLabel =
            if (uri.authority == LOCAL_DOCUMENTS) {
                projectParentLabel(DocumentsContract.getTreeDocumentId(uri), grant.displayName)
            } else {
                grant.displayName
            }
        return ProjectParentLocation(
            path.toModelReference(),
            name,
            listOf(rootLabel, path.relativePath).filter(String::isNotEmpty).joinToString("/"),
        )
    }

    private fun backend(path: FileScopePath) = SafManualFileBackend(resolver, store, container.safTree, path.scopeId)

    private fun verify(
        location: ProjectParentLocation,
        write: Boolean,
    ) {
        val path = FileScopePath.fromModelReference(location.reference)
        if (SharedStorageAccess.isScope(path.scopeId)) {
            val local = resolveFileScopePath(path, ScopeRootResolver(shared::resolveRoot))
            check(Files.isDirectory(local) && (!write || (shared.isWritable() && Files.isWritable(local))))
        } else {
            backend(path).verifyProjectParent(path.relativePath, write)
        }
    }
}

internal fun projectParentLabel(
    documentId: String,
    fallback: String,
): String {
    val volume = documentId.substringBefore(':', "")
    val relative = documentId.substringAfter(':', "")
    return when {
        volume.isBlank() || relative.isBlank() || documentId.any(Char::isISOControl) -> fallback
        volume == "primary" -> relative
        else -> "$volume:$relative"
    }
}
