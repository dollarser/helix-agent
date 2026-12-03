package com.hilex.app.application.tools

import com.helix.core.workspace.FileScopePath
import com.hilex.app.files.SharedStorageAccess
import java.util.concurrent.CancellationException

/** Comparison only: never replace a request's execution, audit or approval binding with its volume alias. */
class BoundFileIdentity(
    /** Project a live, witnessed PATH binding to its shared volume; null for other backends. */
    private val sharedPath: (FileScopePath) -> FileScopePath? = { null },
) {
    internal fun sameFile(
        left: FileScopePath,
        right: FileScopePath,
    ): Boolean = compare(left, right) { a, b -> a == b }

    internal fun contains(
        directory: FileScopePath,
        path: FileScopePath,
    ): Boolean =
        compare(directory, path) { root, child ->
            val inside = root.isRoot || child == root || child.relativePath.startsWith("${root.relativePath}/")
            root.scopeId == child.scopeId && inside
        }

    private inline fun compare(
        left: FileScopePath,
        right: FileScopePath,
        relation: (FileScopePath, FileScopePath) -> Boolean,
    ): Boolean {
        if (left.scopeId == right.scopeId) return relation(left, right)
        val a = volumePath(left)
        return a != null && volumePath(right)?.let { b -> relation(a, b) } == true
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException") // An unavailable binding cannot prove equivalence.
    private fun volumePath(path: FileScopePath): FileScopePath? =
        try {
            sharedPath(path)?.takeIf { SharedStorageAccess.isScope(it.scopeId) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
}
