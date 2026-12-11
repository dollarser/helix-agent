package com.hilex.core.storage.knowledge

import com.hilex.core.storage.content.DOCUMENT_PREFIX_BYTES
import com.hilex.core.storage.content.DocumentDraftRecovery
import com.hilex.core.storage.content.DocumentStorage
import com.hilex.core.storage.content.readDocumentBytes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deterministic content authority tests. Platform publication is separately device-tested. */
class KnowledgeDocumentsTest {
    private val shared = MemoryDocuments()
    private val history = MemoryDocuments()
    private val store = KnowledgeStore(shared, history)

    @Test fun markdownIsTheOnlyNoteBodyAndReopensWithoutDatabase() =
        runBlocking {
            val body = "# 原文\n\n**正文**\n<!-- keep -->\n"
            store.saveNote(note(body))
            val file = shared.list("notes").single()
            assertTrue(file.bytes.toString(Charsets.UTF_8).endsWith(body))
            val reopened = KnowledgeStore(shared, history)
            reopened.refresh()
            assertEquals(
                body,
                reopened.notes.value
                    .single()
                    .body,
            )
            assertEquals(file.hash, reopened.note("note")!!.documentHash)
        }

    @Test fun externalEditIsReadAndStaleSaveCannotOverwriteIt() =
        runBlocking {
            store.saveNote(note("first"))
            val observed = store.note("note")!!
            val file = shared.list("notes").single()
            shared.save(
                "notes",
                file.name,
                file.bytes
                    .toString(Charsets.UTF_8)
                    .replace("\nfirst", "\nexternal")
                    .toByteArray(),
                file,
            )
            assertEquals("external", store.note("note")!!.body)
            expectFailure { store.saveNote(observed.copy(body = "stale")) }
            assertEquals("external", store.note("note")!!.body)
        }

    @Test fun externalRenameKeepsIdentityAndDeletionRemovesCatalogEntry() =
        runBlocking {
            store.saveNote(note("body"))
            val file = shared.list("notes").single()
            shared.save("notes", "renamed.md", file.bytes)
            shared.delete(file)
            store.refresh()
            assertEquals("body", store.note("note")!!.body)
            shared.delete(shared.list("notes").single())
            store.refresh()
            assertNull(store.note("note"))
            assertTrue(store.notes.value.isEmpty())
        }

    @Test fun duplicateIdentityBlocksOnlyItsCopiesUntilTheConflictIsRemoved() =
        runBlocking {
            store.saveNote(note("one"))
            val canonical = shared.list("notes").single()
            val original = shared.save("notes", "renamed.md", canonical.bytes)
            shared.delete(canonical)
            val copy = shared.save("notes", "conflict.md", original.bytes)
            store.saveNote(note("healthy").copy(id = "other"))
            store.refresh()
            assertEquals(listOf("other"), store.searchNotes("healthy").map { it.id })
            assertEquals(listOf("other"), store.notes.value.map { it.id })
            val expected = "DOCUMENT_DUPLICATE_IDENTITY notes/conflict.md, notes/renamed.md"
            assertEquals(expected, expectFailure { store.note("note") }.message)
            assertEquals(expected, expectFailure { store.saveNote(note("overwrite")) }.message)
            assertEquals(original.hash, shared.read(original.reference, Int.MAX_VALUE).hash)
            shared.delete(copy)
            assertEquals("one", store.note("note")!!.body)
        }

