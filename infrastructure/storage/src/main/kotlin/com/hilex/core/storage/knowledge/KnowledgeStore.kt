package com.hilex.core.storage.knowledge

import android.content.Context
import com.hilex.core.storage.content.DocumentDraftRecovery
import com.hilex.core.storage.content.DocumentStorage
import com.hilex.core.storage.content.MediaStoreDocuments
import com.hilex.core.storage.content.PrivateDocumentStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class CollectedSource(
    val id: String,
    val title: String,
    val receivedAt: Long,
    val source: String,
    val sourceUrl: String,
    val rawText: String,
    val filesJson: String = "[]",
    val state: String = "IMPORTING",
    val extracted: String = "",
    val summary: String = "",
    val detail: String = "",
    val fingerprint: String = "",
    val documentHash: String = "",
    val extraction: String = "",
    val postMedia: List<PostMedia> = emptyList(),
    val edit: SourceEdit? = null,
    val automaticLinkTitle: Boolean = false,
) {
    val hasEditedBody get() = edit == SourceEdit.BODY
    val readableText get() = if (hasEditedBody) extracted else extracted.ifBlank { rawText }
    val completeness get() =
        when {
            hasEditedBody -> "USER_CONTENT"
            extracted.isBlank() -> "RAW_TEXT"
            else -> state
        }
}

enum class SourceEdit { TITLE_ONLY, BODY }

