package com.helix.app.knowledge

import com.helix.core.storage.content.DocumentReadAccess
import com.helix.core.storage.content.DocumentStorage
import com.helix.core.workspace.FileScopePath
import com.helix.core.workspace.ScopeRootResolver
import com.helix.core.workspace.resolveFileScopePath
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Reads only the library under a verified public root. Missing folders are never created. */
internal class DirectLibraryRestore(
    private val root: Path,
) : DocumentReadAccess {
    private val observed = mutableSetOf<String>()

    private fun path(relative: String) =
        resolveFileScopePath(FileScopePath("library-restore", "library/$relative"), ScopeRootResolver { root })

    override fun list(directory: String): List<DocumentStorage.File> {
        require(directory in setOf("notes", "sources") || directory.matches(Regex("originals/[A-Za-z0-9_-]{1,100}")))
        val folder = path(directory)
        if (Files.notExists(folder, NOFOLLOW_LINKS)) return emptyList()
        var total = 0L
        return Files.newDirectoryStream(folder).use { entries ->
            buildList {
                for (file in entries) {
                    require(size < 1024)
                    val reference = "$directory/${file.fileName}"
                    observed.add(reference)
                    val entry = read(reference, 16 * 1024 * 1024)
                    total += entry.bytes.size
                    require(total <= 64 * 1024 * 1024)
                    add(entry)
                }
            }
        }
    }

    override fun read(
        reference: String,
        maxBytes: Int,
    ): DocumentStorage.File {
        require(reference in observed)
        val file = path(reference)
        require(Files.isRegularFile(file, NOFOLLOW_LINKS))
        val bytes = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readLibraryBytes(maxBytes) }
        return DocumentStorage.File(reference, file.fileName.toString(), bytes, DocumentStorage.hash(bytes))
    }
}

internal fun InputStream.readLibraryBytes(maxBytes: Int): ByteArray {
    require(maxBytes in 1..16 * 1024 * 1024)
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(output.size() + count <= maxBytes)
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}