    @Test fun noteReadsLoadEachNoteAndOriginOnceAndObserveFreshOriginsByStableIdentity() =
        runBlocking {
            repeat(3) { index ->
                store.saveNote(
                    note("body-$index").copy(
                        id = "note-$index",
                        updatedAt = index.toLong(),
                        generatedDraft = if (index < 2) "draft-$index" else "",
                    ),
                )
            }
            val origin = history.list("origins").first()
            history.save("origins", "renamed.md", origin.bytes)
            history.delete(origin)
            shared.reads = 0
            history.reads = 0

            val observed = store.searchNotes("body")

            assertEquals(3, shared.reads)
            assertEquals(2, history.reads)
            assertEquals(listOf("note-2", "note-1", "note-0"), observed.map { it.id })
            assertEquals(listOf("", "draft-1", "draft-0"), observed.map { it.generatedDraft })
            val withoutOrigin = observed.first()
            assertEquals("IDLE", withoutOrigin.generationState)
            assertEquals("[]", withoutOrigin.originReferencesJson)
            assertEquals("", withoutOrigin.originSessionId)
            val stale = observed.last()
            val renamed = history.list("origins").single { it.name == "renamed.md" }
            history.save(
                "origins",
                renamed.name,
                renamed.bytes
                    .toString(Charsets.UTF_8)
                    .replace("draft-0", "external-draft")
                    .toByteArray(),
                renamed,
            )
            shared.reads = 0
            history.reads = 0
            assertEquals("external-draft", store.note(stale.id)!!.generatedDraft)
            assertEquals(3, shared.reads)
            assertEquals(2, history.reads)
            expectFailure { store.removeNote(stale) }
            assertEquals("body-0", store.note(stale.id)!!.body)
        }

    @Test fun pointReadsSkipUnrelatedBodiesAndRefreshPublishesTheCompleteLibrary() =
        runBlocking {
            val large = "x".repeat(128 * 1024)
            for (id in listOf("target", "other")) {
                store.saveNote(note(large).copy(id = id, generatedDraft = "draft"))
                store.insert(CollectedSource(id, id, 1, "share", "", "", extracted = large))
                seedAnswer(KnowledgeAnswer(id, id, 1, "READY", "[]", "{}", large))
            }
            val resolved = mutableListOf<String>()
            val reader = KnowledgeStore(shared, history) { item, _ -> item.also { resolved += it.id } }
            val file = shared.list("notes").single { it.name == "target.md" }
            shared.save("notes", "renamed.md", file.bytes)
            shared.delete(file)
            val changed = shared.list("notes").single { it.name == "renamed.md" }
            val edit = changed.bytes.copyOf().also { it[it.lastIndex] = 'y'.code.toByte() }
            shared.save("notes", changed.name, edit, changed)
            shared.bytesRead.clear()
            history.bytesRead.clear()
            assertEquals(large, reader.get("target")!!.extracted)
            assertEquals(listOf("target"), resolved)
            assertTrue(reader.note("target")!!.body.endsWith("y"))
            assertTrue(reader.noteSources("target").isEmpty())
            assertEquals(large, reader.answer("target")!!.body)
            assertEquals(DOCUMENT_PREFIX_BYTES, shared.bytesRead["sources/other.md"])
            assertEquals(2 * DOCUMENT_PREFIX_BYTES, shared.bytesRead["notes/other.md"])
            assertEquals(DOCUMENT_PREFIX_BYTES, history.bytesRead["answers/other.md"])
            assertEquals(edit.size * 2, shared.bytesRead["notes/renamed.md"])
            assertTrue(reader.items.value.isEmpty() && reader.notes.value.isEmpty() && reader.answers.value.isEmpty())
            reader.refresh()
            assertEquals(2, reader.items.value.size)
            assertEquals(2, reader.notes.value.size)
            assertEquals(2, reader.answers.value.size)
        }

    @Test fun candidateScanChargesOnlyConsumedBytesForShortEmptyAndSkippedFiles() {
        var total = 0
        for (size in listOf(0, 7, DOCUMENT_PREFIX_BYTES * 3)) {
            val before = total
            ByteArray(size).inputStream().use { input ->
                input.readDocumentBytes({ _, _ -> false }) { total = before + it }
                assertEquals(size - input.available(), total - before)
            }
        }
        assertEquals(7 + DOCUMENT_PREFIX_BYTES, total)
    }

