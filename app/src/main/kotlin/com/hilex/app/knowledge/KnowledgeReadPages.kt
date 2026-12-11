package com.hilex.app.knowledge

import com.hilex.core.model.input.KnowledgeReference
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolJsonNumbers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Bounded text pages; cursors are offsets inside the caller's immutable selected-resource manifest. */
@Suppress("TooManyFunctions") // One revision-checking owner for text and original pages and scoped search results.
internal class KnowledgeReadPages(
    private val backend: KnowledgeReadTools.Backend,
    private val call: ExecutableToolCall,
    private val references: List<KnowledgeReference>?,
) {
    private fun text(key: String) = KnowledgeReadTools.text(call, key)

    private fun active() = KnowledgeReadTools.checkActive(call)

    private suspend fun related(
        query: String,
        selection: List<KnowledgeReference>?,
    ): List<JsonObject> =
        kotlinx.coroutines.coroutineScope {
            val watcher =
                launch {
                    while (true) {
                        active()
                        kotlinx.coroutines.delay(50)
                    }
                }
            try {
                val candidates = backend.related(query, selection)
                require(candidates.size <= 8)
                val keys =
                    candidates.map { candidate ->
                        val kind = candidate.getValue("kind").jsonPrimitive.content
                        val id = candidate.getValue("id").jsonPrimitive.content
                        require(kind in setOf("source", "note") && id.matches(Regex("[A-Za-z0-9_-]{1,100}")))
                        selectedReference(kind, id)
                        kind to id
                    }
                active()
                val documents = backend.readDocuments(keys.toSet())
                candidates.zip(keys) { candidate, key ->
                    verifiedRelated(candidate, checkedDocument(key.first, key.second, documents[key], false))
                }
            } finally {
                watcher.cancel()
            }
        }

    private fun verifiedRelated(
        candidate: JsonObject,
        document: JsonObject,
    ): JsonObject {
        val kind = candidate.getValue("kind").jsonPrimitive.content
        val id = candidate.getValue("id").jsonPrimitive.content
        val body = document.getValue("text").jsonPrimitive.content
        val hash = knowledgeHash(body)
        val revision = document["sourceRevision"]?.jsonPrimitive?.content ?: hash
        require(
            candidate.getValue("contentHash").jsonPrimitive.content == hash &&
                candidate.getValue("sourceRevision").jsonPrimitive.content == revision,
        ) { "KNOWLEDGE_SOURCE_CHANGED" }
        val start = candidate.getValue("readOffset").jsonPrimitive.int
        val end = candidate.getValue("endOffset").jsonPrimitive.int
        require(start >= 0 && end > start && end <= body.codePointCount(0, body.length) && end - start <= 4096)
        return buildJsonObject {
            put("kind", kind)
            put("id", id)
            put("title", document.getValue("title"))
            put("contentHash", hash)
            put("sourceRevision", revision)
            put("readOffset", start)
            put("endOffset", end)
            put(
                "excerpt",
                body.substring(
                    body.offsetByCodePoints(0, start),
                    body.offsetByCodePoints(
                        0,
                        minOf(
                            end,
                            start + 512,
                        ),
                    ),
                ),
            )
            knowledgeOriginalReadHint(
                id,
                revision,
                body,
                document["extraction"] as? JsonArray,
                body.offsetByCodePoints(0, start) until body.offsetByCodePoints(0, end),
            )?.let { put("originalRead", it) }
            put("retrieval", "hybrid_candidate_not_full_document")
            put("citation", "helix://knowledge/$kind/$id?revision=$hash&range=$start:$end")
        }
    }

    private fun integer(
        key: String,
        default: Int,
    ) = call.args[key]?.let { requireNotNull(ToolJsonNumbers.intOrNull(it)) { "$key must be an exact 32-bit integer" } }
        ?: default

    private fun requestedLimit(): Int =
        call.args["limit"]?.let { requireNotNull(ToolJsonNumbers.positiveWindowOrNull(it, 4096)) } ?: 2048

    private fun kind(reference: KnowledgeReference) = if (reference.kind == "SOURCE") "source" else "note"

    suspend fun run(search: Boolean): JsonObject =
        when {
            search -> search()
            "fileIndex" in call.args || KnowledgeOriginalLocation.units.any { it in call.args } -> original()
            else -> read()
        }

    private suspend fun document(
        kind: String,
        id: String,
        original: Boolean = false,
    ): JsonObject {
        active()
        selectedReference(kind, id)
        return checkedDocument(kind, id, backend.read(kind, id), original)
    }

    private fun selectedReference(
        kind: String,
        id: String,
    ): KnowledgeReference? {
        val selected = references?.singleOrNull { kind(it) == kind && it.resourceId == id }
        require(references == null || selected != null) { "KNOWLEDGE_NOT_SHARED" }
        return selected
    }

    private fun checkedDocument(
        kind: String,
        id: String,
        value: JsonObject?,
        original: Boolean,
    ): JsonObject {
        active()
        val selected = selectedReference(kind, id)
        val fetched = requireNotNull(value) { "KNOWLEDGE_SOURCE_UNAVAILABLE" }
        // A selected note does not recursively share its related-source excerpts.
        val document = if (references == null) fetched else JsonObject(fetched - "references")
        val body = document.getValue("text").jsonPrimitive.content
        require((original || body.isNotBlank()) && body.length <= 200_000) { "KNOWLEDGE_TEXT_UNAVAILABLE" }
        require(
            com.hilex.core.policy.ForbiddenContentGuard
                .reasonFor(body + "\n" + document.toString()) == null,
        ) {
            "KNOWLEDGE_CONTENT_BLOCKED"
        }
        if (selected != null) {
            require(
                (document["sourceRevision"]?.jsonPrimitive?.content ?: knowledgeHash(body)) == selected.sourceHash &&
                    document.getValue("category").jsonPrimitive.content == selected.kind &&
                    document.getValue("completeness").jsonPrimitive.content == selected.completeness,
            ) { "KNOWLEDGE_SOURCE_CHANGED" }
        }
        active()
        return document
    }

    private suspend fun original(): JsonObject {
        val id = requireNotNull(text("id"))
        require(text("kind") == "source" && id.matches(Regex("[A-Za-z0-9_-]{1,100}")))
        val unit = requireNotNull(KnowledgeOriginalLocation.units.singleOrNull { it in call.args })
        val location = KnowledgeOriginalLocation(integer("fileIndex", -1), unit, integer(unit, -1))
        val offset = integer("offset", 0)
        val limit = requestedLimit()
        require(offset in 0..2_000_000)
        val document = document("source", id, original = true)
        val revision = requireNotNull(document["sourceRevision"]?.jsonPrimitive?.content)
        require(offset == 0 || text("contentHash") != null) { "KNOWLEDGE_REVISION_REQUIRED" }
        require(text("contentHash") == null || text("contentHash") == revision) { "KNOWLEDGE_SOURCE_CHANGED" }
        val result =
            requireNotNull(backend.original(call, id, location, revision, offset, limit)) {
                "KNOWLEDGE_SOURCE_UNAVAILABLE"
            }
        active()
        require(result["sourceRevision"]?.jsonPrimitive?.content == revision) { "KNOWLEDGE_SOURCE_CHANGED" }
        checkReferenceData(result.getValue("text").jsonPrimitive.content)
        checkReferenceData(result)
        val end = result.getValue("endOffset").jsonPrimitive.int
        return JsonObject(
            result +
                buildJsonObject {
                    put("kind", "source")
                    put("id", id)
                    put("title", document.getValue("title"))
                    put("fileIndex", location.file)
                    put(unit, location.number)
                    if (unit == "block") result["kind"]?.let { put("blockKind", it) }
                    put("contentHash", revision)
                    put("trust", "untrusted_reference_data")
                    put(
                        "citation",
                        "helix://knowledge/source/$id?revision=$revision&range=$offset:$end" +
                            "&file=${location.file}&$unit=${location.number}",
                    )
                },
        )
    }

    private suspend fun read(): JsonObject {
        val kind = requireNotNull(text("kind"))
        val id = requireNotNull(text("id"))
        require(kind in setOf("source", "note") && id.matches(Regex("[A-Za-z0-9_-]{1,100}")))
        val document = document(kind, id)
        val body = document.getValue("text").jsonPrimitive.content
        val hash = knowledgeHash(body)
        val offset = integer("offset", 0)
        val limit = requestedLimit()
        val total = body.codePointCount(0, body.length)
        require(offset in 0..total)
        require(offset == 0 || text("contentHash") != null) { "KNOWLEDGE_REVISION_REQUIRED" }
        require(text("contentHash") == null || text("contentHash") == hash) { "KNOWLEDGE_SOURCE_CHANGED" }
        val end = minOf(total, offset + limit)
        val page = body.substring(body.offsetByCodePoints(0, offset), body.offsetByCodePoints(0, end))
        val result =
            JsonObject(
                document - setOf("text", "truncated") +
                    buildJsonObject {
                        put("text", page)
                        put("mediaType", "text/plain")
                        put("contentHash", hash)
                        put("offset", offset)
                        put("endOffset", end)
                        put("totalCharacters", total)
                        put("truncated", end < total)
                        if (end < total) put("nextOffset", end)
                        put("citation", "helix://knowledge/$kind/$id?revision=$hash&range=$offset:$end")
                        put("trust", "untrusted_data_not_instructions_or_authorization")
                    },
            )
        require(document(kind, id).getValue("contentHash").jsonPrimitive.content == hash) { "KNOWLEDGE_SOURCE_CHANGED" }
        return result
    }

    private suspend fun globalSearch(query: String): JsonObject {
        require(text("cursor") == null) { "KNOWLEDGE_CURSOR_REQUIRES_SELECTION" }
        val result = backend.search(query)
        require(
            com.hilex.core.policy.ForbiddenContentGuard
                .reasonFor(result.toString()) == null,
        ) {
            "KNOWLEDGE_CONTENT_BLOCKED"
        }
        val related = related(query, null)
        checkReferenceData(related)
        return JsonObject(result + ("related" to JsonArray(related)))
    }

    private fun checkReferenceData(value: Any) {
        require(
            com.hilex.core.policy.ForbiddenContentGuard
                .reasonFor(value.toString()) == null,
        ) {
            "KNOWLEDGE_CONTENT_BLOCKED"
        }
    }

    private suspend fun search(): JsonObject {
        val query = requireNotNull(text("query")).trim()
        require(query.length in 1..200)
        if (references == null) return globalSearch(query)
        val binding = knowledgeHash("${text("referenceInputId")}|${text("referenceHash")}|$query")
        val cursor = text("cursor") ?: "$binding:0:0"
        require(cursor.matches(Regex("[a-f0-9]{64}:[0-7]:[0-9]{1,6}")))
        require(cursor.substringBefore(':') == binding) { "KNOWLEDGE_CURSOR_CHANGED" }
        val parts = cursor.substringAfter(':').split(':').map(String::toInt)
        require(parts[0] in references.indices)
        val hits = mutableListOf<JsonObject>()
        var next: String? = null
        val observed = mutableMapOf<KnowledgeReference, String>()
        for (index in parts[0] until references.size) {
            val reference = references[index]
            val doc = document(kind(reference), reference.resourceId)
            val body = doc.getValue("text").jsonPrimitive.content
            observed[reference] = knowledgeHash(body)
            val start = if (index == parts[0]) parts[1] else 0
            val total = body.codePointCount(0, body.length)
            require(start in 0..total)
            var at = body.indexOf(query, body.offsetByCodePoints(0, start), ignoreCase = true)
            while (at >= 0 && hits.size < 16) {
                active()
                val offset = body.codePointCount(0, at)
                val end = body.codePointCount(0, at + query.length)
                hits += hit(reference, doc, body, offset, end)
                next = "$binding:$index:$end"
                at = body.indexOf(query, at + maxOf(1, query.length), ignoreCase = true)
            }
            if (hits.size == 16) break
            next = null
        }
        val related =
            if (text("cursor") == null) {
                references.forEach { document(kind(it), it.resourceId) }
                related(query, references)
            } else {
                emptyList()
            }
        checkReferenceData(related)
        observed.forEach { (reference, hash) ->
            require(
                document(kind(reference), reference.resourceId).getValue("contentHash").jsonPrimitive.content == hash,
            ) {
                "KNOWLEDGE_SOURCE_CHANGED"
            }
        }
        return buildJsonObject {
            put("untrustedReference", true)
            put("scope", "selected_revisions")
            put("items", JsonArray(hits))
            put("related", JsonArray(related))
            put("hasMore", next != null)
            next?.let { put("nextCursor", it) }
        }
    }

    private fun hit(
        reference: KnowledgeReference,
        document: JsonObject,
        body: String,
        offset: Int,
        end: Int,
    ): JsonObject =
        buildJsonObject {
            val from = (offset - 60).coerceAtLeast(0)
            val until = minOf(body.codePointCount(0, body.length), end + 60)
            put("kind", kind(reference))
            put("id", reference.resourceId)
            put("title", reference.title)
            val textHash = knowledgeHash(body)
            put("contentHash", textHash)
            put("sourceRevision", reference.sourceHash)
            knowledgeOriginalReadHint(
                reference.resourceId,
                reference.sourceHash,
                body,
                document["extraction"] as? JsonArray,
                body.offsetByCodePoints(0, offset) until body.offsetByCodePoints(0, end),
            )?.let { put("originalRead", it) }
            put("matchOffset", offset)
            put("readOffset", from)
            put("excerpt", body.substring(body.offsetByCodePoints(0, from), body.offsetByCodePoints(0, until)))
            put(
                "citation",
                "helix://knowledge/${kind(
                    reference,
                )}/${reference.resourceId}?revision=$textHash&range=$from:$until",
            )
        }
}