/** Open documents are authoritative; observed flows/search can always be rebuilt. */
@Suppress("TooManyFunctions")
class KnowledgeStore(
    val documents: DocumentStorage,
    private val history: DocumentStorage,
    private val resolveSourceTitle: (CollectedSource, DocumentStorage) -> CollectedSource = { source, _ -> source },
) {
    constructor(
        context: Context,
        name: String = "library",
        resolveSourceTitle: (CollectedSource, DocumentStorage) -> CollectedSource = { source, _ -> source },
    ) : this(
        MediaStoreDocuments(context, name),
        PrivateDocumentStorage(java.io.File(context.filesDir, "agent-library-history/$name").toPath()),
        resolveSourceTitle,
    )

    private val mutation = Mutex()
    private val sourceState = MutableStateFlow(emptyList<CollectedSource>())
    private val noteState = MutableStateFlow(emptyList<KnowledgeNote>())
    private val answerState = MutableStateFlow(emptyList<KnowledgeAnswer>())
    val items = sourceState.asStateFlow()
    val notes = noteState.asStateFlow()
    val answers = answerState.asStateFlow()

    suspend fun restoreLibrary(source: com.hilex.core.storage.content.DocumentReadAccess): Int =
        mutation.withLock {
            val count = KnowledgeLibraryRestore(documents).restore(source)
            sources()
            noteRecords()
            count
        }

    suspend fun preflightLibrary(source: com.hilex.core.storage.content.DocumentReadAccess): Int =
        mutation.withLock { KnowledgeLibraryRestore(documents).restore(source, publish = false) }

    suspend fun backupLibrary(
        includeOriginals: Boolean = true,
        onMissing: (String) -> Unit = {},
    ): Map<String, ByteArray> =
        mutation.withLock {
            val observed = mutableListOf<DocumentStorage.File>()
            val result = linkedMapOf<String, ByteArray>()
            var total = 0L

            fun capture(
                directory: String,
                media: List<PostMedia> = emptyList(),
            ): List<DocumentStorage.File> =
                buildList {
                    val entries = documents.entries(directory)
                    require(observed.size + entries.size <= 1024) { "BACKUP_LIBRARY_LIMIT" }
                    entries.forEach { entry ->
                        val slot = entry.name.substringBefore('.')
                        val postAttachment = isPostImageSlot(slot) || isPostVideoSlot(slot)
                        if (directory.startsWith("originals/") && postAttachment && media.none { it.slot == slot }) {
                            return@forEach
                        }
                        val file = documents.read(entry.reference, 16 * 1024 * 1024)
                        check(file.name == entry.name)
                        total += file.bytes.size
                        require(file.bytes.size <= 16 * 1024 * 1024 && total <= 64 * 1024 * 1024)
                        val name =
                            if (directory in setOf("notes", "sources")) {
                                backupDocumentName(directory, file)
                            } else {
                                file.name
                            }
                        val key = "library/$directory/$name"
                        require(result.put(key, file.bytes) == null)
                        observed += file
                        add(file)
                    }
                }
            capture("notes")
            capture("sources").forEach { file ->
                val source =
                    KnowledgeDocumentCodec.source(
                        KnowledgeDocumentCodec.decode(file.bytes.decodeToString(throwOnInvalidSequence = true)),
                    )
                val originals =
                    if (includeOriginals) {
                        capture(
                            "originals/${source.id}",
                            source.postMedia,
                        )
                    } else {
                        emptyList()
                    }
                reportBackupOmissions(source, originals, includeOriginals, onMissing)
                if (!includeOriginals) {
                    val files = Json.parseToJsonElement(source.filesJson) as JsonArray
                    val textOnly =
                        source.copy(
                            filesJson =
                                JsonArray(
                                    files.mapIndexed { index, value ->
                                        val missing = JsonPrimitive(missingReference(source.id, index))
                                        JsonObject(value.jsonObject + ("reference" to missing))
                                    },
                                ).toString(),
                            postMedia = source.postMedia.map { it.copy(omittedFromBackup = true) },
                        )
                    val bytes = KnowledgeDocumentCodec.source(textOnly).toByteArray()
                    total += bytes.size - file.bytes.size
                    require(bytes.size <= 4 * 1024 * 1024 && total <= 64 * 1024 * 1024)
                    result["library/sources/${source.id}.md"] = bytes
                }
            }
            observed.forEach { check(documents.read(it.reference, 16 * 1024 * 1024).hash == it.hash) }
            result
        }

    private fun backupDocumentName(
        directory: String,
        file: DocumentStorage.File,
    ): String {
        val document = KnowledgeDocumentCodec.decode(file.bytes.decodeToString(throwOnInvalidSequence = true))
        val id =
            if (directory == "notes") {
                KnowledgeDocumentCodec.sources(document)
                KnowledgeDocumentCodec.note(document).id
            } else {
                KnowledgeDocumentCodec.source(document).id
            }
        require(DOCUMENT_ID.matches(id))
        return "$id.md"
    }

    sealed interface PendingSave {
        val token: String

        data class Recoverable(
            override val token: String,
            val title: String,
            val body: String,
            val hash: String,
        ) : PendingSave

        data class Conflict(
            override val token: String,
            val reference: String,
            val missing: Boolean,
            val recordedAt: Long,
        ) : PendingSave
    }

    private val pendingState = MutableStateFlow(emptyList<PendingSave>())
    val pendingSaves = pendingState.asStateFlow()

    private fun storage(kind: String) = if (kind in setOf("answers", "origins")) history else documents

    private val sharedCatalog = KnowledgeDocumentCatalog(documents)
    private val privateCatalog = KnowledgeDocumentCatalog(history)

    private fun records(
        kind: String,
        requestedId: String? = null,
    ) = (if (storage(kind) === history) privateCatalog else sharedCatalog).records(kind, requestedId)

    private fun sources(id: String? = null): List<CollectedSource> =
        records("sources", id)
            .values
            .filterNotNull()
            .map(::projectedSource)
            .sortedByDescending { it.receivedAt }
            .also { sourceState.value = it }

    private fun projectedSource(record: KnowledgeDocumentCatalog.Record) =
        resolveSourceTitle(
            KnowledgeDocumentCodec.source(record.document).copy(documentHash = record.file.hash),
            documents,
        )

    private fun noteRecords(id: String? = null): List<Pair<KnowledgeDocumentCatalog.Record, KnowledgeNote>> {
        val notes = records("notes", id).values.filterNotNull()
        val origins = if (notes.isEmpty()) emptyMap() else records("origins", id)
        return joinNotes(notes, origins)
            .sortedByDescending { it.second.updatedAt }
            .also { entries -> noteState.value = entries.map { it.second } }
    }

    private fun joinNotes(
        notes: Collection<KnowledgeDocumentCatalog.Record>,
        origins: Map<String, KnowledgeDocumentCatalog.Record?>,
    ) = notes.mapNotNull { record ->
        val id =
            record.document.metadata
                .getValue("id")
                .jsonPrimitive.content
        val origin = origins[id]?.document?.metadata
        if (origin == null && id in origins) null else record to projectedNote(record, origin)
    }

    private fun projectedNote(
        record: KnowledgeDocumentCatalog.Record,
        origin: JsonObject?,
    ): KnowledgeNote {
        val note = KnowledgeDocumentCodec.note(record.document).copy(documentHash = record.file.hash)
        return note.copy(
            generatedDraft =
                origin
                    ?.getValue("draft")
                    ?.jsonPrimitive
                    ?.content
                    .orEmpty(),
            generationState = origin?.getValue("generationState")?.jsonPrimitive?.content ?: "IDLE",
            generationTarget =
                origin
                    ?.getValue("generationTarget")
                    ?.jsonPrimitive
                    ?.content
                    .orEmpty(),
            originReferencesJson = origin?.get("references")?.jsonPrimitive?.content ?: "[]",
            originSessionId =
                origin
                    ?.get("session")
                    ?.jsonPrimitive
                    ?.content
                    .orEmpty(),
            originMessageId =
                origin
                    ?.get("message")
                    ?.jsonPrimitive
                    ?.content
                    .orEmpty(),
            originContentHash =
                origin
                    ?.get("contentHash")
                    ?.jsonPrimitive
                    ?.content
                    .orEmpty(),
        )
    }

    private fun answerRecords(id: String? = null): List<Pair<KnowledgeDocumentCatalog.Record, KnowledgeAnswer>> =
        records("answers", id)
            .values
            .filterNotNull()
            .map { it to KnowledgeDocumentCodec.answer(it.document).copy(documentHash = it.file.hash) }
            .sortedByDescending { it.second.createdAt }
            .also { entries ->
                answerState.value = entries.map { it.second }
            }

    suspend fun refresh() =
        mutation.withLock {
            sources()
            noteRecords()
            answerRecords()
            pendingDocuments()
            Unit
        }

    private fun pendingDocuments(): List<PendingSave> {
        val recovery = documents as? DocumentDraftRecovery ?: return emptyList()
        return recovery
            .drafts()
            .mapNotNull { draft ->
                if (draft is DocumentDraftRecovery.Draft.Conflict) {
                    return@mapNotNull PendingSave.Conflict(
                        draft.token,
                        draft.reference,
                        draft.missing,
                        draft.recordedAt,
                    )
                }
                check(draft is DocumentDraftRecovery.Draft.Available)
                parseDocument {
                    val text = draft.file.bytes.decodeToString(throwOnInvalidSequence = true)
                    val document = KnowledgeDocumentCodec.decode(text)
                    val title =
                        document.metadata
                            .getValue("title")
                            .jsonPrimitive.content
                    PendingSave.Recoverable(draft.token, title, document.body, draft.file.hash)
                }
            }.also { pendingState.value = it }
    }

    suspend fun acknowledgeMissingSave(token: String) =
        mutation.withLock {
            requireNotNull(documents as? DocumentDraftRecovery).acknowledgeMissing(token)
            pendingDocuments()
            Unit
        }

    suspend fun recoverSaveAsNote(token: String): String =
        mutation.withLock {
            val pending = pendingDocuments().single { it.token == token }
            check(pending is PendingSave.Recoverable) { "DOCUMENT_RECOVERY_CONFLICT" }
            val id =
                java.util.UUID
                    .nameUUIDFromBytes("recovered-document:$token".toByteArray())
                    .toString()
            val current = noteRecords(id).singleOrNull { it.second.id == id }?.second
            if (current == null) {
                val now = System.currentTimeMillis()
                saveNoteDocument(KnowledgeNote(id, pending.title, pending.body, now, now))
            } else {
                check(current.body == pending.body) { "Recovered note changed; retained" }
            }
            requireNotNull(documents as? DocumentDraftRecovery).completeDraft(token, pending.hash)
            pendingDocuments()
            id
        }

    suspend fun get(id: String) = mutation.withLock { find("sources", id)?.let(::projectedSource) }

    suspend fun duplicate(fingerprint: String) =
        mutation.withLock {
            sources().firstOrNull { fingerprint.isNotEmpty() && it.fingerprint == fingerprint }
        }

    suspend fun unfinished() =
        mutation.withLock {
            sources().filter { it.state in setOf("IMPORTING", "EXTRACTING", "QUEUED", "DELETING") }
        }

    suspend fun insert(item: CollectedSource) = mutation.withLock { writeSource(item, "") }

    suspend fun save(item: CollectedSource) = mutation.withLock { writeSource(item, item.documentHash) }

    private fun writeSource(
        item: CollectedSource,
        expectedHash: String,
    ): CollectedSource {
        val written = put("sources", item.id, KnowledgeDocumentCodec.source(item), expectedHash)
        val observed = sources(item.id).singleOrNull { it.id == item.id }
        check(observed?.documentHash == written.hash) { "DOCUMENT_CONFLICT_RELOAD" }
        return requireNotNull(observed)
    }

    suspend fun remove(expected: CollectedSource) =
        mutation.withLock {
            val current = find("sources", expected.id)
            check(current != null && current.file.hash == expected.documentHash) { "DOCUMENT_CONFLICT_RELOAD" }
            documents.delete(current.file)
            sources()
            Unit
        }

    suspend fun note(id: String) =
        mutation.withLock {
            find("notes", id)?.let { projectedNote(it, find("origins", id)?.document?.metadata) }
        }

    suspend fun noteSources(id: String) =
        mutation.withLock {
            find("notes", id)
                ?.let {
                    find("origins", id) // A damaged origin makes the associated note unavailable.
                    KnowledgeDocumentCodec.sources(it.document)
                }.orEmpty()
        }

    suspend fun interruptedNotes() =
        mutation.withLock {
            noteRecords().map { it.second }.filter { it.generationState == "RUNNING" }
        }

    suspend fun saveNote(
        note: KnowledgeNote,
        sources: List<KnowledgeNoteSource>? = null,
        expectedSources: List<CollectedSource> = emptyList(),
    ) = mutation.withLock {
        if (expectedSources.isNotEmpty()) {
            val current = sources()
            check(expectedSources.all { it in current }) { "Source changed before knowledge save" }
        }
        saveNoteDocument(note, sources)
    }

    private fun saveNoteDocument(
        note: KnowledgeNote,
        sources: List<KnowledgeNoteSource>? = null,
    ) {
        val current = find("notes", note.id)
        check(current?.file?.hash.orEmpty() == note.documentHash) { "DOCUMENT_CONFLICT_RELOAD" }
        val links = sources ?: current?.let { KnowledgeDocumentCodec.sources(it.document) }.orEmpty()
        check(links.all { it.noteId == note.id } && links.distinctBy { it.sourceId }.size == links.size)
        saveOrigin(note)
        val markdown = KnowledgeDocumentCodec.note(note, links)
        if (current == null || !current.file.bytes.contentEquals(markdown.toByteArray())) {
            put("notes", note.id, markdown, note.documentHash)
        }
        noteRecords()
    }

    suspend fun refreshNote(
        expected: KnowledgeNote,
        frozen: List<KnowledgeNoteSource>,
        currentSources: List<CollectedSource>,
        updated: KnowledgeNote,
        replacements: List<KnowledgeNoteSource>,
    ) = mutation.withLock {
        val current = noteRecords(expected.id).single { it.second.id == expected.id }
        check(current.second == expected && KnowledgeDocumentCodec.sources(current.first.document) == frozen)
        val observed = sources()
        check(currentSources.all { it in observed }) { "Source changed during reference refresh" }
        saveNoteDocument(updated, replacements)
    }

    suspend fun removeNote(expected: KnowledgeNote) =
        mutation.withLock {
            val current = noteRecords(expected.id).single { it.second.id == expected.id }
            check(current.second == expected && expected.generationState != "RUNNING") { "Note changed or generating" }
            answerRecords().map { it.second }.filter { it.savedNoteId == expected.id }.forEach {
                put("answers", it.id, KnowledgeDocumentCodec.answer(it.copy(savedNoteId = "")), it.documentHash)
            }
            documents.delete(current.first.file)
            noteRecords()
            answerRecords()
            Unit
        }

    suspend fun boundedNoteSearch(
        query: String,
        limit: Int = 16,
    ): List<KnowledgeNote> {
        require(limit in 1..16)
        return searchNotes(query).take(limit)
    }

    suspend fun readSnapshot(
        sourceIds: Set<String>,
        noteIds: Set<String>,
    ) = mutation.withLock {
        val sources =
            sharedCatalog
                .select("sources", sourceIds)
                .values
                .filterNotNull()
                .map(::projectedSource)
        val records = sharedCatalog.select("notes", noteIds).filterValues { it != null }
        val notes = joinNotes(records.values.filterNotNull(), privateCatalog.select("origins", records.keys))
        KnowledgeSearchSnapshot(
            sources.associateBy { it.id },
            notes.associate { it.second.id to it.second },
            notes.associate { it.second.id to KnowledgeDocumentCodec.sources(it.first.document) },
        )
    }

    suspend fun searchSnapshot(
        includeSources: Boolean,
        includeNotes: Boolean,
        noteSourceIds: Set<String> = emptySet(),
    ) = mutation.withLock {
        val records = if (includeNotes) noteRecords() else emptyList()
        KnowledgeSearchSnapshot(
            if (includeSources) sources().associateBy { it.id } else emptyMap(),
            records.associate { it.second.id to it.second },
            records.filter { it.second.id in noteSourceIds }.associate {
                it.second.id to
                    KnowledgeDocumentCodec.sources(it.first.document)
            },
        )
    }

    suspend fun searchNotes(query: String) = searchSnapshot(false, true).searchNotes(query)

    suspend fun search(query: String) = searchSnapshot(true, false).search(query)

    suspend fun retrievalCandidates(terms: List<String>) =
        mutation.withLock {
            require(terms.isNotEmpty() && terms.size <= 24 && terms.all { it.isNotBlank() && it.length <= 200 })
            sources()
                .asSequence()
                .filter { it.state != "DELETING" }
                .filter { source ->
                    val text = source.readableText
                    terms.any { source.title.contains(it, true) || text.contains(it, true) }
                }.take(128)
                .toList()
        }

    suspend fun answer(id: String) =
        mutation.withLock {
            find("answers", id)?.let { KnowledgeDocumentCodec.answer(it.document).copy(documentHash = it.file.hash) }
        }

    suspend fun recoverAnswers() =
        mutation.withLock {
            answerRecords().map { it.second }.filter { it.state == "RUNNING" }.forEach { answer ->
                put(
                    "answers",
                    answer.id,
                    KnowledgeDocumentCodec.answer(answer.copy(state = "INTERRUPTED")),
                    answer.documentHash,
                )
            }
            answerRecords()
            Unit
        }

    suspend fun saveAnswerAsNote(
        id: String,
        sources: List<KnowledgeNoteSource>,
    ): String =
        mutation.withLock {
            var answer = answerRecords(id).single { it.second.id == id }.second
            check(answer.state == "READY")
            if (answer.savedNoteId.isNotEmpty() &&
                noteRecords(answer.savedNoteId).any { it.second.id == answer.savedNoteId }
            ) {
                return@withLock answer.savedNoteId
            }
            val noteId =
                answer.pendingNoteId.ifEmpty {
                    java.util.UUID
                        .randomUUID()
                        .toString()
                }
            if (answer.pendingNoteId.isEmpty()) {
                put(
                    "answers",
                    id,
                    KnowledgeDocumentCodec.answer(answer.copy(pendingNoteId = noteId)),
                    answer.documentHash,
                )
                answer = answerRecords(id).single { it.second.id == id }.second
            }
            if (noteRecords(noteId).none { it.second.id == noteId }) {
                val now = System.currentTimeMillis()
                saveNoteDocument(
                    KnowledgeNote(noteId, answer.question.take(160), answer.body, now, now),
                    sources.map { it.copy(noteId = noteId) },
                )
            } else {
                check(noteRecords(noteId).single { it.second.id == noteId }.second.body == answer.body) {
                    "Pending saved note changed; content retained"
                }
            }
            put(
                "answers",
                id,
                KnowledgeDocumentCodec.answer(answer.copy(savedNoteId = noteId, pendingNoteId = "")),
                answer.documentHash,
            )
            answerRecords()
            noteId
        }

    private fun find(
        kind: String,
        id: String,
    ): KnowledgeDocumentCatalog.Record? =
        (
            if (storage(kind) ===
                history
            ) {
                privateCatalog
            } else {
                sharedCatalog
            }
        ).find(kind, id)

    private fun put(
        kind: String,
        id: String,
        markdown: String,
        expectedHash: String,
    ): DocumentStorage.File {
        require(DOCUMENT_ID.matches(id))
        val previous = find(kind, id)
        check(previous?.file?.hash.orEmpty() == expectedHash) { "DOCUMENT_CONFLICT_RELOAD" }
        return storage(kind).save(kind, "$id.md", markdown.toByteArray(), previous?.file)
    }

    private fun saveOrigin(note: KnowledgeNote) {
        val previous = find("origins", note.id)
        val hasOrigin =
            note.originReferencesJson != "[]" || note.originSessionId.isNotEmpty() ||
                note.originMessageId.isNotEmpty() || note.generatedDraft.isNotEmpty() ||
                note.generationState != "IDLE" || note.generationTarget.isNotEmpty()
        if (previous == null && !hasOrigin) return
        val metadata =
            buildJsonObject {
                put("format", JsonPrimitive("1"))
                put("id", JsonPrimitive(note.id))
                put("references", JsonPrimitive(note.originReferencesJson))
                put("session", JsonPrimitive(note.originSessionId))
                put("message", JsonPrimitive(note.originMessageId))
                put("contentHash", JsonPrimitive(note.originContentHash))
                put("draft", JsonPrimitive(note.generatedDraft))
                put("generationState", JsonPrimitive(note.generationState))
                put("generationTarget", JsonPrimitive(note.generationTarget))
            }
        val bytes = KnowledgeDocumentCodec.encode(metadata, "").toByteArray()
        history.save("origins", "${note.id}.md", bytes, previous?.file)
    }
}