    @Test fun longHeadersAndMalformedUtf8UseTheSameIdentityAsAFullScan() =
        runBlocking {
            val original = note("body").copy(title = "t".repeat(DOCUMENT_PREFIX_BYTES * 2))
            val encoded = KnowledgeDocumentCodec.note(original, emptyList()).toByteArray()
            val renamed = shared.save("notes", "renamed.md", encoded)
            assertEquals("body", store.note(original.id)!!.body)
            val broken = shared.save("notes", renamed.name, encoded + 0xff.toByte(), renamed)
            assertNull(store.note(original.id))
            assertEquals("DOCUMENT_INVALID_RECORD notes/renamed.md", expectFailure { store.note("renamed") }.message)
            val other = KnowledgeDocumentCodec.note(original.copy(id = "other", title = "short"), emptyList())
            shared.save("notes", renamed.name, other.toByteArray() + 0xff.toByte(), broken)
            assertNull(store.note("other"))
            assertEquals("DOCUMENT_INVALID_RECORD notes/renamed.md", expectFailure { store.note("renamed") }.message)
            store.refresh()
            assertTrue(store.notes.value.isEmpty())
        }

    @Test fun duplicateOriginIsolatesOnlyTheDependentNote() =
        runBlocking {
            store.saveNote(note("body"))
            val other = note("other").copy(id = "other", generatedDraft = "draft")
            store.saveNote(other)
            val origin = history.list("origins").single()
            val duplicate = history.save("origins", "duplicate.md", origin.bytes)
            assertEquals("body", store.note("note")!!.body)
            store.refresh()
            assertEquals(listOf("note"), store.notes.value.map { it.id })
            assertEquals(
                "DOCUMENT_DUPLICATE_IDENTITY origins/duplicate.md, origins/other.md",
                expectFailure { store.note("other") }.message,
            )
            history.delete(duplicate)
            assertEquals("draft", store.note("other")!!.generatedDraft)
        }

    @Test fun malformedOriginDoesNotPublishMissingOriginDefaults() =
        runBlocking {
            store.saveNote(note("body"))
            store.saveNote(note("other").copy(id = "other", generatedDraft = "draft"))
            val origin = history.list("origins").single()
            history.save("origins", origin.name, "unrecognized".toByteArray(), origin)
            assertEquals("body", store.note("note")!!.body)
            expectFailure { store.note("other") }
            store.refresh()
            assertEquals(listOf("note"), store.notes.value.map { it.id })
        }

    @Test fun failureDoesNotPublishSavedStateOrChangeBody() =
        runBlocking {
            store.saveNote(note("old"))
            val old = store.note("note")!!
            shared.failWrites = true
            expectFailure { store.saveNote(old.copy(body = "not saved")) }
            assertEquals("old", store.note("note")!!.body)
            assertEquals(
                "old",
                store.notes.value
                    .single()
                    .body,
            )
        }

    @Test fun privateConversationProvenanceAndAnswerHistoryNeverEnterSharedFiles() =
        runBlocking {
            store.saveNote(
                note(
                    "public body",
                ).copy(
                    originSessionId = "private-session",
                    originMessageId = "private-message",
                    originReferencesJson = "private-reference",
                    generatedDraft = "private-suggestion",
                    generationState = "RUNNING",
                ),
            )
            seedAnswer(
                KnowledgeAnswer(
                    "answer",
                    "private question",
                    1,
                    "RUNNING",
                    "private snapshots",
                    "{}",
                    "private answer",
                ),
            )
            store.recoverAnswers()
            val publicText =
                shared
                    .list("notes")
                    .single()
                    .bytes
                    .toString(Charsets.UTF_8)
            assertFalse(publicText.contains("private-"))
            assertFalse(publicText.contains("private snapshots"))
            assertTrue(shared.list("answers").isEmpty())
            assertEquals("private-session", KnowledgeStore(shared, history).note("note")!!.originSessionId)
            assertEquals("private answer", KnowledgeStore(shared, history).answer("answer")!!.body)
        }

