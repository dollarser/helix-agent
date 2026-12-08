package com.hilex.app.application.tools

import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceLayout
import com.hilex.core.workspace.resolveFileScopePath
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/** Reverse only known agent PATH roots. Never canonicalize an untrusted path through symlinks. */
internal class AbsoluteFileToolPath(
    private val volumeRoots: () -> Map<String, Path>,
    private val primaryStorage: () -> Path,
    private val currentRoot: (FileScopePath) -> Path?,
) {
    fun bind(
        raw: String,
        directory: FileScopePath,
    ): FileScopePath {
        require(raw.startsWith('/') && raw.length <= 4096 && ".." !in raw.split('/'))
        val path = expandStorageAlias(Paths.get(raw).normalize())
        val volume = volumeRoots().entries.singleOrNull { path.startsWith(it.value) }
        if (volume != null) return target(path, volume.key, volume.value)
        val root = requireNotNull(currentRoot(directory)) { "No local filesystem root for this target" }
        require(path.startsWith(root)) { "Path is outside accessible storage" }
        return target(path, directory.scopeId, root)
    }

    private fun target(
        path: Path,
        scope: String,
        root: Path,
    ): FileScopePath {
        val relative = root.relativize(path).toString()
        val target = FileScopePath(scope, relative)
        require(target.relativePath == relative && relative.substringBefore('/') != WorkspaceLayout.HELIX)
        resolveFileScopePath(target, ScopeRootResolver { root })
        return target
    }

    private fun expandStorageAlias(path: Path): Path {
        val alias = storageAliases.firstOrNull(path::startsWith) ?: return path
        val primary = primaryStorage()
        require(Files.isSameFile(alias, primary))
        return primary.resolve(alias.relativize(path))
    }

    private companion object {
        // Recognize pasted spellings. Android supplies the actual volume and isSameFile verifies it.
        @android.annotation.SuppressLint("SdCardPath")
        val storageAliases =
            listOf("/sdcard", "/mnt/sdcard", "/storage/self/primary", "/storage/emulated/legacy").map {
                Paths.get(it)
            }
    }
}
