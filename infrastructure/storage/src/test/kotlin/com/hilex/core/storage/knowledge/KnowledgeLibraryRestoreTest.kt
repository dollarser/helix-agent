package com.hilex.core.storage.knowledge

import com.hilex.core.model.input.MAX_KNOWLEDGE_ORIGINAL_BYTES
import com.hilex.core.storage.content.DocumentStorage
import com.hilex.core.storage.content.copyVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class KnowledgeLibraryRestoreTest {
    private val source = TestDocuments()
    private val target = TestDocuments()
    private val history = TestDocuments()
    private val store = KnowledgeStore(target, history)
    private val note = KnowledgeNote("stable-note", "Title", "# Preserved", 1, 2, kind = "KNOWLEDGE")

    private fun fixture(attachment: Boolean = true) {
        source.save("notes", "renamed.md", KnowledgeDocumentCodec.note(note, emptyList()).toByteArray())
        val item =
            CollectedSource(
                "stable-source",
                "Original",
                3,
                "share",
                "",
                "raw",
                filesJson =
                    if (attachment) {
                        """[{"name":"document.txt","mime":"text/plain","reference":"old-row-42"}]"""
                    } else {
                        "[]"
                    },
                state = "READY",
                extracted = "extracted",
                summary = "summary",
            )
        source.save("sources", "source.md", KnowledgeDocumentCodec.source(item).toByteArray())
        if (attachment) source.save("originals/stable-source", "0.txt", "original bytes".toByteArray())
    }

    @Test fun postImagesAreLocalScopedVerifiedAndPortable() =
        runBlocking {
            val bytes = ByteArray(10 * 1024 * 1024 + 1) { it.toByte() }
            val id = "post"
            rejects { source.storePostImage(id, ByteArray(MAX_KNOWLEDGE_ORIGINAL_BYTES + 1)) }
            val hash = source.storePostImage(id, bytes)
            val item =
                CollectedSource(
                    id,
                    "Garden",
                    1,
                    "share",
                    "",
                    "",
                    state = "READY",
                    postMedia = listOf(PostMedia(PostMediaKind.IMAGE, hash, 0)),
                )
            source.save("sources", "$id.md", KnowledgeDocumentCodec.source(item).toByteArray())
            assertEquals(hash, source.storePostImage(id, bytes))
            assertEquals(1, source.references("originals/$id").size)
            assertEquals(1, store.restoreLibrary(source))
            val reopened = store.get(id)!!
            assertTrue(target.readPostImage(reopened, 0).contentEquals(bytes))
            target.storePostImage(id, "superseded".toByteArray())
            assertEquals(1, store.backupLibrary().keys.count { it.startsWith("library/originals/") })
            assertFalse(store.backupLibrary(false).keys.any { it.startsWith("library/originals/") })
            assertTrue(runCatching { target.readPostImage(reopened.copy(id = "other"), 0) }.isFailure)
            val url = "https://example.invalid/image.png"
            assertTrue(
                runCatching {
                    target.readPostImage(reopened.copy(postMedia = listOf(PostMedia(PostMediaKind.IMAGE, url, 0))), 0)
                }.isFailure,
            )
            target.allowReads = false
            assertTrue(runCatching { target.readPostImage(reopened, 0) }.exceptionOrNull() is SecurityException)
            target.allowReads = true
            val changed = "shared user edit".toByteArray()
            target.replace("originals/$id/post-$hash.bin", changed)
            assertTrue(runCatching { target.storePostImage(id, bytes) }.isFailure)
            assertTrue(runCatching { store.restoreLibrary(source) }.isFailure)
            assertTrue(runCatching { store.backupLibrary() }.isFailure)
            assertTrue(target.read("originals/$id/post-$hash.bin", 100).bytes.contentEquals(changed))
        }

    @Test fun mixedPostOrderAndVideoBytesSurviveBoundedBackupAndRestore() =
        runBlocking {
            val bytes = ByteArray(13 * 1024 * 1024) { it.toByte() }
            val hash = DocumentStorage.hash(bytes)
            val image = PostMedia(PostMediaKind.IMAGE, source.storePostImage("post", byteArrayOf(1)), 2)
            val video = PostMedia(PostMediaKind.VIDEO, hash, 0)
            val item =
                CollectedSource("post", "Post", 1, "share", "", "", state = "READY", postMedia = listOf(video, image))
            source.save("sources", "post.md", KnowledgeDocumentCodec.source(item).toByteArray())
            source.save("originals/post", "video-$hash.bin", bytes)
            assertEquals(1, store.restoreLibrary(source))
            assertEquals(listOf(video, image), store.get("post")!!.postMedia)
            assertTrue(store.backupLibrary().getValue("library/originals/post/video-$hash.bin").contentEquals(bytes))
            assertTrue(
                runCatching { KnowledgeDocumentCodec.source(item.copy(postMedia = listOf(image, video))) }.isFailure,
            )
            val oversized = ByteArray(MAX_KNOWLEDGE_ORIGINAL_BYTES + 1)
            val largerHash = DocumentStorage.hash(oversized)
            target.save("originals/post", "video-$largerHash.bin", oversized)
            target.replace(
                target.references("sources").single(),
                KnowledgeDocumentCodec
                    .source(
                        item.copy(postMedia = listOf(video.copy(hash = largerHash))),
                    ).toByteArray(),
            )
            assertTrue(runCatching { store.backupLibrary() }.isFailure)
            assertFalse(store.backupLibrary(false).keys.any { it.startsWith("library/originals/") })
        }

    @Test fun videoCopyUsesActualStreamSizeAndContentIdentity() {
        val bytes = ByteArray(8193) { it.toByte() }
        val output = java.io.ByteArrayOutputStream()
        assertEquals(DocumentStorage.hash(bytes), bytes.inputStream().copyVideo(output, bytes.size))
        assertTrue(output.toByteArray().contentEquals(bytes))
        assertTrue(runCatching { bytes.inputStream().copyVideo(limit = bytes.size - 1) }.isFailure)
        assertTrue(runCatching { byteArrayOf().inputStream().copyVideo() }.isFailure)
    }

    @Test fun restoresStableIdentityOriginalsAndRebuildsIndexWithoutPrivateHistory() =
        runBlocking {
            fixture()
            source.save("answers", "private-history.md", "must not be imported".toByteArray())
            val before = source.snapshot()
            assertEquals(2, store.restoreLibrary(source))
            val reopened = KnowledgeStore(target, TestDocuments())
            reopened.refresh()
            assertEquals(
                note.id,
                reopened.notes.value
                    .single()
                    .id,
            )
            assertEquals(note.body, reopened.searchNotes("Preserved").single().body)
            val restored = reopened.get("stable-source")!!
            assertTrue(restored.filesJson.contains("originals/stable-source/0.txt"))
            assertFalse(restored.filesJson.contains("old-row-42"))
            assertEquals(
                "original bytes",
                target
                    .list("originals/stable-source")
                    .single()
                    .bytes
                    .toString(Charsets.UTF_8),
            )
            assertEquals(before, source.snapshot())
            assertTrue(history.snapshot().isEmpty())
            assertTrue(target.list("answers").isEmpty())
        }

    @Test fun backupPreflightDoesNotPublishAndSnapshotExcludesPrivateHistory() =
        runBlocking {
            fixture()
            assertEquals(2, store.preflightLibrary(source))
            assertTrue(target.snapshot().isEmpty())
            store.restoreLibrary(source)
            val archive = store.backupLibrary()
            assertTrue(archive.keys.any { it.startsWith("library/notes/") })
            assertTrue(archive.keys.any { it.startsWith("library/originals/") })
            assertFalse(archive.keys.any { it.contains("answers/") || it.contains("origins/") })
        }

    @Test fun portableTextRestoreKeepsKnowledgeUsableWithoutInventingOriginalAccess() =
        runBlocking {
            fixture()
            source.list("originals/stable-source").forEach(source::delete)
            assertEquals(2, PortableKnowledgeRestore.preflight(source, target, originalsIncluded = false))
            assertTrue(target.snapshot().isEmpty())
            assertEquals(2, PortableKnowledgeRestore.publish(source, target, originalsIncluded = false))
            val restored = store.get("stable-source")!!
            assertEquals("extracted", restored.extracted)
            assertTrue(restored.filesJson.contains("unavailable:backup:stable-source:0"))
            assertFalse(restored.filesJson.contains("old-row-42"))
            assertTrue(target.list("originals/stable-source").isEmpty())
            assertEquals(2, PortableKnowledgeRestore.publish(source, target, originalsIncluded = false))
            assertFalse(store.backupLibrary(includeOriginals = false).keys.any { it.startsWith("library/originals/") })
        }

    @Test fun textOnlyThenFullRestoresReferenceOnceAndRejectsConflictingSource() =
        runBlocking {
            fixture()
            val original = source.list("originals/stable-source").single()
            source.delete(original)
            PortableKnowledgeRestore.publish(source, target, false)
            val missing = mutableListOf<String>()
            val partial = store.backupLibrary(onMissing = { missing += it })
            assertEquals(listOf("stable-source/0"), missing)
            assertFalse(partial.keys.any { it.startsWith("library/originals/") })
            source.save("originals/stable-source", original.name, original.bytes)
            assertEquals(2, store.preflightLibrary(source))
            assertEquals(2, store.restoreLibrary(source))
            val local = target.list("originals/stable-source").single()
            assertTrue(store.get("stable-source")!!.filesJson.contains(local.reference))
            assertTrue(original.bytes.contentEquals(local.bytes))
            val after = target.snapshot()
            assertEquals(2, store.restoreLibrary(source))
            assertEquals(after, target.snapshot())
            val file = source.list("sources").single()
            source.replace(
                file.reference,
                file.bytes
                    .decodeToString()
                    .replace("Original", "Different")
                    .toByteArray(),
            )
            rejects { store.preflightLibrary(source) }
            assertEquals(after, target.snapshot())
        }

    @Test fun omittedPostMediaSurvivesFullExportAndCanBeReplenished() =
        runBlocking {
            val bytes = byteArrayOf(7)
            val media = PostMedia(PostMediaKind.IMAGE, DocumentStorage.hash(bytes), 0)
            val video = media.copy(kind = PostMediaKind.VIDEO, index = 1)
            val post = CollectedSource("post", "Post", 1, "share", "", "body", postMedia = listOf(media, video))
            source.save("sources", "post.md", KnowledgeDocumentCodec.source(post).toByteArray())
            source.save("notes", "note.md", KnowledgeDocumentCodec.note(note, emptyList()).toByteArray())
            PortableKnowledgeRestore.publish(source, target, false)
            val other = CollectedSource("other", "Other post", 2, "share", "", "intact", postMedia = listOf(media))
            store.insert(other)
            target.storePostImage(other.id, bytes)
            val missing = mutableListOf<String>()
            val archive = store.backupLibrary(onMissing = { missing += it })
            assertEquals(2, missing.size)
            val exported = TestDocuments()
            archive.forEach { (path, data) ->
                val local = path.removePrefix("library/")
                exported.save(local.substringBeforeLast('/'), local.substringAfterLast('/'), data)
            }
            val fresh = KnowledgeStore(TestDocuments(), TestDocuments())
            assertEquals(3, fresh.restoreLibrary(exported))
            assertEquals(note.body, fresh.note(note.id)!!.body)
            assertTrue(fresh.documents.readPostImage(fresh.get(other.id)!!, 0).contentEquals(bytes))
            assertEquals(post.postMedia.map { it.copy(omittedFromBackup = true) }, fresh.get(post.id)!!.postMedia)
            rejects { store.restoreLibrary(source) }
            source.storePostImage(post.id, bytes)
            source.save("originals/post", "video-${video.hash}.bin", bytes)
            store.restoreLibrary(source)
            assertEquals(post.postMedia, store.get(post.id)!!.postMedia)
            target.delete(target.list("originals/post").first())
            assertTrue(runCatching { store.backupLibrary() }.isFailure)
        }

    @Test fun retryDoesNotDuplicateAlreadyRestoredRecords() =
        runBlocking {
            fixture()
            store.restoreLibrary(source)
            val before = target.snapshot()
            assertEquals(2, store.restoreLibrary(source))
            assertEquals(before, target.snapshot())
        }

    @Test fun semanticallyIdenticalSourceKeepsExternalFormattingOnRetry() =
        runBlocking {
            fixture()
            store.restoreLibrary(source)
            val file = target.list("sources").single()
            val formatted = file.bytes.toString(Charsets.UTF_8).replace("\"format\":\"1\"", "\"format\": \"1\"")
            target.replace(file.reference, formatted.toByteArray())
            val before = target.snapshot()
            assertEquals(2, store.restoreLibrary(source))
            assertEquals(before, target.snapshot())
        }

    @Test fun providerAddedMimeExtensionDoesNotChangeAttachmentIdentityOnRetry() =
        runBlocking {
            fixture()
            target.appendExtension = true
            store.restoreLibrary(source)
            val before = target.snapshot()
            assertEquals(2, store.restoreLibrary(source))
            assertEquals(before, target.snapshot())
            assertEquals(1, target.list("originals/stable-source").size)
        }

    @Test fun providerReplacedMimeExtensionKeepsTheSameSlotAndRejectsDifferentBytes() =
        runBlocking {
            fixture()
            target.replaceExtension = true
            store.restoreLibrary(source)
            val before = target.snapshot()
            assertEquals(2, store.restoreLibrary(source))
            assertEquals(before, target.snapshot())
            val original = target.references("originals/stable-source").single()
            target.replace(original, "external edit".toByteArray())
            val edited = target.snapshot()
            rejects { store.restoreLibrary(source) }
            assertEquals(edited, target.snapshot())
        }

    @Test fun damagedUnrelatedDestinationSurvivesRestoreWhileReservedIdentityBlocksPublish() =
        runBlocking {
            fixture(false)
            val unrelated = target.save("notes", "damaged.md", byteArrayOf(0xff.toByte()))
            val collision = target.save("notes", "stable-note.md", "broken".toByteArray())
            val before = target.snapshot()
            rejects { store.restoreLibrary(source) }
            assertEquals(before, target.snapshot())
            target.delete(collision)
            assertEquals(2, store.restoreLibrary(source))
            assertEquals(unrelated.hash, target.read(unrelated.reference, 100).hash)
            assertEquals(note.body, store.note(note.id)!!.body)
        }

    @Test fun conflictingDestinationRejectsBeforeCopyingAnyAttachments() =
        runBlocking {
            fixture()
            store.saveNote(note.copy(body = "different"))
            val before = target.snapshot()
            rejects { store.restoreLibrary(source) }
            assertEquals(before, target.snapshot())
        }

    @Test fun missingAttachmentAndInvalidDirectoryAreNotEmptySuccess() =
        runBlocking {
            fixture()
            source.delete(source.list("originals/stable-source").single())
            rejects { store.restoreLibrary(source) }
            assertTrue(target.snapshot().isEmpty())
            rejects { store.restoreLibrary(TestDocuments()) }
        }

    @Test fun lostPermissionBeforeVerificationPublishesNothing() =
        runBlocking {
            fixture()
            source.onRead = { source.allowReads = false }
            try {
                store.restoreLibrary(source)
                error("Expected permission failure")
            } catch (_: SecurityException) {
                assertTrue(target.snapshot().isEmpty())
            }
        }

    @Test fun changedSourceBeforePublicationIsRejected() =
        runBlocking {
            fixture(false)
            source.onRead = { path ->
                if (path == "notes/renamed.md") {
                    source.replace(path, "changed after listing".toByteArray())
                }
            }
            rejects { store.restoreLibrary(source) }
            assertTrue(target.snapshot().isEmpty())
        }

    @Test fun interruptedPublicationCanResumeWithoutOverwritingOrDuplicating() =
        runBlocking {
            fixture()
            target.failAt = 2
            rejects { store.restoreLibrary(source) }
            assertEquals(1, target.snapshot().size)
            target.failAt = null
            assertEquals(2, store.restoreLibrary(source))
            assertEquals(3, target.snapshot().size)
        }

    @Test fun cancellationDuringPreflightDoesNotPublish() =
        runBlocking {
            fixture()
            val job =
                launch {
                    source.onRead = { coroutineContext[Job]!!.cancel(CancellationException("fixture cancel")) }
                    store.restoreLibrary(source)
                }
            job.join()
            assertTrue(job.isCancelled)
            assertTrue(target.snapshot().isEmpty())
        }

    @Test fun oversizedNoteCannotPublishAnUnreadableCatalog() =
        runBlocking {
            val huge = note.copy(body = "a".repeat(4 * 1024 * 1024))
            source.save("notes", "huge.md", KnowledgeDocumentCodec.note(huge, emptyList()).toByteArray())
            rejects { store.restoreLibrary(source) }
            assertTrue(target.snapshot().isEmpty())
        }

    @Test fun interruptedSourceWorkIsNotAutomaticallyResumedAsAnEffect() =
        runBlocking {
            fixture(false)
            val file = source.list("sources").single()
            source.replace(
                file.reference,
                file.bytes
                    .toString(Charsets.UTF_8)
                    .replace("READY", "DELETING")
                    .toByteArray(),
            )
            store.restoreLibrary(source)
            assertEquals("INCOMPLETE", store.get("stable-source")!!.state)
            assertTrue(store.unfinished().isEmpty())
        }

    @Test fun originalsUseBinaryReadLimitRatherThanTextCatalogLimit() =
        runBlocking {
            fixture()
            source.replace("originals/stable-source/0.txt", ByteArray(5 * 1024 * 1024) { 1 })
            target.listedBytes = 4 * 1024 * 1024
            assertEquals(2, store.restoreLibrary(source))
            val original = target.references("originals/stable-source").single()
            assertEquals(5 * 1024 * 1024, target.read(original, 16 * 1024 * 1024).bytes.size)
            assertEquals(2, store.restoreLibrary(source))
        }

    private suspend fun rejects(action: suspend () -> Unit) {
        try {
            action()
            fail("Expected restore failure")
        } catch (_: IllegalArgumentException) {
        } catch (_: IllegalStateException) {
        }
    }

    private class TestDocuments : DocumentStorage {
        private val files = linkedMapOf<String, ByteArray>()
        var failAt: Int? = null
        var allowReads = true
        var appendExtension = false
        var replaceExtension = false
        var listedBytes = 16 * 1024 * 1024
        var onRead: ((String) -> Unit)? = null
        private var writes = 0

        fun snapshot() = files.mapValues { DocumentStorage.hash(it.value) }

        fun replace(
            path: String,
            bytes: ByteArray,
        ) {
            files[path] = bytes.copyOf()
        }

        override fun references(directory: String) = files.keys.filter { it.substringBeforeLast('/') == directory }

        override fun list(directory: String) = references(directory).map { file(it, listedBytes) }

        override fun read(
            reference: String,
            maxBytes: Int,
        ): DocumentStorage.File {
            onRead?.invoke(reference)
            return file(reference, maxBytes)
        }

        private fun file(
            reference: String,
            maxBytes: Int,
        ): DocumentStorage.File {
            if (!allowReads) throw SecurityException("fixture revoked")
            val bytes = requireNotNull(files[reference]).copyOf()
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
            check(writes != failAt)
            val actual =
                when {
                    replaceExtension && directory.startsWith("originals/") -> name.substringBefore('.') + ".bin"
                    appendExtension && directory.startsWith("originals/") -> "$name.txt"
                    else -> name
                }
            val path = "$directory/$actual"
            if (previous == null) {
                check(path !in files)
            } else {
                check(file(previous.reference, Int.MAX_VALUE).hash == previous.hash && previous.reference == path)
            }
            files[path] = bytes.copyOf()
            return file(path, Int.MAX_VALUE)
        }

        override fun delete(previous: DocumentStorage.File) {
            files.remove(previous.reference)
        }
    }
}
