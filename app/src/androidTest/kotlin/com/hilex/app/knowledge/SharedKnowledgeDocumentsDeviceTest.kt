package com.hilex.app.knowledge

import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.core.storage.content.DocumentStorage
import com.hilex.core.storage.content.MediaStoreDocuments
import com.hilex.core.storage.knowledge.KnowledgeNote
import com.hilex.core.storage.knowledge.KnowledgeStore
import com.hilex.core.workspace.AtomicFileWriter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Properties
import java.util.UUID

/** Actual MediaStore, synthetic data, independent package only. No directory picker or storage permission. */
class SharedKnowledgeDocumentsDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun openingAnOriginalCannotBorrowAnotherCollectionReference() =
        fixture { _, store ->
            val otherName = "knowledge-share-other-${UUID.randomUUID()}"
            try {
                val other = MediaStoreDocuments(context, otherName)
                val file = other.save("notes", "other.md", "Other collection".toByteArray())
                val sharing = store.documents as com.hilex.core.storage.content.DocumentShareAccess
                try {
                    sharing.shareReference(file.reference)
                    fail("A resource reference must not grant another collection")
                } catch (_: IllegalStateException) {
                    assertEquals("Other collection", other.read(file.reference, 100).bytes.toString(Charsets.UTF_8))
                }
            } finally {
                clearKnowledgeDocuments(context, otherName)
            }
        }

    @Test fun sharedMarkdownHasRealPublicPlacementAndNoRoomBody() =
        fixture { name, store ->
            store.saveNote(KnowledgeNote("note", "合成笔记", "# Shared\n\nSynthetic body", 1, 2))
            val file = store.documents.list("notes").single()
            val uri =
                ContentUris.withAppendedId(
                    MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    file.reference.toLong(),
                )
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)!!.use {
                check(it.moveToFirst())
                assertEquals("Documents/Hilex/$name/notes/", it.getString(0))
            }
            val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
            assertTrue(text.endsWith("# Shared\n\nSynthetic body"))
            assertFalse(context.getDatabasePath(name).exists())
            assertEquals("# Shared\n\nSynthetic body", KnowledgeStore(context, name).note("note")!!.body)
        }

    @Test fun externalEditRenameAndDeleteAreReflectedWithoutOverwritingDraft() =
        fixture { name, store ->
            store.saveNote(KnowledgeNote("note", "Synthetic", "old", 1, 2))
            val observed = store.note("note")!!
            val file = store.documents.list("notes").single()
            val uri =
                ContentUris.withAppendedId(
                    MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    file.reference.toLong(),
                )
            context.contentResolver.openOutputStream(uri, "rwt")!!.use {
                it.write(
                    file.bytes
                        .toString(Charsets.UTF_8)
                        .replace("\nold", "\nnew")
                        .toByteArray(),
                )
            }
            assertEquals("new", store.note("note")!!.body)
            var refused = false
            try {
                store.saveNote(observed.copy(body = "stale editor"))
            } catch (_: IllegalStateException) {
                refused = true
            }
            assertTrue(refused)
            val renamed = renameFixture(uri, name)
            val renamedFile = store.documents.list("notes").single()
            assertEquals(ContentUris.parseId(renamed).toString(), renamedFile.reference)
            assertTrue(renamedFile.name.startsWith("renamed."))
            assertEquals("new", store.note("note")!!.body)
            assertEquals(1, context.contentResolver.delete(renamed, null, null))
            store.refresh()
            assertNull(store.note("note"))
        }

    private fun renameFixture(
        original: Uri,
        namespace: String,
    ): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, "renamed.md") }
        if (Build.VERSION.SDK_INT > Build.VERSION_CODES.Q) {
            // Finish the external writer's close-triggered scan before moving its old path.
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            val command = "content call --uri content://media --method wait_for_idle"
            android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use {
                assertEquals("Result: null", it.bufferedReader().readText().trim())
            }
            assertEquals(1, resolver.update(original, values, null, null))
            return original
        }
        // Q file managers can replace the file under a new name; the row identity changes.
        val bytes = requireNotNull(resolver.openInputStream(original)).use { it.readBytes() }
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, "Documents/Helix/$namespace/notes/")
        values.put(MediaStore.MediaColumns.MIME_TYPE, "text/markdown")
        values.put(MediaStore.MediaColumns.IS_PENDING, 1)
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val renamed = requireNotNull(resolver.insert(collection, values))
        requireNotNull(resolver.openOutputStream(renamed)).use { it.write(bytes) }
        assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(renamed)).use { it.readBytes() })
        val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        assertEquals(1, resolver.update(renamed, publish, null, null))
        assertEquals(1, resolver.delete(original, null, null))
        return renamed
    }

    @Test fun preparedPublicationRecoversOriginalIdentityWithoutReexecutingBusinessAction() =
        fixture { name, store ->
            store.saveNote(KnowledgeNote("note", "Synthetic", "old", 1, 2))
            val old = store.documents.list("notes").single()
            val next = prepareKnowledgeSave(context, name, old, "new")
            val recovered = MediaStoreDocuments(context, name).list("notes").single()
            assertEquals(next.toString(), recovered.reference)
            assertTrue(recovered.bytes.toString(Charsets.UTF_8).endsWith("\nnew"))
            assertEquals("new", KnowledgeStore(context, name).note("note")!!.body)
            val documents = MediaStoreDocuments(context, name)
            val fresh = documents.save("notes", recovered.name, "distinct".toByteArray())
            assertEquals(setOf(recovered.reference, fresh.reference), documents.references("notes").toSet())
            assertEquals(next, ContentUris.parseId(Uri.parse(documents.shareReference(recovered.reference))))
            assertArrayEquals(recovered.bytes, documents.read(recovered.reference, 4096).bytes)
            assertArrayEquals("distinct".toByteArray(), documents.read(fresh.reference, 4096).bytes)
            assertFalse(java.io.File(context.noBackupFilesDir, "document-publication/$name.properties").exists())
        }

    @Test fun draftRecoveryDoesNotAcquireInstanceMonitorInsidePublicationLock() =
        fixture { name, store ->
            store.saveNote(KnowledgeNote("note", "Synthetic", "old", 1, 2))
            val documents = MediaStoreDocuments(context, name)
            val old = documents.list("notes").single()
            prepareKnowledgeSave(context, name, old, "new")
            val worker =
                java.util.concurrent.Executors
                    .newSingleThreadExecutor()
            try {
                // Hold the monitor previously acquired by catalog/save calls. Recovery must finish
                // its nested row reads while that monitor is held, without forming a wait cycle.
                synchronized(documents) {
                    val result = worker.submit<Boolean> { documents.drafts().isEmpty() }
                    assertTrue(result.get(10, java.util.concurrent.TimeUnit.SECONDS))
                }
                assertEquals("new", store.note("note")!!.body)
            } finally {
                worker.shutdownNow()
            }
        }

    @Test fun missingAndChangedPublicationsAreIsolatedWithoutReplayingEitherSave() =
        fixture { name, store ->
            store.saveNote(KnowledgeNote("note", "Synthetic", "old", 1, 2))
            val old = store.documents.list("notes").single()
            val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val missing = prepareKnowledgeSave(context, name, old, "missing")
            assertEquals(1, context.contentResolver.delete(ContentUris.withAppendedId(collection, missing), null, null))
            store.refresh()
            val changed = prepareKnowledgeSave(context, name, old, "changed")
            val changedUri = ContentUris.withAppendedId(collection, changed)
            context.contentResolver.openOutputStream(changedUri, "rwt")!!.use { it.write("edited".toByteArray()) }
            val reopened = KnowledgeStore(context, name)
            reopened.refresh()
            val conflicts = reopened.pendingSaves.value.filterIsInstance<KnowledgeStore.PendingSave.Conflict>()
            val absent = conflicts.single { it.missing }
            val edited = conflicts.single { !it.missing }
            assertEquals(missing.toString(), absent.reference)
            assertEquals(changed.toString(), edited.reference)
            reopened.saveNote(KnowledgeNote("independent", "Other", "unrelated", 1, 2))
            assertTrue(runCatching { reopened.acknowledgeMissingSave(edited.token) }.isFailure)
            reopened.acknowledgeMissingSave(absent.token)
            assertEquals(listOf(edited), reopened.pendingSaves.value)
            assertEquals("old", reopened.note("note")!!.body)
            assertEquals(2, reopened.documents.list("notes").size)
            assertEquals(
                "edited",
                reopened.documents
                    .read(edited.reference, 128)
                    .bytes
                    .decodeToString(),
            )
        }

    @Test fun recoveryRetainsBothVersionsIfOldContentChanged() =
        fixture { name, store ->
            store.saveNote(KnowledgeNote("note", "Synthetic", "old", 1, 2))
            val old = store.documents.list("notes").single()
            val next = prepareKnowledgeSave(context, name, old, "new")
            val oldUri =
                ContentUris.withAppendedId(
                    MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    old.reference.toLong(),
                )
            context.contentResolver.openOutputStream(oldUri, "rwt")!!.use {
                it.write(
                    old.bytes
                        .toString(Charsets.UTF_8)
                        .replace("\nold", "\nexternal")
                        .toByteArray(),
                )
            }
            try {
                val active = MediaStoreDocuments(context, name).list("notes").single()
                assertTrue(active.bytes.toString(Charsets.UTF_8).endsWith("\nexternal"))
                store.refresh()
                val pending = store.pendingSaves.value.single() as KnowledgeStore.PendingSave.Recoverable
                store.saveNote(KnowledgeNote("unrelated", "Unrelated", "Still usable", 1, 2))
                val recoveredId = store.recoverSaveAsNote(pending.token)
                assertEquals("new", store.note(recoveredId)!!.body)
                assertEquals("external", store.note("note")!!.body)
                assertTrue(store.pendingSaves.value.isEmpty())
                verifyArchive(name, store, pending, next, recoveredId)
                assertTrue(
                    context.contentResolver
                        .openInputStream(oldUri)!!
                        .use {
                            it.readBytes().toString(Charsets.UTF_8)
                        }.endsWith("\nexternal"),
                )
            } finally {
                // Exact owned pending row; this is fixture cleanup, never production recovery policy.
                context.contentResolver.delete(
                    ContentUris.withAppendedId(
                        MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                        next,
                    ),
                    null,
                    null,
                )
            }
        }

    private suspend fun verifyArchive(
        name: String,
        store: KnowledgeStore,
        pending: KnowledgeStore.PendingSave.Recoverable,
        next: Long,
        recoveredId: String,
    ) {
        val archive = store.documents.list("recovered").single()
        assertEquals(pending.hash, DocumentStorage.hash(archive.bytes))
        val nextUri =
            ContentUris.withAppendedId(
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                next,
            )
        if (Build.VERSION.SDK_INT != Build.VERSION_CODES.Q) {
            assertEquals(next.toString(), archive.reference)
            context.contentResolver.openInputStream(nextUri)!!.use { assertArrayEquals(archive.bytes, it.readBytes()) }
            return
        }
        assertTrue(archive.reference != next.toString())
        assertTrue(archive.name.startsWith(pending.token))
        context.contentResolver.query(nextUri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)!!.use {
            assertFalse(it.moveToFirst())
        }
        // Reopen at the last crash boundary: the verified archive exists and the old pending row is gone.
        val receipt =
            java.io.File(
                context.noBackupFilesDir,
                "document-publication/$name.properties.drafts/${pending.token}.properties",
            )
        val record =
            Properties().apply {
                setProperty("format", "1")
                setProperty("new", next.toString())
                setProperty("hash", pending.hash)
                setProperty("archive", archive.reference)
            }
        val encoded = java.io.ByteArrayOutputStream().also { record.store(it, null) }
        AtomicFileWriter.writeAtomic(receipt.toPath(), encoded.toByteArray())
        val reopened = KnowledgeStore(context, name)
        reopened.refresh()
        assertEquals(pending, reopened.pendingSaves.value.single())
        assertEquals(recoveredId, reopened.recoverSaveAsNote(pending.token))
        assertEquals(
            archive.reference,
            reopened.documents
                .list("recovered")
                .single()
                .reference,
        )
        assertTrue(reopened.pendingSaves.value.isEmpty())
    }

    private fun fixture(block: suspend (String, KnowledgeStore) -> Unit) =
        runBlocking {
            check(context.packageName.endsWith(".asrvalidation"))
            val name = "knowledge-documents-${UUID.randomUUID()}"
            try {
                block(name, KnowledgeStore(context, name))
            } finally {
                clearKnowledgeDocuments(context, name)
            }
        }
}
