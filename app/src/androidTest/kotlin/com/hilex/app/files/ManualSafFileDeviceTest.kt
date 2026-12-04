package com.hilex.app.files

import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.core.workspace.WorkspaceFileBackend
import com.hilex.feature.files.SafGrantStore
import com.hilex.feature.files.SafTreeGrantCheck
import com.hilex.feature.files.SafTreeGrantFacts
import com.hilex.feature.files.SafTreeScopeService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Real ContentResolver/DocumentsContract calls; grant state is controlled independently. */
class ManualSafFileDeviceTest {
    @Test fun treeFilesAndDirectoriesCanBeCreatedCopiedMovedAndDeleted() {
        withBackend { backend, ops, id ->
            ops.mkdir(id, "", "source")
            backend.create("source/a.txt", false)
            backend.write("source/a.txt").use { it.write("SAF byte verification".toByteArray()) }
            ops.mkdir(id, "source", "empty")
            ops.transfer(id, "source", id, "copy", false, false)
            assertEquals("SAF byte verification", backend.read("copy/a.txt").bufferedReader().use { it.readText() })
            assertTrue(backend.stat("copy/empty")!!.directory)
            assertThrows(java.nio.file.FileAlreadyExistsException::class.java) {
                ops.transfer(id, "source", id, "copy", false, false)
            }
            ops.transfer(id, "copy", id, "renamed", true, false)
            assertFalse(ops.exists(id, "copy"))
            ops.transfer(id, "source/a.txt", id, "renamed/a.txt", true, true)
            assertFalse(ops.exists(id, "source/a.txt"))
            ops.delete(id, "renamed")
            assertFalse(ops.exists(id, "renamed"))
            ops.delete(id, "source")
        }
    }

    @Test fun readOnlyOrRevokedGrantCannotMutateExistingDocuments() {
        withBackend { backend, ops, id ->
            backend.create("original.txt", false)
            backend.write("original.txt").use { it.write("keep".toByteArray()) }
            writable = false
            assertFalse(ops.canWrite(id))
            assertThrows(Exception::class.java) { ops.delete(id, "original.txt") }
            assertThrows(Exception::class.java) { ops.mkdir(id, "", "denied") }
            assertEquals("keep", backend.read("original.txt").bufferedReader().use { it.readText() })
            live = false
            assertThrows(Exception::class.java) { backend.read("original.txt") }
            live = true
            writable = true
            ops.delete(id, "original.txt")
        }
    }

    @Test fun createOnlyWritesTheNewDocumentAndPreservesAnExistingOne() {
        withBackend { backend, _, _ ->
            val path = "exclusive.txt"
            backend.createNewOutput(path).use { it.write("first".toByteArray()) }
            assertThrows(com.hilex.core.workspace.WriteDestinationExists::class.java) {
                backend.createNewOutput(path).use { it.write("second".toByteArray()) }
            }
            assertEquals("first", backend.read(path).bufferedReader().use { it.readText() })
        }
    }

    @Test fun unsupportedRenameRetainsTheSource() {
        withBackend { backend, ops, id ->
            backend.create("no-rename.txt", false)
            backend.write("no-rename.txt").use { it.write("preserve".toByteArray()) }
            assertThrows(IllegalArgumentException::class.java) {
                ops.transfer(id, "no-rename.txt", id, "new.txt", true, false)
            }
            assertEquals("preserve", backend.read("no-rename.txt").bufferedReader().use { it.readText() })
            assertFalse(ops.exists(id, "new.txt"))
        }
    }

    @Test fun deleteOnlyFlagNeverAuthorizesOverwrite() {
        withBackend { backend, _, _ ->
            backend.create("delete-only.txt", false)
            assertThrows(IllegalArgumentException::class.java) { backend.write("delete-only.txt") }
            assertEquals(0L, backend.stat("delete-only.txt")!!.size)
            backend.delete("delete-only.txt")
            assertEquals(null, backend.stat("delete-only.txt"))
        }
    }

