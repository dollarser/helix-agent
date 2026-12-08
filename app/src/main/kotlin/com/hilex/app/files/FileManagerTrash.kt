package com.hilex.app.files

import com.hilex.app.R
import com.hilex.app.files.FileManagerService.FileOpResult
import com.hilex.app.files.FileManagerService.TrashEntryView
import com.hilex.app.files.FileManagerService.TrashIdentity
import com.hilex.app.files.FileManagerService.TrashPage
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ListResult
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.WorkspaceLayout
import java.io.FileNotFoundException
import java.nio.file.FileAlreadyExistsException

/** Workspace recycle-bin queries and explicit recovery/purge; not shared-storage deletion. */
internal class FileManagerTrash(
    private val store: WorkspaceArtifactStore,
    private val workspaceScopeId: String,
    private val directoryTrash: ManualWorkspaceTrash,
    private val strings: (Int, Array<out Any>) -> String,
    private val scopeAvailable: (String, Boolean) -> Boolean,
) {
    private fun loc(id: Int): String = strings(id, emptyArray())

    fun snapshot(
        scopeId: String,
        checkpoint: () -> Unit,
    ): List<TrashIdentity> {
        val names = names(scopeId, Int.MAX_VALUE, 0, checkpoint)
        return names.entries.mapNotNull {
            checkpoint()
            identity(scopeId, it)
        }
    }

    fun page(
        scopeId: String,
        page: Int,
        checkpoint: () -> Unit,
    ): TrashPage {
        require(page >= 0)
        val names = names(scopeId, PAGE_SIZE, page.toLong() * PAGE_SIZE, checkpoint)
        val entries =
            names.entries.mapNotNull { name ->
                checkpoint()
                val id = identity(scopeId, name) ?: return@mapNotNull null
                metadata(scopeId, id)
            }
        return TrashPage(entries, names.truncated)
    }

    private fun metadata(
        scopeId: String,
        id: TrashIdentity,
    ): TrashEntryView? {
        val ref = FileScopePath(scopeId, "${WorkspaceLayout.TRASH}/${id.entryName}")
        return try {
            val info = store.stat(ref)
            if (info.exists) TrashEntryView(id, info.sizeBytes, info.isDirectory) else null
        } catch (_: com.hilex.core.workspace.SymlinkInPath) {
            TrashEntryView(id, null)
        } catch (_: com.hilex.core.workspace.SymlinkEscapesRoot) {
            TrashEntryView(id, null)
        }
    }

    private fun names(
        scopeId: String,
        limit: Int,
        offset: Long,
        checkpoint: () -> Unit,
    ): ListResult {
        check(scopeAvailable(scopeId, false)) { loc(R.string.files_workspace_unavailable) }
        val trash = FileScopePath(scopeId, WorkspaceLayout.TRASH)
        if (!store.stat(trash).exists) return ListResult(emptyList(), false)
        return store.listDir(trash, limit, offset, checkpoint)
    }

    private fun identity(
        scopeId: String,
        name: String,
    ): TrashIdentity? {
        val original = decodeTrashEntryName(name) ?: return null
        val canonical =
            try {
                FileScopePath(scopeId, original).relativePath
            } catch (_: IllegalArgumentException) {
                null
            }
        return TrashIdentity(name, original).takeIf {
            canonical == original && '/' !in name &&
                WorkspaceLayout.regionOf(original) != null
        }
    }

    /**
     * Restores a trash entry to its original path. [FileOpResult.Conflict] when the original path
     * is now occupied (the entry stays in the trash) — the user resolves it (skip/rename/overwrite).
     */
    @Suppress("TooGenericExceptionCaught", "SwallowedException") // I/O failure maps to a fail-closed FileOpResult
    fun restore(
        scopeId: String,
        entryName: String,
    ): FileOpResult {
        return try {
            check(scopeAvailable(scopeId, true)) { loc(R.string.files_workspace_unavailable) }
            val id = requireNotNull(identity(scopeId, entryName))
            val ref = FileScopePath(scopeId, "${WorkspaceLayout.TRASH}/${id.entryName}")
            if (scopeId == workspaceScopeId && directoryTrash.isDirectory(ref.relativePath)) {
                val original = id.originalRelativePath
                directoryTrash.restore(entryName, original)
                return FileOpResult.Ok(original, false)
            }
            val out = store.restoreFromTrash(ref)
            FileOpResult.Ok(out.restoredRelativePath, overwritten = false)
        } catch (e: FileAlreadyExistsException) {
            FileOpResult.Conflict
        } catch (e: FileNotFoundException) {
            FileOpResult.NotFound(loc(R.string.files_error_trash_entry_missing))
        } catch (e: Exception) {
            FileOpResult.Error(e.message ?: loc(R.string.files_error_restore_failed))
        }
    }

    /** Permanently deletes ONE trash entry (the physical-empty half). */
    @Suppress("TooGenericExceptionCaught", "SwallowedException") // I/O failure maps to a fail-closed FileOpResult
    fun purge(
        scopeId: String,
        entryName: String,
    ): FileOpResult {
        return try {
            check(scopeAvailable(scopeId, true)) { loc(R.string.files_workspace_unavailable) }
            val id = requireNotNull(identity(scopeId, entryName))
            val ref = FileScopePath(scopeId, "${WorkspaceLayout.TRASH}/${id.entryName}")
            if (scopeId == workspaceScopeId && directoryTrash.isDirectory(ref.relativePath)) {
                directoryTrash.purge(entryName)
                return FileOpResult.Ok(ref.relativePath, false)
            }
            store.deleteTrashEntry(ref)
            FileOpResult.Ok(ref.relativePath, overwritten = false)
        } catch (e: FileNotFoundException) {
            FileOpResult.NotFound(loc(R.string.files_error_trash_entry_missing))
        } catch (e: Exception) {
            FileOpResult.Error(e.message ?: loc(R.string.files_error_purge_failed))
        }
    }

    companion object {
        const val PAGE_SIZE = 50
    }
}

// --- Trash-entry name decoding (the exact inverse of the store's `encodeTrashPath`) ---

private fun decodeTrashEntryName(entryName: String): String? {
    val match = WorkspaceArtifactStore.TRASH_ENTRY_NAME.matchEntire(entryName) ?: return null
    return decodeTrashPath(match.groupValues[3])
}

private fun decodeTrashPath(encoded: String): String? {
    val out = StringBuilder(encoded.length)
    var i = 0
    while (i < encoded.length) {
        val c = encoded[i]
        if (c != '%') {
            out.append(c)
            i++
            continue
        }
        val decoded =
            when {
                i + 2 >= encoded.length -> null
                else -> decodeEscape(encoded, i)
            } ?: return null
        out.append(decoded)
        i += 3
    }
    return out.toString()
}

private fun decodeEscape(
    encoded: String,
    at: Int,
): Char? =
    when (encoded.substring(at + 1, at + 3)) {
        "25" -> '%'
        "2F" -> '/'
        else -> null
    }