internal class KnowledgeDocumentCatalog(
    private val storage: DocumentStorage,
) {
    data class Record(
        val file: DocumentStorage.File,
        val document: KnowledgeDocumentCodec.Document,
    )

    // Keyed by the digest of bytes just read, scoped by the validator for this directory.
    private val decodedByKind = mutableMapOf<String, Map<String, KnowledgeDocumentCodec.Document>>()

    fun find(
        kind: String,
        id: String,
    ): Record? = records(kind, id, candidateFiles(kind, setOf(id)))[id]

    fun select(
        kind: String,
        ids: Set<String>,
    ): Map<String, Record?> {
        if (ids.isEmpty()) return emptyMap()
        return records(kind, candidates = candidateFiles(kind, ids)).filterKeys { it in ids }
    }

    private fun candidateFiles(
        kind: String,
        ids: Set<String>,
    ): List<DocumentStorage.File> =
        storage.candidates(kind) { name, prefix, count ->
            // Invalid UTF-8 anywhere in the file reserves its filename identity.
            if (name.removeSuffix(".md") in ids) return@candidates true
            var end = 0
            while (end < count && prefix[end] != '\n'.code.toByte()) end++
            if (end == count) return@candidates true
            val identity =
                parseDocument {
                    KnowledgeDocumentCodec
                        .decode(prefix.decodeToString(0, end, throwOnInvalidSequence = true))
                        .metadata
                        .getValue("id")
                        .jsonPrimitive.content
                }
            identity in ids
        }

    // A null value reserves a damaged or ambiguous identity without publishing either copy.
    fun records(
        kind: String,
        requestedId: String? = null,
        candidates: List<DocumentStorage.File>? = null,
    ): Map<String, Record?> {
        val matchingNames = mutableListOf<String>()
        val entries = mutableMapOf<String, Record?>()
        val previous = decodedByKind[kind].orEmpty()
        for (file in candidates ?: storage.list(kind)) {
            val (id, record) = decodeRecord(kind, file, previous[file.hash])
            if (id == requestedId) matchingNames += "$kind/${file.name.substringAfterLast('/')}"
            entries[id] = if (id in entries) null else record
        }
        if (candidates == null) retainDecoded(kind, entries.values)
        if (matchingNames.isNotEmpty() && entries[requestedId] == null) {
            val problem = if (matchingNames.size > 1) "DOCUMENT_DUPLICATE_IDENTITY" else "DOCUMENT_INVALID_RECORD"
            error("$problem ${matchingNames.sorted().joinToString()}")
        }
        return entries
    }

    private fun decodeRecord(
        kind: String,
        file: DocumentStorage.File,
        cached: KnowledgeDocumentCodec.Document?,
    ): Pair<String, Record?> {
        var id = file.name.removeSuffix(".md")
        val record =
            parseDocument {
                val document =
                    cached ?: KnowledgeDocumentCodec.decode(file.bytes.decodeToString(throwOnInvalidSequence = true))
                val identity = document.metadata.getValue("id").jsonPrimitive
                require(identity.isString && DOCUMENT_ID.matches(identity.content))
                id = identity.content
                if (cached == null) validateRecord(kind, document)
                Record(file, document)
            }
        return id to record
    }

    private fun retainDecoded(
        kind: String,
        records: Collection<Record?>,
    ) {
        var remaining = DECODE_CACHE_BYTES
        decodedByKind[kind] =
            buildMap {
                for (record in records) {
                    if (record != null && record.file.bytes.size <= remaining) {
                        put(record.file.hash, record.document)
                        remaining -= record.file.bytes.size
                    }
                }
            }
    }

    private fun validateRecord(
        kind: String,
        document: KnowledgeDocumentCodec.Document,
    ) {
        when (kind) {
            "notes" -> {
                KnowledgeDocumentCodec.note(document)
                KnowledgeDocumentCodec.sources(document)
            }

            "sources" -> {
                KnowledgeDocumentCodec.source(document)
            }

            "answers" -> {
                KnowledgeDocumentCodec.answer(document)
            }

            "origins" -> {
                for (key in listOf("draft", "generationState", "generationTarget")) {
                    require(
                        document.metadata
                            .getValue(key)
                            .jsonPrimitive.isString,
                    )
                }
                for (key in listOf("references", "session", "message", "contentHash")) {
                    document.metadata[key]?.let { require(it.jsonPrimitive.isString) }
                }
            }
        }
    }
}

