package com.helix.app.backup

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.app.HelixApplication
import com.helix.app.files.SystemSafPickerControls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipInputStream

class BackupSystemSafExportDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun sameNameExportsAndCancelledWritePreserveSavedDocuments() {
        val argument = InstrumentationRegistry.getArguments().getString("helixBackupSafFolder")
        assumeNotNull(argument)
        val folder = requireNotNull(argument)
        require(folder.matches(Regex("Helix-backup-[a-f0-9]{8}")))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.helix.agent.developer.asrvalidation")
        val app = context.applicationContext as HelixApplication
        val controls = SystemSafPickerControls()
        try {
            val tree = selectFolder(folder, controls)
            val resolver = app.contentResolver
            check(children(resolver, tree).isEmpty()) { "Fixture folder must be empty" }
            runBlocking {
                val container = app.awaitAppContainer()
                val service =
                    AppBackupService(
                        app,
                        container.storage,
                        container.fileManager,
                        app.knowledge,
                        requireNotNull(container.executionOwnership),
                    )
                snapshot(app.cacheDir, "first").use { service.export(tree, it) }
                val original = children(resolver, tree).entries.single()
                assertEquals("helix-backup.zip", original.value)
                val first = bytes(resolver, original.key)
                verifyArchive(first, "first")
                snapshot(app.cacheDir, "second").use { service.export(tree, it) }
                val saved = children(resolver, tree)
                assertEquals(2, saved.size)
                assertEquals(original.value, saved[original.key])
                val second = (saved.keys - original.key).single()
                assertFalse(saved.getValue(second) == original.value)
                val secondBytes = bytes(resolver, second)
                verifyArchive(secondBytes, "second")
                assertArrayEquals(first, bytes(resolver, original.key))
                cancelDuringWrite(app.cacheDir, service, resolver, tree, saved)
                assertArrayEquals(first, bytes(resolver, original.key))
                assertArrayEquals(secondBytes, bytes(resolver, second))
                // Keep evidence on assertion failure. Only remove the two verified fixture documents.
                assertTrue(DocumentsContract.deleteDocument(resolver, original.key))
                assertTrue(DocumentsContract.deleteDocument(resolver, second))
                assertTrue(children(resolver, tree).isEmpty())
            }
        } finally {
            controls.closeOwnedPicker()
        }
    }

    private fun selectFolder(
        folder: String,
        controls: SystemSafPickerControls,
    ): Uri {
        val id = "primary:Documents/$folder"
        val authority = "com.android.externalstorage.documents"
        val initial = DocumentsContract.buildDocumentUri(authority, id)
        val selected = AtomicReference<Uri?>()
        compose.setContent {
            val picker =
                rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { selected.set(it) }
            Button(onClick = { picker.launch(initial) }, modifier = Modifier.testTag("backup-tree")) { Text("Open") }
        }
        compose.onNodeWithTag("backup-tree").performClick()
        controls.selectExactFolder(folder)
        compose.waitUntil(15_000) { selected.get() != null }
        val expectedTrees = setOf(id, "home:$folder").map { DocumentsContract.buildTreeDocumentUri(authority, it) }
        return requireNotNull(selected.get()).also { assertTrue("Unexpected fixture tree $it", it in expectedTrees) }
    }

    private suspend fun cancelDuringWrite(
        cache: File,
        service: AppBackupService,
        resolver: ContentResolver,
        tree: Uri,
        saved: Map<Uri, String>,
    ) = coroutineScope {
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        snapshot(cache, "cancelled") { files ->
            // Archive hashing iterates entries. The writer looks up the source after writing the manifest.
            object : Map<String, File> by files {
                override fun get(key: String): File? {
                    writing.countDown()
                    check(release.await(30, TimeUnit.SECONDS)) { "Timed out waiting for cancellation" }
                    return files[key]
                }
            }
        }.use { prepared ->
            val job = launch(Dispatchers.IO) { service.export(tree, prepared) }
            val partial =
                try {
                    assertTrue("Writer did not reach the first archive member", writing.await(30, TimeUnit.SECONDS))
                    (children(resolver, tree).keys - saved.keys).single().also {
                        assertTrue("Expected partial ZIP bytes", bytes(resolver, it).isNotEmpty())
                    }
                } finally {
                    job.cancel()
                    release.countDown()
                    job.join()
                }
            assertTrue(job.isCancelled)
            val remaining = children(resolver, tree)
            assertFalse(partial in remaining)
            assertEquals(saved, remaining)
        }
    }

    private fun snapshot(
        cache: File,
        value: String,
        decorate: (Map<String, File>) -> Map<String, File> = { it },
    ): PreparedAppBackup {
        val directory = File(cache, "backup-export-${UUID.randomUUID()}").apply { check(mkdir()) }
        val state = File(directory, "state.json").apply { writeText("{\"fixture\":\"$value\"}") }
        return PreparedAppBackup(
            directory,
            decorate(mapOf("state.json" to state)),
            AppBackupOverview(0, 0, 0, 0, 0, 0),
            false,
        )
    }

    private fun children(
        resolver: ContentResolver,
        tree: Uri,
    ): Map<Uri, String> {
        val listing = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns =
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        return requireNotNull(resolver.query(listing, columns, null, null, null)).use { rows ->
            buildMap {
                while (rows.moveToNext()) {
                    put(
                        DocumentsContract.buildDocumentUriUsingTree(tree, rows.getString(0)),
                        rows.getString(1),
                    )
                }
            }
        }
    }

    private fun bytes(
        resolver: ContentResolver,
        uri: Uri,
    ): ByteArray =
        requireNotNull(resolver.openInputStream(uri)).use {
            it.readBytes()
        }

    private fun verifyArchive(
        bytes: ByteArray,
        value: String,
    ) {
        ZipInputStream(bytes.inputStream()).use { zip ->
            assertEquals("manifest.json", zip.nextEntry.name)
            assertTrue(zip.readBytes().isNotEmpty())
            assertEquals("state.json", zip.nextEntry.name)
            assertEquals("{\"fixture\":\"$value\"}", zip.readBytes().decodeToString())
            assertEquals(null, zip.nextEntry)
        }
    }
}
