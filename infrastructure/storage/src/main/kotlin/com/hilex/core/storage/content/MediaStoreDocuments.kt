package com.hilex.core.storage.content

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.hilex.core.workspace.AtomicFileWriter
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.util.Properties

/** Fixed shared Downloads placement. Pending rows + a private recovery receipt preserve prior content. */
@Suppress("TooManyFunctions", "TooGenericExceptionCaught") // One platform storage/publication boundary.
class MediaStoreDocuments(
    context: Context,
    namespace: String,
) : DocumentStorage,
    DocumentVideoAccess,
    DocumentDraftRecovery,
    DocumentPendingCleanup,
    DocumentShareAccess {
    private val resolver = context.contentResolver
    private val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val videoStaging = context.cacheDir
    private val owner = context.packageName
    private val legacyRoot: String
    private val root: String
    private val receipt: java.nio.file.Path
    private val namespaceLock: Any
    private val conflicts get() = receipt.resolveSibling(receipt.fileName.toString() + ".drafts")

    init {
        require(namespace.matches(Regex("[A-Za-z0-9_.-]{1,160}")) && namespace !in setOf(".", ".."))
        root = "Documents/Hilex/$namespace/"
        legacyRoot = "Documents/Helix/$namespace/"
        receipt = java.io.File(context.noBackupFilesDir, "document-publication/$namespace.properties").toPath()
        namespaceLock = locks.computeIfAbsent(receipt) { Any() }
    }

    override fun list(directory: String): List<DocumentStorage.File> = listDocuments(directory, null)

    override fun candidates(
        directory: String,
        include: (String, ByteArray, Int) -> Boolean,
    ): List<DocumentStorage.File> = listDocuments(directory, include)

    private fun listDocuments(
        directory: String,
        include: ((String, ByteArray, Int) -> Boolean)?,
    ): List<DocumentStorage.File> =
        operation {
            var total = 0L
            listEntries(directory).mapNotNull { entry ->
                val before = total
                readIfPresent(entry.reference, MAX_TEXT_BYTES, include = include, checkSize = { size ->
                    total = before + size
                    check(total <= MAX_CATALOG_BYTES) { "DOCUMENT_CATALOG_SIZE_LIMIT" }
                })
            }
        }

    override fun references(directory: String): List<String> = entries(directory).map { it.reference }

    override fun entries(directory: String): List<DocumentStorage.Entry> = operation { listEntries(directory) }

    private fun listEntries(directory: String): List<DocumentStorage.Entry> {
        recover()
        val relative = directory(directory)
        val unpublished = draftRecords().map { it.second.getProperty("new") }.toSet()
        return requireNotNull(
            resolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH} IN (?, ?) AND " +
                    "${MediaStore.MediaColumns.IS_PENDING} = 0 AND " +
                    "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?",
                arrayOf(relative, legacyDirectory(relative), owner),
                "${MediaStore.MediaColumns._ID} ASC",
            ),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    check(size < MAX_FILES) { "DOCUMENT_CATALOG_LIMIT" }
                    val id = cursor.getLong(0).toString()
                    if (id !in unpublished) add(DocumentStorage.Entry(id, cursor.getString(1)))
                }
            }
        }
    }

    override fun read(
        reference: String,
        maxBytes: Int,
    ): DocumentStorage.File = operation { readFile(reference, maxBytes) }

    private fun readFile(
        reference: String,
        maxBytes: Int,
        expectedDirectory: String? = null,
    ): DocumentStorage.File = requireNotNull(readCandidate(reference, maxBytes, expectedDirectory, null) {})

    private fun readCandidate(
        reference: String,
        maxBytes: Int,
        expectedDirectory: String?,
        include: ((String, ByteArray, Int) -> Boolean)?,
        checkSize: (Int) -> Unit,
    ): DocumentStorage.File? {
        require(maxBytes in 1..MAX_FILE_BYTES)
        val uri = uri(reference)
        val name = metadata(uri, expectedDirectory).first
        val bytes =
            requireNotNull(resolver.openInputStream(uri)).use { input ->
                input.readDocumentBytes(
                    include?.let { test ->
                        { prefix, count -> test(name, prefix, count) }
                    },
                ) { size ->
                    if (size > maxBytes) throw RowConflict(reference, "DOCUMENT_SIZE_LIMIT")
                    checkSize(size)
                }
            } ?: return null
        return DocumentStorage.File(reference, name, bytes, DocumentStorage.hash(bytes))
    }

    override fun save(
        directory: String,
        name: String,
        bytes: ByteArray,
        previous: DocumentStorage.File?,
        mimeType: String,
    ): DocumentStorage.File =
        operation {
            recover()
            require(bytes.size <= MAX_FILE_BYTES)
            val values = values(directory, name, mimeType)
            previous?.let {
                check(readFile(it.reference, MAX_FILE_BYTES).hash == it.hash) { "DOCUMENT_CONFLICT_RELOAD" }
            }
            val target = requireNotNull(resolver.insert(collection, values)) { "DOCUMENT_CREATE_FAILED" }
            val reference = ContentUris.parseId(target).toString()
            var prepared = false
            try {
                requireNotNull(resolver.openOutputStream(target, "w")).use { it.write(bytes) }
                val written = readFile(reference, MAX_FILE_BYTES)
                check(written.bytes.contentEquals(bytes)) { "DOCUMENT_WRITE_UNVERIFIED" }
                val record =
                    Properties().apply {
                        setProperty("format", "1")
                        setProperty("new", reference)
                        setProperty("hash", written.hash)
                        setProperty("old", previous?.reference.orEmpty())
                        setProperty("oldHash", previous?.hash.orEmpty())
                    }
                Files.createDirectories(receipt.parent)
                val output = ByteArrayOutputStream().also { record.store(it, null) }
                AtomicFileWriter.writeAtomicBytes(receipt, output.toByteArray())
                prepared = true
                recover()
                check(draftRecords().none { it.second.getProperty("new") == reference }) { "DOCUMENT_CONFLICT_RELOAD" }
                readFile(reference, MAX_FILE_BYTES)
            } catch (failure: Exception) {
                if (!prepared) {
                    try {
                        if (metadata(target).second) resolver.delete(target, null, null)
                    } catch (cleanup: Exception) {
                        failure.addSuppressed(cleanup)
                    }
                }
                throw failure
            }
        }

    private fun values(
        directory: String,
        name: String,
        mimeType: String,
    ): ContentValues {
        require(
            name.isNotBlank() && name.length <= 200 && name.none { it == '/' || it == '\\' || it.isISOControl() },
        )
        val validMime = mimeType.length <= 200 && mimeType.matches(MIME_TYPE)
        require(validMime)
        return ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.RELATIVE_PATH, directory(directory))
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
    }

    override fun saveVideo(
        directory: String,
        input: InputStream,
    ): String {
        require(VIDEO_DIRECTORY.matches(directory))
        val stage = Files.createTempFile(videoStaging.toPath(), "post-video-", ".tmp")
        try {
            val hash = Files.newOutputStream(stage).use { input.copyVideo(it) }
            operation {
                if (videoEntry(directory, hash) == null) {
                    val name = "video-$hash.bin"
                    val target =
                        requireNotNull(resolver.insert(collection, values(directory, name, "application/octet-stream")))
                    try {
                        requireNotNull(resolver.openOutputStream(target, "w")).use { output ->
                            Files.newInputStream(stage).use { check(it.copyVideo(output) == hash) }
                        }
                        check(metadata(target, directory(directory)) == (name to true))
                        check(requireNotNull(resolver.openInputStream(target)).use { it.copyVideo() } == hash)
                        val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                        check(resolver.update(target, publish, null, null) == 1) { "DOCUMENT_WRITE_UNVERIFIED" }
                        check(
                            requireNotNull(videoEntry(directory, hash)).reference ==
                                ContentUris.parseId(target).toString(),
                        )
                    } finally {
                        if (metadata(target, directory(directory)).second) {
                            check(resolver.delete(target, null, null) == 1) { "DOCUMENT_DELETE_UNCONFIRMED" }
                        }
                    }
                }
                verifiedVideo(directory, hash)
            }
            return hash
        } finally {
            Files.deleteIfExists(stage)
        }
    }

    private fun videoEntry(
        directory: String,
        hash: String,
    ): DocumentStorage.Entry? {
        require(VIDEO_DIRECTORY.matches(directory) && VIDEO_HASH.matches(hash))
        val matches = listEntries(directory).filter { it.name.substringBefore('.') == "video-$hash" }
        check(matches.size <= 1) { "KNOWLEDGE_SOURCE_CHANGED" }
        return matches.singleOrNull()
    }

    private fun verifiedVideo(
        directory: String,
        hash: String,
    ): Uri {
        val entry = checkNotNull(videoEntry(directory, hash)) { "KNOWLEDGE_POST_VIDEO_MISSING" }
        val target = uri(entry.reference)
        check(metadata(target, directory(directory)) == (entry.name to false)) { "KNOWLEDGE_SOURCE_CHANGED" }
        check(
            requireNotNull(resolver.openInputStream(target)).use { it.copyVideo() } == hash,
        ) { "KNOWLEDGE_SOURCE_CHANGED" }
        return target
    }

    override fun verifiedVideoUri(
        directory: String,
        hash: String,
    ): String = operation { verifiedVideo(directory, hash).toString() }

    override fun deleteVideo(
        directory: String,
        hash: String,
    ) = operation {
        val target = verifiedVideo(directory, hash)
        check(resolver.delete(target, null, null) == 1) { "DOCUMENT_DELETE_UNCONFIRMED" }
    }

    override fun delete(previous: DocumentStorage.File) =
        operation {
            recover()
            check(readFile(previous.reference, MAX_FILE_BYTES).hash == previous.hash) { "DOCUMENT_CONFLICT_RELOAD" }
            check(resolver.delete(uri(previous.reference), null, null) == 1) { "DOCUMENT_DELETE_UNCONFIRMED" }
        }

    private fun pendingMatches(
        relative: String,
        expectedName: String,
    ): List<String> =
        requireNotNull(
            resolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH} IN (?, ?) AND " +
                    "${MediaStore.MediaColumns.IS_PENDING} = 1 AND " +
                    "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?",
                arrayOf(relative, legacyDirectory(relative), owner),
                null,
            ),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1)
                    if (DocumentPendingCleanup.matchesOwnedName(expectedName, name)) add(cursor.getLong(0).toString())
                    require(size <= 1) { "RESTORE_PENDING_CONFLICT" }
                }
            }
        }

    override fun discardOwnedPending(
        directory: String,
        expectedName: String,
    ) = operation {
        require(expectedName.contains(Regex("restore-[a-f0-9-]{36}")))
        val relative = directory(directory)
        val matches = pendingMatches(relative, expectedName)
        matches.forEach { reference ->
            val current = metadata(uri(reference), relative)
            check(current.second && DocumentPendingCleanup.matchesOwnedName(expectedName, current.first))
            val publication =
                if (Files.exists(receipt)) {
                    Properties().apply {
                        Files.newInputStream(receipt).use { load(it) }
                    }
                } else {
                    null
                }
            if (publication?.getProperty("new") == reference) check(publication.getProperty("old").isNullOrEmpty())
            check(resolver.delete(uri(reference), null, null) == 1) { "DOCUMENT_DELETE_UNCONFIRMED" }
            draftRecords()
                .filter { (_, record) ->
                    record.getProperty("new") == reference &&
                        record.getProperty("old").isNullOrEmpty()
                }.forEach { (token, _) -> Files.delete(conflicts.resolve("$token.properties")) }
            if (publication?.getProperty("new") == reference) Files.delete(receipt)
        }
    }

    /** Reconciles this original publication only; edited old/new documents are retained, never guessed away. */
    private fun recover() {
        if (!Files.exists(receipt)) return
        val record = Properties().apply { Files.newInputStream(receipt).use { load(it) } }
        check(record.getProperty("format") == "1")
        val next = record.getProperty("new")
        try {
            val nextFile = readIfPresent(next)
            if (nextFile == null || nextFile.hash != record.getProperty("hash")) {
                retainDraft()
            } else {
                reconcile(record, nextFile)
            }
        } catch (_: RowConflict) {
            retainDraft()
        }
    }

    private fun reconcile(
        record: Properties,
        nextFile: DocumentStorage.File,
    ) {
        val next = nextFile.reference
        val old = record.getProperty("old")
        val pending = metadata(uri(next)).second
        val previous = if (old.isNotEmpty()) readIfPresent(old) else null
        val changed = previous != null && previous.hash != record.getProperty("oldHash")
        val missing = pending && old.isNotEmpty() && previous == null
        if (changed || missing) {
            retainDraft()
            return
        }
        if (pending) {
            check(
                resolver.update(
                    uri(next),
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null,
                ) == 1,
            ) { "DOCUMENT_PUBLICATION_UNCONFIRMED" }
        }
        if (readIfPresent(next)?.hash != nextFile.hash) {
            retainDraft()
            return
        }
        check(!metadata(uri(next)).second)
        if (previous != null && readIfPresent(previous.reference)?.hash != previous.hash) {
            retainDraft()
        } else {
            if (previous != null) {
                check(resolver.delete(uri(old), null, null) == 1) { "DOCUMENT_REPLACEMENT_UNCONFIRMED" }
            }
            Files.delete(receipt)
        }
    }

    private fun retainDraft() {
        Files.createDirectories(conflicts)
        check(draftRecords().size < 128) { "DOCUMENT_RECOVERY_LIMIT" }
        Files.move(
            receipt,
            conflicts.resolve(
                java.util.UUID
                    .randomUUID()
                    .toString() + ".properties",
            ),
        )
    }

    private fun draftRecords(): List<Pair<String, Properties>> {
        if (!Files.exists(conflicts)) return emptyList()
        return Files.newDirectoryStream(conflicts, "*.properties").use { entries ->
            entries
                .map { path ->
                    val token = path.fileName.toString().removeSuffix(".properties")
                    check(
                        java.util.UUID
                            .fromString(token)
                            .toString() == token,
                    )
                    token to Properties().apply { Files.newInputStream(path).use { load(it) } }
                }.also { check(it.size <= 128) }
        }
    }

    override fun drafts(): List<DocumentDraftRecovery.Draft> =
        operation {
            recover()
            draftRecords().map { (token, record) ->
                inspectDraft(token, record)
            }
        }

    override fun acknowledgeMissing(token: String) =
        operation {
            val record = draftRecords().single { it.first == token }.second
            val draft = inspectDraft(token, record)
            check(draft is DocumentDraftRecovery.Draft.Conflict && draft.missing) { "DOCUMENT_RECOVERY_CONFLICT" }
            Files.delete(conflicts.resolve("$token.properties"))
        }

    override fun completeDraft(
        token: String,
        expectedHash: String,
    ) = operation {
        val record = draftRecords().single { it.first == token }.second
        val draft = inspectDraft(token, record)
        check(draft is DocumentDraftRecovery.Draft.Available) { "DOCUMENT_RECOVERY_CONFLICT" }
        val file = draft.file
        check(file.hash == expectedHash) { "DOCUMENT_RECOVERY_CONFLICT" }
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q || record.containsKey("archive")) {
            archiveByCopy(token, record, file)
        } else {
            moveToArchive(file)
        }
        Files.delete(conflicts.resolve("$token.properties"))
    }

    private fun readIfPresent(
        reference: String,
        maxBytes: Int = MAX_FILE_BYTES,
        expectedDirectory: String? = null,
        include: ((String, ByteArray, Int) -> Boolean)? = null,
        checkSize: (Int) -> Unit = {},
    ): DocumentStorage.File? =
        try {
            readCandidate(reference, maxBytes, expectedDirectory, include, checkSize)
        } catch (missing: java.io.FileNotFoundException) {
            if (exists(uri(reference))) throw missing
            null
        }

    private fun inspectDraft(
        token: String,
        record: Properties,
    ): DocumentDraftRecovery.Draft {
        val recordedAt = Files.getLastModifiedTime(conflicts.resolve("$token.properties")).toMillis()
        val original = record.getProperty("new")
        val archive = record.getProperty("archive")
        val file: DocumentStorage.File?
        val copy: DocumentStorage.File?
        try {
            file = readIfPresent(original)
            copy = archive?.let { readIfPresent(it, expectedDirectory = directory("recovered")) }
        } catch (conflict: RowConflict) {
            return DocumentDraftRecovery.Draft.Conflict(
                token,
                conflict.reference,
                missing = false,
                recordedAt = recordedAt,
            )
        }
        val candidate = file ?: copy
        val hash = record.getProperty("hash")
        return when {
            candidate == null -> {
                DocumentDraftRecovery.Draft.Conflict(token, original, missing = true, recordedAt = recordedAt)
            }

            archive != null && copy?.hash != hash -> {
                DocumentDraftRecovery.Draft.Conflict(
                    token,
                    archive,
                    missing = false,
                    recordedAt = recordedAt,
                )
            }

            candidate.hash != hash -> {
                DocumentDraftRecovery.Draft.Conflict(
                    token,
                    candidate.reference,
                    missing = false,
                    recordedAt = recordedAt,
                )
            }

            else -> {
                DocumentDraftRecovery.Draft.Available(token, candidate)
            }
        }
    }

    // Android Q rejects placement changes on Files item URIs. Bind the verified copy to
    // this receipt before publishing it, so a retry finishes the same archive row.
    private fun archiveByCopy(
        token: String,
        record: Properties,
        file: DocumentStorage.File,
    ) {
        val archive = record.getProperty("archive") ?: prepareArchive(token, record, file)
        val target = uri(archive)
        val pending = metadata(target, directory("recovered")).second
        check(readFile(archive, MAX_FILE_BYTES).hash == file.hash) { "DOCUMENT_RECOVERY_CONFLICT" }
        if (pending) {
            val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            check(resolver.update(target, publish, null, null) == 1) { "DOCUMENT_RECOVERY_UNCONFIRMED" }
        }
        check(!metadata(target, directory("recovered")).second && readFile(archive, MAX_FILE_BYTES).hash == file.hash)
        val original = record.getProperty("new")
        check(original != archive)
        if (exists(uri(original))) {
            check(readFile(original, MAX_FILE_BYTES).hash == file.hash) { "DOCUMENT_RECOVERY_CONFLICT" }
            check(resolver.delete(uri(original), null, null) == 1) { "DOCUMENT_RECOVERY_UNCONFIRMED" }
        }
    }

    private fun prepareArchive(
        token: String,
        record: Properties,
        file: DocumentStorage.File,
    ): String {
        val values = values("recovered", "$token.md", "text/markdown")
        val target = requireNotNull(resolver.insert(collection, values)) { "DOCUMENT_CREATE_FAILED" }
        val reference = ContentUris.parseId(target).toString()
        try {
            requireNotNull(resolver.openOutputStream(target, "w")).use { it.write(file.bytes) }
            check(readFile(reference, MAX_FILE_BYTES).hash == file.hash) { "DOCUMENT_WRITE_UNVERIFIED" }
            record.setProperty("archive", reference)
            val output = ByteArrayOutputStream().also { record.store(it, null) }
            AtomicFileWriter.writeAtomicBytes(conflicts.resolve("$token.properties"), output.toByteArray())
        } catch (failure: Exception) {
            try {
                if (metadata(target, directory("recovered")).second) resolver.delete(target, null, null)
            } catch (cleanup: Exception) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
        return reference
    }

    private fun moveToArchive(file: DocumentStorage.File) {
        check(
            resolver.update(
                uri(file.reference),
                ContentValues().apply {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, directory("recovered"))
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                },
                null,
                null,
            ) == 1,
        ) { "DOCUMENT_RECOVERY_UNCONFIRMED" }
        check(readFile(file.reference, MAX_FILE_BYTES).hash == file.hash)
    }

    private fun metadata(
        uri: Uri,
        expectedDirectory: String? = null,
    ): Pair<String, Boolean> =
        requireNotNull(
            resolver.query(
                uri,
                arrayOf(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    MediaStore.MediaColumns.IS_PENDING,
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                ),
                null,
                null,
                null,
            ),
        ).use { cursor ->
            if (!cursor.moveToFirst()) throw java.io.FileNotFoundException("Document is unavailable")
            val relative = cursor.getString(1)
            val insideNamespace = relative.startsWith(root) || relative.startsWith(legacyRoot)
            val insideDirectory =
                expectedDirectory == null ||
                    relative == expectedDirectory || relative == legacyDirectory(expectedDirectory)
            if (!insideNamespace || !insideDirectory) {
                throw RowConflict(ContentUris.parseId(uri).toString(), "DOCUMENT_OUTSIDE_LIBRARY")
            }
            if (cursor.getString(3) !=
                owner
            ) {
                throw RowConflict(ContentUris.parseId(uri).toString(), "DOCUMENT_REQUIRES_ADOPTION")
            }
            cursor.getString(0) to (cursor.getInt(2) != 0)
        }

    private class RowConflict(
        val reference: String,
        message: String,
    ) : IllegalStateException(message)

    private fun exists(uri: Uri): Boolean =
        requireNotNull(resolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)).use {
            it.moveToFirst()
        }

    override fun shareReference(reference: String): String = uri(reference).also { metadata(it) }.toString()

    private fun uri(reference: String): Uri {
        require(reference.matches(Regex("[1-9][0-9]{0,18}")))
        return ContentUris.withAppendedId(collection, reference.toLong())
    }

    private fun legacyDirectory(relative: String): String = legacyRoot + relative.removePrefix(root)

    private fun directory(value: String): String {
        require(value.split('/').all { it.matches(Regex("[A-Za-z0-9_-]{1,100}")) })
        return "$root$value/"
    }

    private fun <T> operation(action: () -> T): T =
        synchronized(namespaceLock) {
            Files.createDirectories(receipt.parent)
            java.nio.channels.FileChannel
                .open(
                    receipt.resolveSibling(receipt.fileName.toString() + ".lock"),
                    java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.WRITE,
                ).use { channel -> channel.lock().use { action() } }
        }

    companion object {
        private val VIDEO_DIRECTORY = Regex("originals/[A-Za-z0-9_-]{1,100}")
        private val VIDEO_HASH = Regex("[a-f0-9]{64}")
        private val MIME_TYPE = Regex("[A-Za-z0-9.+-]+/[A-Za-z0-9.+-]+")
        private val locks = java.util.concurrent.ConcurrentHashMap<java.nio.file.Path, Any>()
        private const val MAX_FILES = 4096
        private const val MAX_TEXT_BYTES = 4 * 1024 * 1024
        private const val MAX_FILE_BYTES = 16 * 1024 * 1024
        private const val MAX_CATALOG_BYTES = 32 * 1024 * 1024
    }
}