    @Test fun noteAndFrozenSourceEvidenceAreOnePublication() =
        runBlocking {
            val evidence = KnowledgeNoteSource("note", "source", "Frozen title", "", 1, "Old content", "hash", "READY")
            store.saveNote(note("body"), listOf(evidence))
            assertEquals(listOf(evidence), KnowledgeStore(shared, history).noteSources("note"))
            assertEquals(1, shared.list("notes").size)
        }

    @Test fun repeatedAnswerSaveAndRestartUseOneRecordedNoteIdentity() =
        runBlocking {
            seedAnswer(KnowledgeAnswer("answer", "Question", 1, "READY", "[]", "{}", "Answer"))
            val id = store.saveAnswerAsNote("answer", emptyList())
            assertEquals(id, KnowledgeStore(shared, history).saveAnswerAsNote("answer", emptyList()))
            assertEquals(1, shared.list("notes").size)
        }

    @Test fun answerSaveRecoversAfterNotePublicationBeforePrivateMarker() =
        runBlocking {
            seedAnswer(KnowledgeAnswer("answer", "Question", 1, "READY", "[]", "{}", "Answer"))
            history.failAt = 3
            expectFailure { store.saveAnswerAsNote("answer", emptyList()) }
            val published = shared.list("notes").single()
            history.failAt = null
            val reopened = KnowledgeStore(shared, history)
            val id = reopened.saveAnswerAsNote("answer", emptyList())
            assertEquals(published.reference, shared.list("notes").single().reference)
            assertEquals(id, reopened.answer("answer")!!.savedNoteId)
            assertEquals("", reopened.answer("answer")!!.pendingNoteId)
        }

    @Test fun explicitSaveAfterDeletionGetsNewIdentity() =
        runBlocking {
            seedAnswer(KnowledgeAnswer("answer", "Question", 1, "READY", "[]", "{}", "Answer"))
            val first = store.saveAnswerAsNote("answer", emptyList())
            store.removeNote(store.note(first)!!)
            val second = store.saveAnswerAsNote("answer", emptyList())
            assertFalse(first == second)
            assertEquals("Answer", store.note(second)!!.body)
        }

    @Test fun interruptedAnswerIsRecoveredPrivatelyAndNotReportedReady() =
        runBlocking {
            seedAnswer(KnowledgeAnswer("answer", "Question", 1, "RUNNING", "[]", "{}", "partial"))
            store.recoverAnswers()
            assertEquals("INTERRUPTED", store.answer("answer")!!.state)
            expectFailure { store.saveAnswerAsNote("answer", emptyList()) }
            assertTrue(shared.list("notes").isEmpty())
        }

    @Test fun staleDeleteDoesNotDeleteChangedContent() =
        runBlocking {
            store.saveNote(note("one"))
            val observed = store.note("note")!!
            store.saveNote(observed.copy(body = "two"))
            expectFailure { store.removeNote(observed) }
            assertEquals("two", store.note("note")!!.body)
        }

    @Test fun sourceSearchAndUpdatesReadFilesAndRejectStaleSource() =
        runBlocking {
            val original = store.insert(CollectedSource("source", "标题", 1, "share", "", "原始文字"))
            val updated = store.save(original.copy(extracted = "提取正文", state = "READY"))
            assertEquals("source", store.search("提取").single().id)
            expectFailure { store.save(original.copy(summary = "stale")) }
            assertEquals(updated, store.get("source"))
            assertTrue(store.search("\" OR *").isEmpty())
        }

    @Test fun deleteChecksTheRevisionSelectedBeforeExternalEdit() =
        runBlocking {
            val selected = store.insert(CollectedSource("source", "title", 1, "share", "", "old"))
            val edited = store.save(selected.copy(rawText = "new"))
            assertEquals("DOCUMENT_CONFLICT_RELOAD", expectFailure { store.remove(selected) }.message)
            assertEquals(edited, store.get(selected.id))
            store.remove(edited)
            assertNull(store.get(selected.id))
        }

