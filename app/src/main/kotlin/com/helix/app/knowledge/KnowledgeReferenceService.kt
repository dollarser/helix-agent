package com.helix.app.knowledge

import com.helix.core.model.input.KnowledgeReference
import com.helix.core.model.input.KnowledgeReferenceCodec
import com.helix.core.storage.knowledge.CollectedSource
import com.helix.core.storage.knowledge.KnowledgeNote
import com.helix.core.storage.knowledge.KnowledgeSearchSnapshot
import com.helix.core.storage.knowledge.KnowledgeStore
import com.helix.core.storage.repository.KnowledgeOrigin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext

/** User-directed snapshots only; never enables Agent library access or exposes private paths. */
class KnowledgeReferenceService(
    private val store: KnowledgeStore,
) {
    data class Candidate(
        val kind: String,
        val id: String,
        val title: String,
        val characters: Int,
        val available: Boolean,
    )

    enum class State { CURRENT, CHANGED, UNAVAILABLE }

    val catalogChanges = combine(store.items, store.notes) { _, _ -> Unit }

    fun states(items: List<KnowledgeReference>) =
        combine(store.items, store.notes) { _, _ ->
            withContext(Dispatchers.IO) {
                val snapshot = store.snapshotFor(items)
                items.associate { "${it.kind}:${it.resourceId}" to state(it, snapshot) }
            }
        }

    suspend fun candidates(query: String): List<Candidate> =
        withContext(Dispatchers.IO) {
            val snapshot = store.searchSnapshot(includeSources = true, includeNotes = true)
            val notes = if (query.isBlank()) snapshot.notes.values else snapshot.searchNotes(query)
            val sources = if (query.isBlank()) snapshot.sources.values else snapshot.search(query)
            notes.map {
                Candidate(
                    it.kind,
                    it.id,
                    it.title,
                    it.body.codePointCount(0, it.body.length),
                    it.body.isNotBlank(),
                )
            } +
                sources.map { source ->
                    val text = source.extracted.ifBlank { source.rawText }
                    Candidate(
                        "SOURCE",
                        source.id,
                        source.title,
                        text.codePointCount(0, text.length),
                        source.state != "DELETING" && text.isNotBlank(),
                    )
                }
        }

    suspend fun select(
        kind: String,
        id: String,
    ): KnowledgeReference =
        withContext(Dispatchers.IO) {
            val document = document(kind, id) ?: error("KNOWLEDGE_REFERENCE_UNAVAILABLE")
            KnowledgeReference(
                kind,
                id,
                document.title.take(160),
                document.revision,
                document.text.codePointCount(0, document.text.length),
                document.completeness,
            )
        }

    suspend fun state(reference: KnowledgeReference): State =
        withContext(Dispatchers.IO) {
            document(reference.kind, reference.resourceId)?.state(reference) ?: State.UNAVAILABLE
        }

    private fun state(
        reference: KnowledgeReference,
        snapshot: KnowledgeSearchSnapshot,
    ): State {
        val id = reference.resourceId
        return document(reference.kind, snapshot.sources[id], snapshot.notes[id])?.state(reference) ?: State.UNAVAILABLE
    }

    suspend fun valid(items: List<KnowledgeReference>): Boolean =
        withContext(Dispatchers.IO) {
            KnowledgeReferenceCodec.encode(items)
            val snapshot = store.snapshotFor(items)
            items.all { state(it, snapshot) == State.CURRENT }
        }

    /** Local preview/copy is distinct from model input; a changed source is never substituted. */
    suspend fun preview(reference: KnowledgeReference): String? =
        withContext(Dispatchers.IO) {
            document(reference.kind, reference.resourceId)
                ?.takeIf {
                    it.state(reference) == State.CURRENT
                }?.text
        }

    /** Explicit save-as-note keeps a bounded provenance excerpt independently of lazy chat references. */
    suspend fun freeze(items: List<KnowledgeReference>): List<KnowledgeOrigin> =
        withContext(Dispatchers.IO) {
            val snapshot = store.snapshotFor(items)
            items.map { reference ->
                val id = reference.resourceId
                val current = document(reference.kind, snapshot.sources[id], snapshot.notes[id])
                val text = current?.takeIf { it.state(reference) == State.CURRENT }?.text
                KnowledgeOrigin(
                    reference.kind,
                    id,
                    reference.title,
                    reference.sourceHash,
                    if (text == null) "METADATA" else "EXCERPT",
                    text?.take(1800).orEmpty(),
                    completeness = reference.completeness,
                )
            }
        }

    private data class Document(
        val title: String,
        val text: String,
        val completeness: String,
        val revision: String = knowledgeHash(text),
    ) {
        fun state(reference: KnowledgeReference): State =
            if (revision == reference.sourceHash &&
                completeness == reference.completeness
            ) {
                State.CURRENT
            } else {
                State.CHANGED
            }
    }

    private suspend fun document(
        kind: String,
        id: String,
    ): Document? =
        when (kind) {
            "SOURCE" -> document(kind, store.get(id), null)
            "NOTE", "KNOWLEDGE" -> document(kind, null, store.note(id))
            else -> null
        }

    private fun document(
        kind: String,
        source: CollectedSource?,
        note: KnowledgeNote?,
    ): Document? {
        if (kind == "SOURCE" && source != null && source.state != "DELETING") {
            val text = source.extracted.ifBlank { source.rawText }
            return text.takeIf { it.isNotBlank() }?.let {
                Document(
                    source.title,
                    it,
                    if (source.extracted.isBlank()) "RAW_TEXT" else source.state,
                    knowledgeSourceRevision(source),
                )
            }
        }
        return note?.takeIf { it.kind == kind && it.body.isNotBlank() }?.let {
            Document(it.title, it.body, "USER_CONTENT")
        }
    }
}

private suspend fun KnowledgeStore.snapshotFor(items: List<KnowledgeReference>) =
    searchSnapshot(
        includeSources = items.any { it.kind == "SOURCE" },
        includeNotes = items.any { it.kind == "NOTE" || it.kind == "KNOWLEDGE" },
    )
