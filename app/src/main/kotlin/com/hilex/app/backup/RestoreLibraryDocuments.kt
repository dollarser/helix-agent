package com.hilex.app.backup

import com.hilex.core.storage.content.DocumentPendingCleanup
import com.hilex.core.storage.content.DocumentReadAccess
import com.hilex.core.storage.content.DocumentStorage
import com.hilex.core.storage.knowledge.isPostImageSlot
import com.hilex.core.storage.knowledge.isPostVideoSlot
import com.hilex.core.workspace.AtomicFileWriter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID

/** Journals owned publications and the prior source metadata for verified attachment repairs. */
internal class RestoreLibraryDocuments(
    private val target: DocumentStorage,
    private val journal: File,
) : DocumentStorage by target {
    override fun save(
        directory: String,
        name: String,
        bytes: ByteArray,
        previous: DocumentStorage.File?,
        mimeType: String,
    ): DocumentStorage.File {
        require(previous == null || directory == "sources") { "RESTORE_PUBLIC_REPLACEMENT_FORBIDDEN" }
        require(directory in setOf("notes", "sources") || directory.matches(Regex("originals/[A-Za-z0-9_-]{1,100}")))
        val token = "restore-${UUID.randomUUID()}"
        val slot = name.substringBefore('.')
        val extension =
            name
                .substringAfterLast('.', "bin")
                .filter(Char::isLetterOrDigit)
                .take(12)
                .ifEmpty { "bin" }
        val stableSlot =
            slot in (0..7).map(Int::toString) || slot == "public-page" || isPostImageSlot(slot) || isPostVideoSlot(slot)
        val ownedName =
            if (directory.startsWith("originals/") && stableSlot) {
                "$slot.$token.$extension"
            } else {
                "$token.$extension"
            }
        require(bytes.size <= 16 * 1024 * 1024)
        val replacement =
            if (previous == null) {
                emptyMap()
            } else {
                require(previous.bytes.size <= 4 * 1024 * 1024)
                AtomicFileWriter.writeAtomic(File(journal.parentFile, "$token.previous").toPath(), previous.bytes)
                mapOf("oldReference" to JsonPrimitive(previous.reference), "oldHash" to JsonPrimitive(previous.hash))
            }
        val item =
            JsonObject(
                mapOf(
                    "directory" to JsonPrimitive(directory),
                    "name" to JsonPrimitive(ownedName),
                    "sha256" to JsonPrimitive(DocumentStorage.hash(bytes)),
                ) + replacement,
            )
        val entries = read()
        require(entries.size < 1024)
        write(entries + item)
        val saved = target.save(directory, ownedName, bytes, previous, mimeType)
        val published =
            JsonObject(
                item + mapOf("reference" to JsonPrimitive(saved.reference), "actualName" to JsonPrimitive(saved.name)),
            )
        write(entries + published)
        return saved
    }

    override fun delete(previous: DocumentStorage.File): Unit = error("RESTORE_PUBLIC_DELETE_FORBIDDEN")

    fun rollback() {
        read().asReversed().forEach { item ->
            val directory = item.getValue("directory").jsonPrimitive.content
            val name = item.getValue("name").jsonPrimitive.content
            val hash = item.getValue("sha256").jsonPrimitive.content
            require(name.contains(Regex("restore-[a-f0-9-]{36}")))
            val entries = target.entries(directory)
            val reference = item["reference"]?.jsonPrimitive?.content
            val candidate = rollbackCandidate(entries, reference, item["actualName"]?.jsonPrimitive?.content, name)
            if (candidate != null) {
                val file = target.read(candidate.reference, 16 * 1024 * 1024)
                require(file.reference == candidate.reference && file.name == candidate.name && file.hash == hash) {
                    "RESTORE_PUBLIC_ROLLBACK_CONFLICT"
                }
                if ("oldReference" in item) {
                    val oldBytes = File(journal.parentFile, "${name.substringBefore('.')}.previous").readBytes()
                    require(DocumentStorage.hash(oldBytes) == item.getValue("oldHash").jsonPrimitive.content)
                    target.save(directory, "rollback-$name", oldBytes, previous = file)
                } else {
                    target.delete(file)
                }
            }
            if (candidate == null && "oldReference" in item) {
                val oldReference = item.getValue("oldReference").jsonPrimitive.content
                val restored =
                    entries.singleOrNull { it.reference == oldReference } ?: entries.singleOrNull {
                        DocumentPendingCleanup.matchesOwnedName("rollback-$name", it.name)
                    }
                val expected = item.getValue("oldHash").jsonPrimitive.content
                require(restored != null && target.read(restored.reference, 4 * 1024 * 1024).hash == expected) {
                    "RESTORE_PUBLIC_ROLLBACK_CONFLICT"
                }
            }
            if (reference == null) (target as? DocumentPendingCleanup)?.discardOwnedPending(directory, name)
        }
        if (journal.exists()) check(journal.delete())
    }

    private fun rollbackCandidate(
        entries: List<DocumentStorage.Entry>,
        reference: String?,
        actualName: String?,
        name: String,
    ): DocumentStorage.Entry? =
        if (reference != null) {
            entries.singleOrNull { it.reference == reference }.also {
                require(it == null || it.name == actualName) { "RESTORE_PUBLIC_ROLLBACK_CONFLICT" }
            }
        } else {
            val matches = entries.filter { DocumentPendingCleanup.matchesOwnedName(name, it.name) }
            require(matches.size <= 1) { "RESTORE_PUBLIC_ROLLBACK_CONFLICT" }
            matches.singleOrNull()
        }

    private fun write(entries: List<JsonObject>) {
        AtomicFileWriter.writeAtomic(journal.toPath(), JsonArray(entries).toString().toByteArray())
    }

    private fun read(): List<JsonObject> {
        if (!journal.exists()) return emptyList()
        require(journal.length() <= 1024 * 1024)
        val rows = Json.parseToJsonElement(journal.readText()) as JsonArray
        require(rows.size <= 1024)
        return rows.map { value ->
            (value as JsonObject).also {
                val replacement = if ("oldReference" in it) setOf("oldReference", "oldHash") else emptySet()
                val intent = setOf("directory", "name", "sha256") + replacement
                require(it.keys == intent || it.keys == intent + setOf("reference", "actualName"))
            }
        }
    }
}

internal class RestoreLibrarySource(
    private val descriptors: List<JsonObject>,
    private val members: Map<String, File>,
) : DocumentReadAccess {
    override fun list(directory: String): List<DocumentStorage.File> {
        val prefix = "$directory/"
        return descriptors
            .filter {
                val path = it.getValue("path").jsonPrimitive.content
                path.startsWith(prefix) && '/' !in path.removePrefix(prefix)
            }.map { read(it.getValue("path").jsonPrimitive.content, 16 * 1024 * 1024) }
    }

    override fun read(
        reference: String,
        maxBytes: Int,
    ): DocumentStorage.File {
        val descriptor = descriptors.single { it.getValue("path").jsonPrimitive.content == reference }
        val hash = descriptor.getValue("sha256").jsonPrimitive.content
        val file = members.getValue("blobs/$hash")
        require(file.length() <= minOf(maxBytes, 16 * 1024 * 1024))
        val bytes = file.readBytes()
        require(DocumentStorage.hash(bytes) == hash) { "BACKUP_HASH_INVALID" }
        return DocumentStorage.File(reference, reference.substringAfterLast('/'), bytes, hash)
    }
}