    @Test fun incrementalDecodeReusesHealthyDocumentAndRechecksExternallyChangedLinks() =
        runBlocking {
            store.saveNote(note("healthy"))
            val links = listOf(KnowledgeNoteSource("edited", "source", "frozen", "", 1, "", "hash", "READY"))
            val edited = note("other").copy(id = "edited")
            val original = shared.save("notes", "external.md", KnowledgeDocumentCodec.note(edited, links).toByteArray())
            val catalog = KnowledgeDocumentCatalog(shared)
            val first = catalog.records("notes")
            val wrongOwner = links.single().copy(noteId = "elsewhere")
            val invalid = KnowledgeDocumentCodec.note(edited, listOf(wrongOwner))
            shared.save("notes", original.name, invalid.toByteArray(), original)
            val next = catalog.records("notes")
            assertTrue(first.getValue("note")!!.document === next.getValue("note")!!.document)
            assertNull(next.getValue("edited"))
            expectFailure { store.note("edited") }
            val current = shared.read(original.reference, Int.MAX_VALUE)
            val duplicate = KnowledgeDocumentCodec.note(edited, links + links)
            val broken = shared.save("notes", original.name, duplicate.toByteArray(), current)
            expectFailure { store.noteSources("edited") }
            shared.save("notes", original.name, original.bytes, broken)
            assertEquals(links, store.noteSources("edited"))
        }

    @Test fun malformedFileManifestCannotBreakSearchOrReferenceResolutionForOtherSources() =
        runBlocking {
            val good = store.insert(CollectedSource("good", "match", 1, "share", "", "text"))
            val malformed = KnowledgeDocumentCodec.source(good.copy(id = "bad", filesJson = "[1]"))
            shared.save("sources", "renamed.md", malformed.toByteArray())
            val badReport = KnowledgeDocumentCodec.source(good.copy(id = "report", extraction = "{"))
            shared.save("sources", "report.md", badReport.toByteArray())
            assertEquals(listOf(good), store.search("match"))
            assertEquals("DOCUMENT_INVALID_RECORD sources/report.md", expectFailure { store.get("report") }.message)
            assertEquals("DOCUMENT_INVALID_RECORD sources/renamed.md", expectFailure { store.get("bad") }.message)
        }

    @Test fun ineligibleMatchesCannotExhaustTheRetrievalCandidateBudget() =
        runBlocking {
            val visible = store.insert(CollectedSource("visible", "title", 1, "share", "", "needle"))
            repeat(128) { index ->
                val item =
                    visible.copy(
                        id = "record-$index",
                        receivedAt = 2,
                        state = if (index % 2 == 0) "DELETING" else "READY",
                        extracted = if (index % 2 == 0) "needle" else "different searchable text",
                    )
                shared.save("sources", "${item.id}.md", KnowledgeDocumentCodec.source(item).toByteArray())
            }
            assertEquals(listOf(visible), store.retrievalCandidates(listOf("needle")))
        }

    @Test fun malformedMarkdownAndInvalidTypedMetadataLeaveHealthyRecordsUsable() =
        runBlocking {
            store.saveNote(note("body"))
            shared.save("notes", "broken.md", "unrecognized".toByteArray())
            shared.save("notes", "encoding.md", byteArrayOf(0xff.toByte()))
            val invalid = KnowledgeDocumentCodec.note(note("bad").copy(id = "invalid"), emptyList())
            val invalidLinks = invalid.replace("\"sources\":[]", "\"sources\":{}")
            shared.save("notes", "renamed.md", invalidLinks.toByteArray())
            val oversized = KnowledgeDocumentCodec.note(note("bad").copy(id = "x".repeat(101)), emptyList())
            shared.save("notes", "oversized.md", oversized.toByteArray())
            store.refresh()
            assertEquals(listOf("note"), store.notes.value.map { it.id })
            assertEquals("DOCUMENT_INVALID_RECORD notes/renamed.md", expectFailure { store.note("invalid") }.message)
            expectFailure { store.saveNote(note("replacement").copy(id = "broken")) }
            store.saveNote(store.note("note")!!.copy(body = "updated"))
            assertEquals("updated", store.searchNotes("updated").single().body)
            assertEquals(5, shared.list("notes").size)
        }

