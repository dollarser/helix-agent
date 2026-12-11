package com.hilex.app.knowledge

import android.content.SharedPreferences
import com.hilex.core.storage.content.DocumentStorage
import com.hilex.core.storage.knowledge.CollectedSource
import com.hilex.core.storage.knowledge.KnowledgeNote
import com.hilex.core.storage.knowledge.KnowledgeNoteSource
import com.hilex.core.storage.knowledge.KnowledgeStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeReferenceCatalogTest {
    @Test fun emptyQueryLoadsPersistedDocumentsBeforeTreatingTheLibraryAsEmpty() =
        runBlocking {
            val documents = Documents()
            val history = Documents()
            KnowledgeStore(documents, history).saveNote(KnowledgeNote("note", "Persisted title", "User content", 1, 2))
            val cold = KnowledgeStore(documents, history)
            assertTrue(cold.notes.value.isEmpty())
            val candidates = KnowledgeReferenceService(cold).candidates("")
            assertEquals(listOf("note"), candidates.map { it.id })
            assertEquals("Persisted title", candidates.single().title)
            assertEquals(listOf("note"), cold.notes.value.map { it.id })
        }

    @Test fun checkingAndFreezingTwoReferencesReadsTheSourceDirectoryOncePerAction() =
        runBlocking {
            val documents = Documents()
            val store = KnowledgeStore(documents, Documents())
            val first = store.insert(CollectedSource("first", "First", 1, "share", "", "alpha"))
            store.insert(first.copy(id = "second", rawText = "bravo", documentHash = ""))
            val service = KnowledgeReferenceService(store)
            val selected = listOf(service.select("SOURCE", "first"), service.select("SOURCE", "second"))
            documents.reads = 0
            assertTrue(service.valid(selected))
            assertEquals(2, documents.reads)
            store.save(first.copy(rawText = "delta"))
            documents.reads = 0
            assertEquals(listOf("", "bravo"), service.freeze(selected).map { it.text })
            assertEquals(2, documents.reads)
        }

    @Test fun rankedChunksAndLexicalMatchesShareOneFreshCatalogRead() =
        runBlocking {
            val documents = Documents()
            val history = Documents()
            val store = KnowledgeStore(documents, history)
            val source = store.insert(CollectedSource("same", "older", 1, "share", "", "match source", state = "READY"))
            store.insert(source.copy(id = "newer", receivedAt = 2, documentHash = ""))
            val note = KnowledgeNote("same", "note", "semantic only", 1, 2, generatedDraft = "draft")
            store.saveNote(note)
            store.saveNote(note.copy(id = "lexical", body = "match note", generatedDraft = ""))
            val sourceDoc = requireNotNull(semanticSourceDocument(source))
            val noteDoc = SemanticDocument("note:same", knowledgeHash(note.body), note.title, note.body)
            val hits =
                listOf(sourceDoc, noteDoc, sourceDoc, noteDoc).mapIndexed { index, doc ->
                    SemanticHit(
                        doc,
                        index,
                        index + 1,
                    )
                }

            documents.reads = 0
            history.reads = 0
            val (sources, notes) = store.searchSnapshot(true, true).libraryResults("match", hits)
            assertEquals(listOf("same", "newer"), sources.map { it.id })
            assertEquals(listOf("same", "lexical"), notes.map { it.id })
            assertEquals(4, documents.reads)
            assertEquals(1, history.reads)

            store.save(source.copy(rawText = "edited"))
            store.removeNote(requireNotNull(store.note("same")))
            documents.reads = 0
            val refreshed = store.searchSnapshot(true, true).libraryResults("match", hits)
            assertEquals(listOf("newer"), refreshed.first.map { it.id })
            assertEquals(listOf("lexical"), refreshed.second.map { it.id })
            assertEquals(3, documents.reads)
        }

    @Test fun agentSourceReadScansOnlyTheSourceDirectory() =
        runBlocking {
            val documents = Documents()
            val history = Documents()
            val access = agentAccess(populatedAgentStore(documents, history))
            assertEquals(
                "source same",
                access
                    .read("source", "same")
                    ?.get("text")
                    ?.jsonPrimitive
                    ?.content,
            )
            assertEquals(listOf("sources"), documents.scans)
            assertTrue(history.scans.isEmpty())
        }

    @Test fun agentBatchReadScansEachRequestedDirectoryOnceAndKeepsFrozenReferences() =
        runBlocking {
            val documents = Documents()
            val history = Documents()
            val cold = populatedAgentStore(documents, history)
            val access = agentAccess(cold)
            val keys =
                setOf(
                    "note" to "same",
                    "source" to "same",
                    "source" to "second",
                    "note" to "second",
                    "note" to "missing",
                )
            val batch = access.readDocuments(keys)
            assertEquals(keys, batch.keys)
            assertEquals(listOf("sources", "notes"), documents.scans)
            assertEquals(listOf("origins"), history.scans)
            assertEquals(4, documents.reads)
            assertEquals(
                "source second",
                batch
                    .getValue("source" to "second")
                    ?.get("text")
                    ?.jsonPrimitive
                    ?.content,
            )
            val note = requireNotNull(batch.getValue("note" to "same"))
            assertEquals("note same", note.getValue("text").jsonPrimitive.content)
            assertEquals(
                "Frozen",
                note
                    .getValue("references")
                    .jsonArray
                    .single()
                    .jsonObject
                    .getValue("title")
                    .jsonPrimitive.content,
            )
            assertNull(batch.getValue("note" to "second"))
            assertNull(batch.getValue("note" to "missing"))
            assertTrue(cold.items.value.isEmpty() && cold.notes.value.isEmpty())
        }

    private suspend fun populatedAgentStore(
        documents: Documents,
        history: Documents,
    ): KnowledgeStore {
        val writer = KnowledgeStore(documents, history)
        val evidence = KnowledgeNoteSource("same", "same", "Frozen", "", 1, "excerpt", "hash", "READY")
        for (id in listOf("same", "second", "unrelated")) {
            writer.insert(CollectedSource(id, id, 1, "share", "", "source $id"))
            writer.saveNote(
                KnowledgeNote(id, id, "note $id", 1, 2, generatedDraft = "draft"),
                listOf(evidence.copy(noteId = id)),
            )
        }
        val origin = history.read("origins/second.md", Int.MAX_VALUE)
        history.save("origins", "copy.md", origin.bytes)
        documents.scans.clear()
        history.scans.clear()
        documents.reads = 0
        return KnowledgeStore(documents, history)
    }

    private fun agentAccess(store: KnowledgeStore): KnowledgeAgentAccess {
        val prefs =
            java.lang.reflect.Proxy.newProxyInstance(
                SharedPreferences::class.java.classLoader,
                arrayOf(SharedPreferences::class.java),
            ) { _, method, _ ->
                check(method.name == "getBoolean")
                true
            } as SharedPreferences
        return KnowledgeAgentAccess(prefs, store)
    }

    private class Documents : DocumentStorage {
        val scans = mutableListOf<String>()
        var reads = 0
        private val files = linkedMapOf<String, DocumentStorage.File>()

        override fun references(directory: String) = files.keys.filter { it.substringBeforeLast('/') == directory }

        override fun list(directory: String) = references(directory).map { read(it, Int.MAX_VALUE) }

        override fun candidates(
            directory: String,
            include: (String, ByteArray, Int) -> Boolean,
        ): List<DocumentStorage.File> {
            scans += directory
            return references(directory).mapNotNull { reference ->
                val file = files.getValue(reference)
                if (include(
                        file.name,
                        file.bytes,
                        minOf(file.bytes.size, 4096),
                    )
                ) {
                    read(reference, Int.MAX_VALUE)
                } else {
                    null
                }
            }
        }

        override fun read(
            reference: String,
            maxBytes: Int,
        ): DocumentStorage.File =
            files.getValue(reference).also {
                reads++
                require(it.bytes.size <= maxBytes)
            }

        override fun save(
            directory: String,
            name: String,
            bytes: ByteArray,
            previous: DocumentStorage.File?,
            mimeType: String,
        ): DocumentStorage.File {
            val reference = previous?.reference ?: "$directory/$name"
            check(previous == null || files[reference]?.hash == previous.hash)
            return DocumentStorage.File(reference, name, bytes.copyOf(), DocumentStorage.hash(bytes)).also {
                files[reference] = it
            }
        }

        override fun delete(previous: DocumentStorage.File) {
            check(files.getValue(previous.reference).hash == previous.hash)
            files.remove(previous.reference)
        }
    }
}