private const val DECODE_CACHE_BYTES = 1024 * 1024 // Encoded bytes per directory.
private val DOCUMENT_ID = Regex("[A-Za-z0-9_-]{1,100}")

// Catch only content decoding errors. Storage, cancellation and recovery failures propagate.
@Suppress("SwallowedException")
private inline fun <T> parseDocument(decode: () -> T): T? =
    try {
        decode()
    } catch (_: java.nio.charset.CharacterCodingException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: NoSuchElementException) {
        null
    } catch (_: ClassCastException) {
        null
    }

class KnowledgeSearchSnapshot internal constructor(
    val sources: Map<String, CollectedSource>,
    val notes: Map<String, KnowledgeNote>,
    val noteSources: Map<String, List<KnowledgeNoteSource>>,
) {
    fun searchNotes(query: String): List<KnowledgeNote> {
        val terms = terms(query)
        return notes.values.filter { matches(it.title + "\n" + it.body, terms) }
    }

    fun search(query: String): List<CollectedSource> {
        val terms = terms(query)
        return sources.values.filter {
            val text =
                listOf(
                    it.title,
                    if (it.hasEditedBody) "" else it.rawText,
                    it.sourceUrl,
                    it.extracted,
                    it.summary,
                    it.filesJson,
                ).joinToString("\n")
            matches(text, terms)
        }
    }

    private fun terms(query: String): List<String> {
        require(query.length in 1..200)
        if (query.any { it == '"' || it == '*' }) return listOf(query.trim()).filter { it.isNotEmpty() }
        return Regex("[\\p{L}\\p{N}]+").findAll(query).map { it.value }.toList()
    }

    private fun matches(
        text: String,
        terms: List<String>,
    ) = terms.isNotEmpty() && terms.all { text.contains(it, true) }
}

private fun reportBackupOmissions(
    source: CollectedSource,
    originals: List<DocumentStorage.File>,
    includeOriginals: Boolean,
    onMissing: (String) -> Unit,
) {
    val attachments = attachmentFiles(source, originals, includeOriginals)
    if (includeOriginals) verifyPostMediaFiles(source, originals)
    attachments.forEachIndexed { index, original -> if (original == null) onMissing("${source.id}/$index") }
    source.postMedia.filter { !includeOriginals || it.omittedFromBackup }.forEach {
        onMissing("${source.id}/${it.slot}")
    }
}