    @Test fun workspaceAdapterSharesTheProviderAndRestoresVerifiedBackup() {
        withBackend { backend, _, id ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val metadata = File(context.cacheDir, "workspace-trash-${UUID.randomUUID()}")

            fun store() =
                com.hilex.core.workspace.WorkspaceArtifactStore(
                    com.hilex.core.workspace
                        .ScopeRootResolver { error("SAF cannot resolve a local cwd") },
                    documentBackend = { backend },
                    metadataRoot = { metadata.toPath() },
                )
            try {
                val path =
                    com.hilex.core.workspace
                        .FileScopePath(id, "workspace.txt")
                store().writeArtifact(
                    path,
                    "preserve".toByteArray(),
                    com.hilex.core.workspace.WorkspaceLayout.ROOT_FILES,
                )
                val removed = store().moveToTrash(path)
                assertEquals(null, backend.stat("workspace.txt"))
                val ref =
                    com.hilex.core.workspace
                        .FileScopePath(id, ".helix/trash/${removed.trashName}")
                store().restoreFromTrash(ref)
                assertEquals("preserve", backend.read("workspace.txt").bufferedReader().use { it.readText() })
            } finally {
                metadata.deleteRecursively()
            }
        }
    }

    @Test fun bidirectionalSyncUsesActualDocumentsProviderAndStopsOnRevocation() {
        withBackend { saf, _, id ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val root =
                java.nio.file.Files
                    .createTempDirectory(
                        context.noBackupFilesDir.toPath(),
                        "sync-local-",
                    ).toFile()
            try {
                File(root, "left").mkdirs()
                File(root, "left/local.txt").writeText("local synthetic")
                saf.create("remote.txt", false)
                saf.write("remote.txt").use { it.write("provider synthetic".toByteArray()) }
                val nio =
                    NioManualFileBackend(
                        "app",
                        com.hilex.core.workspace
                            .ScopeRootResolver { root.toPath() },
                        false,
                    ) {}
                val operations = ManualFileOperations({ if (it == id) saf else nio }, { live && writable })
                var state: String? = null
                val sync = DirectorySyncService(operations, { state }, { state = it }, { _, _ -> })
                val rule = sync.create(SyncRoot("app", "left"), SyncRoot(id, ""))
                sync.run(rule.id)
                assertEquals("COMPLETE", sync.list().single().status)
                assertEquals("provider synthetic", File(root, "left/remote.txt").readText())
                assertEquals("local synthetic", saf.read("local.txt").bufferedReader().use { it.readText() })
                live = false
                File(root, "left/local.txt").writeText("new local")
                sync.run(rule.id)
                assertEquals("REVIEW", sync.list().single().status)
                live = true
                assertEquals("local synthetic", saf.read("local.txt").bufferedReader().use { it.readText() })
            } finally {
                live = true
                root.deleteRecursively()
            }
        }
    }

    private var writable = true
    private var live = true

    private fun withBackend(block: (WorkspaceFileBackend, ManualFileOperations, String) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val authority = "${instrumentation.context.packageName}.manualfiles"
        val providerRoot = DocumentsContract.buildTreeDocumentUri(authority, "root")
        val subtree =
            requireNotNull(
                DocumentsContract.createDocument(
                    context.contentResolver,
                    DocumentsContract.buildDocumentUriUsingTree(providerRoot, "root"),
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    "manual-${UUID.randomUUID()}",
                ),
            )
        val rootId = DocumentsContract.getDocumentId(subtree)
        val tree = DocumentsContract.buildTreeDocumentUri(authority, rootId)
        val registry = File(context.cacheDir, "manual-grants-${UUID.randomUUID()}.json")
        val grants = SafGrantStore(registry.toPath())
        val id = grants.grant(tree.toString(), "Fixture").scopeId
        val service =
            SafTreeScopeService(
                grants,
                SafTreeGrantCheck {
                    SafTreeGrantFacts(live, authority, rootId, true, writable)
                },
            )
        val backend = SafManualFileBackend(context.contentResolver, grants, service, id)
        val ops = ManualFileOperations({ backend }, { live && writable })
        try {
            block(backend, ops, id)
        } finally {
            writable = true
            live = true
            backend.children("").forEach { ops.delete(id, it) }
            check(DocumentsContract.deleteDocument(context.contentResolver, subtree))
            registry.delete()
        }
    }
}
