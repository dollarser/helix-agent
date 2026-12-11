package com.hilex.core.storage.repository

import com.hilex.core.storage.content.BinaryContentStaging
import com.hilex.core.storage.content.ContentRef
import com.hilex.core.storage.content.FileContentStore
import com.hilex.core.storage.dao.DocumentSnapshotDao
import com.hilex.core.storage.entity.DocumentSnapshotEntity
import java.io.File
import java.io.InputStream
import java.util.UUID

/** Immutable, session-owned source bytes; no process-local map is an authority. */
class DocumentSnapshotRepository(
    private val dao: DocumentSnapshotDao,
    private val content: FileContentStore,
    private val transaction: (() -> Unit) -> Unit,
) {
    class Unavailable(
        val code: String,
    ) : java.io.IOException(code)

    fun create(
        session: String,
        path: String,
        open: (String) -> InputStream,
        checkActive: () -> Unit,
    ): DocumentSnapshotEntity {
        require(session.isNotBlank() && path.startsWith("scope:"))
        val format = path.substringAfterLast('.', "").lowercase()
        if (format !in setOf("pdf", "docx", "ppt", "pptx")) throw Unavailable("UNSUPPORTED_FORMAT")
        checkActive()
        return content.stageBinary().use { staged ->
            // Open, read, copy, close and verification can all block on a SAF provider. None may
            // hold publication; closing the source must also succeed before a reference is committed.
            checkActive() // Stage allocation may have waited for another publisher.
            open(path).use { input ->
                try {
                    staged.copyFrom(input, MAX_BYTES, checkActive)
                } catch (_: BinaryContentStaging.LimitExceeded) {
                    throw Unavailable("RESOURCE_LIMIT")
                }
            }
            validateMagic(staged.file, format)
            staged.publish(checkActive) { ref ->
                val entity =
                    DocumentSnapshotEntity(UUID.randomUUID().toString(), session, path, format, ref.toStorageString())
                transaction { dao.insert(entity) }
                entity
            }
        }
    }

    private fun validateMagic(
        file: File,
        format: String,
    ) {
        val expected =
            when (format) {
                "pdf" -> "%PDF-".toByteArray(Charsets.US_ASCII)
                "docx", "pptx" -> byteArrayOf(80, 75, 3, 4)
                "ppt" -> byteArrayOf(-48, -49, 17, -32, -95, -79, 26, -31)
                else -> throw Unavailable("UNSUPPORTED_FORMAT")
            }
        val prefix = ByteArray(expected.size)
        val count = file.inputStream().use { it.read(prefix) }
        if (count != expected.size || !prefix.contentEquals(expected)) throw Unavailable("UNSUPPORTED_FORMAT")
    }

    fun resolve(
        session: String,
        reference: String,
        open: (String) -> InputStream,
        checkActive: () -> Unit,
    ): DocumentSnapshotEntity {
        checkActive()
        val entity = dao.find(session, reference) ?: throw Unavailable("REF_EXPIRED")
        // Revalidate the current source backend/grant; never use cached content as a bearer grant.
        open(entity.sourcePath).use { }
        // The parser obtains the body through file(), which verifies it at handoff.
        checkActive()
        return entity
    }

    fun file(
        session: String,
        reference: String,
        checkActive: () -> Unit,
    ): File {
        val entity = dao.find(session, reference) ?: throw Unavailable("REF_EXPIRED")
        return try {
            content.verifiedBinary(ContentRef.parse(entity.contentRef), MAX_BYTES, checkActive)
        } catch (
            _: IllegalArgumentException,
        ) {
            throw Unavailable("REF_EXPIRED")
        }
    }

    companion object {
        const val MAX_BYTES = 20L * 1024 * 1024
    }
}