    @Test fun damagedSourceAndDuplicateAnswerLeaveOtherIdentitiesReadable() =
        runBlocking {
            val source = store.insert(CollectedSource("good", "Title", 1, "share", "", "body"))
            val encoded = KnowledgeDocumentCodec.source(source.copy(id = "bad"))
            val bad = encoded.replace("\"receivedAt\":1", "\"receivedAt\":[]")
            shared.save("sources", "renamed.md", bad.toByteArray())
            val answer = KnowledgeAnswer("answer", "Question", 1, "READY", "[]", "{}", "Body")
            seedAnswer(answer)
            history.save("answers", "copy.md", history.list("answers").single().bytes)
            seedAnswer(answer.copy(id = "other"))
            store.refresh()
            assertEquals(source, store.get("good"))
            expectFailure { store.remove(source.copy(id = "bad")) }
            assertEquals(listOf("other"), store.answers.value.map { it.id })
            assertEquals(
                "DOCUMENT_DUPLICATE_IDENTITY answers/answer.md, answers/copy.md",
                expectFailure { store.answer("answer") }.message,
            )
        }

    @Test fun storageListFailureBeforeDecodePropagatesToCaller() =
        runBlocking {
            store.saveNote(note("healthy"))
            val unavailable =
                object : DocumentStorage by shared {
                    override fun list(directory: String): List<DocumentStorage.File> {
                        if (directory == "notes") throw java.io.IOException("read failed")
                        return shared.list(directory)
                    }
                }
            try {
                KnowledgeStore(unavailable, history).refresh()
                throw AssertionError("Expected storage failure")
            } catch (failure: java.io.IOException) {
                assertEquals("read failed", failure.message)
            }
        }

    @Test fun malformedDraftLeavesOtherPendingSavesRecoverable() =
        runBlocking {
            val encoded = KnowledgeDocumentCodec.note(note("draft body"), emptyList())
            shared.save("drafts", "good", encoded.toByteArray())
            val bad = shared.save("drafts", "bad", "broken".toByteArray())
            val recovery =
                object : DocumentStorage by shared, DocumentDraftRecovery {
                    val missing = DocumentDraftRecovery.Draft.Conflict("missing", "17", true, 123L)
                    val changed = DocumentDraftRecovery.Draft.Conflict("changed", "18", false, 124L)
                    var acknowledged = false

                    override fun drafts() =
                        buildList {
                            if (!acknowledged) add(missing)
                            add(changed)
                            addAll(shared.list("drafts").map { DocumentDraftRecovery.Draft.Available(it.name, it) })
                        }

                    override fun acknowledgeMissing(token: String) {
                        check(token == missing.token)
                        acknowledged = true
                    }

                    override fun completeDraft(
                        token: String,
                        expectedHash: String,
                    ) {
                        shared.delete(shared.list("drafts").single { it.name == token && it.hash == expectedHash })
                    }
                }
            val reopened = KnowledgeStore(recovery, history)
            reopened.refresh()
            assertEquals(listOf("missing", "changed", "good"), reopened.pendingSaves.value.map { it.token })
            expectFailure { reopened.recoverSaveAsNote("changed") }
            expectFailure { reopened.recoverSaveAsNote("missing") }
            assertTrue(shared.list("notes").isEmpty())
            reopened.acknowledgeMissingSave("missing")
            val id = reopened.recoverSaveAsNote("good")
            assertEquals("draft body", reopened.note(id)!!.body)
            assertEquals(bad.hash, shared.list("drafts").single().hash)
            assertEquals(
                listOf(KnowledgeStore.PendingSave.Conflict("changed", "18", false, 124L)),
                reopened.pendingSaves.value,
            )
        }

    @Test fun ambiguousSavedNoteNeverCreatesAnotherNoteOnRetry() =
        runBlocking {
            seedAnswer(KnowledgeAnswer("answer", "Question", 1, "READY", "[]", "{}", "Body"))
            val id = store.saveAnswerAsNote("answer", emptyList())
            val original = shared.list("notes").single()
            shared.save("notes", "copy.md", original.bytes)
            expectFailure { store.saveAnswerAsNote("answer", emptyList()) }
            assertEquals(2, shared.list("notes").size)
            assertEquals(id, store.answer("answer")!!.savedNoteId)
        }

    @Test fun metadataCannotTerminateTheMarkdownComment() {
        val encoded = KnowledgeDocumentCodec.note(note("# Body").copy(title = "--> <script>"), emptyList())
        assertEquals(1, encoded.substringBefore('\n').split("-->").size - 1)
        assertEquals("--> <script>", KnowledgeDocumentCodec.note(KnowledgeDocumentCodec.decode(encoded)).title)
    }

    private fun seedAnswer(answer: KnowledgeAnswer) {
        history.save("answers", "${answer.id}.md", KnowledgeDocumentCodec.answer(answer).toByteArray())
    }

    private fun note(body: String) = KnowledgeNote("note", "Title", body, 1, 2)

    private suspend fun expectFailure(action: suspend () -> Unit): RuntimeException {
        try {
            action()
        } catch (failure: IllegalArgumentException) {
            return failure
        } catch (failure: IllegalStateException) {
            return failure
        }
        throw AssertionError("Expected explicit failure")
    }

    private class MemoryDocuments : DocumentStorage {
        private val data = linkedMapOf<String, ByteArray>()
        var failWrites = false
        var failAt: Int? = null
        var reads = 0
        private var writes = 0

        override fun references(directory: String) = data.keys.filter { it.substringBeforeLast('/') == directory }

        override fun list(directory: String) = references(directory).map { read(it, 16 * 1024 * 1024) }

        val bytesRead = mutableMapOf<String, Int>()

        override fun candidates(
            directory: String,
            include: (String, ByteArray, Int) -> Boolean,
        ): List<DocumentStorage.File> =
            references(directory).mapNotNull { reference ->
                reads++
                val name = reference.substringAfterLast('/')
                val initial = bytesRead.getOrDefault(reference, 0)
                val bytes =
                    data.getValue(reference).inputStream().use { input ->
                        val size = input.available()
                        input.readDocumentBytes({ prefix, count -> include(name, prefix, count) }) {}.also {
                            bytesRead[reference] = initial + size - input.available()
                        }
                    }
                bytes?.let { DocumentStorage.File(reference, name, it, DocumentStorage.hash(it)) }
            }

        override fun read(
            reference: String,
            maxBytes: Int,
        ): DocumentStorage.File {
            reads++
            val bytes = requireNotNull(data[reference]).copyOf()
            require(bytes.size <= maxBytes)
            return DocumentStorage.File(
                reference,
                reference.substringAfterLast('/'),
                bytes,
                DocumentStorage.hash(bytes),
            )
        }

        override fun save(
            directory: String,
            name: String,
            bytes: ByteArray,
            previous: DocumentStorage.File?,
            mimeType: String,
        ): DocumentStorage.File {
            writes++
            check(!failWrites && writes != failAt) { "Injected storage failure" }
            val ref = "$directory/$name"
            check(if (previous == null) ref !in data else read(previous.reference, Int.MAX_VALUE).hash == previous.hash)
            data[ref] = bytes.copyOf()
            return read(ref, Int.MAX_VALUE)
        }

        override fun delete(previous: DocumentStorage.File) {
            check(read(previous.reference, Int.MAX_VALUE).hash == previous.hash)
            data.remove(previous.reference)
        }
    }
}
