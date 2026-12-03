package com.hilex.app.projects

import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.provider.DocumentsContract
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.helix.core.workspace.FileScopePath
import com.helix.core.workspace.ScopeNotAvailable
import com.helix.core.workspace.ScopeRootResolver
import com.hilex.app.HelixApplication
import com.hilex.app.chat.SessionWorkspaceService
import com.hilex.app.files.SharedStorageAccess
import com.hilex.app.ui.WorkspaceTreePicker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class ProjectParentDirectoryDeviceTest {
    @Test
    fun directAllFilesCreatesAndMatchesThroughTheProductionProjectService() =
        runBlocking<Unit> {
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            val shared = SharedStorageAccess(app)
            val explicit =
                androidx.test.platform.app.InstrumentationRegistry
                    .getArguments()
                    .getString("projectRootAccess") ==
                    "granted"
            if (!explicit) org.junit.Assume.assumeTrue(shared.isWritable())
            check(shared.isWritable()) { "Direct shared storage is not writable in the app" }
            val name = "Direct-${UUID.randomUUID()}"
            val context =
                object : ContextWrapper(app) {
                    override fun getSharedPreferences(
                        key: String,
                        mode: Int,
                    ): SharedPreferences = app.getSharedPreferences(name, mode)
                }
            val parent = ProjectParentDirectory(context, app.appContainer)
            val service = requireNotNull(app.appContainer.projects)
            val repository = app.appContainer.storage.projects
            val path = shared.root().resolve("Documents/Helix/Projects").resolve(name)
            check(Files.notExists(path))
            try {
                val base = FileScopePath.fromModelReference(requireNotNull(parent.root()).reference)
                if (!explicit) org.junit.Assume.assumeTrue(base.scopeId == SharedStorageAccess.SCOPE_ID)
                assertEquals(FileScopePath(SharedStorageAccess.SCOPE_ID, "Documents/Helix"), base)
                val ready = parent.prepare(parent.defaultReference())
                assertEquals(
                    FileScopePath(base.scopeId, "Documents/Helix/Projects").toModelReference(),
                    ready.reference,
                )
                val target = ProjectDirectoryTarget.UnderParent(ready.reference)
                val first = service.create(name, target) as ProjectCreationResult.Created
                assertEquals(
                    FileScopePath(base.scopeId, "Documents/Helix/Projects/$name").toModelReference(),
                    first.reference,
                )
                assertTrue(Files.isDirectory(path))
                assertEquals(first.projectId, repository.named(name).single().id)
                val matched = service.create(name, target) as ProjectCreationResult.Matched
                assertEquals(first.projectId, matched.project.id)
                assertEquals(listOf(first.projectId), repository.named(name).map { it.id })
                val project = requireNotNull(repository.find(first.projectId))
                verifyLocationOnReopen(app, shared, FileScopePath(project.workspaceId, project.relativePath), path)
            } finally {
                repository.named(name).forEach { service.delete(it) }
                Files.deleteIfExists(path)
                app.deleteSharedPreferences(name)
            }
        }

    private fun verifyLocationOnReopen(
        app: HelixApplication,
        shared: SharedStorageAccess,
        bound: FileScopePath,
        path: Path,
    ) {
        fun reopen() =
            SessionWorkspaceService(app.appContainer.storage.workspaces, ScopeRootResolver(shared::resolveRoot)) {
                error("Expected shared-storage project location")
            }

        fun openedRoot(): Path {
            val service = reopen()
            assertEquals(bound.toModelReference(), service.bind(bound.toModelReference()))
            return service.resolveRoot(bound.scopeId).resolve(bound.relativePath)
        }
        assertEquals(path.toRealPath(), openedRoot().toRealPath())
        val moved = path.resolveSibling("${path.fileName}-original")
        Files.move(path, moved)
        try {
            Files.createDirectory(path)
            val marker = Files.createFile(path.resolve("replacement.txt"))
            try {
                assertTrue(Files.isSameFile(marker, openedRoot().resolve("replacement.txt")))
            } finally {
                Files.delete(marker)
            }
            Files.delete(path)
            assertThrows(ScopeNotAvailable::class.java) { reopen().bind(bound.toModelReference()) }
            assertTrue("Opening a missing project must leave its location absent", Files.notExists(path))
        } finally {
            Files.deleteIfExists(moved)
        }
    }

    @Test
    fun suggestionAndRejectedResultsDoNotChangePreferenceOrGrantAccess() {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val prefName = "project-parent-test-${UUID.randomUUID()}"
        val prefs = app.getSharedPreferences(prefName, 0)
        val context =
            object : ContextWrapper(app) {
                override fun getSharedPreferences(
                    name: String,
                    mode: Int,
                ): SharedPreferences = prefs
            }
        val parent = ProjectParentDirectory(context, app.appContainer)
        val contract = WorkspaceTreePicker()
        val authority = "com.android.externalstorage.documents"
        val id = "primary:Documents/Helix"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, id)
        val result = Intent().setData(tree).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            val intent = contract.createIntent(context, parent.rootPickerStart())
            assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, intent.action)
            assertEquals(
                DocumentsContract.buildDocumentUri(authority, id),
                IntentCompat.getParcelableExtra(
                    intent,
                    DocumentsContract.EXTRA_INITIAL_URI,
                    android.net.Uri::class.java,
                ),
            )
            assertNull(contract.parseResult(Activity.RESULT_CANCELED, result))
            assertTrue(prefs.all.isEmpty())
            val original = "scope:saf-unavailable:missing"
            prefs.edit { putString("reference", original) }
            val modesBefore =
                app.contentResolver.persistedUriPermissions
                    .map {
                        Triple(it.uri, it.isReadPermission, it.isWritePermission)
                    }.toSet()
            assertThrows(IllegalArgumentException::class.java) { parent.confirmRoot(result) }
            val child = DocumentsContract.buildTreeDocumentUri(authority, "$id/Projects")
            val wrongTree =
                Intent().setData(child).addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
                )
            assertThrows(IllegalArgumentException::class.java) { parent.confirmRoot(wrongTree) }
            val outside = Intent(result).setData(DocumentsContract.buildTreeDocumentUri(authority, "primary:Other"))
            assertThrows(IllegalArgumentException::class.java) { parent.confirm(outside) }
            assertThrows(IllegalArgumentException::class.java) { parent.confirmExisting(outside) }
            assertNull(ProjectParentDirectory(context, app.appContainer).current())
            assertEquals(original, prefs.getString("reference", null))
            assertEquals(
                modesBefore,
                app.contentResolver.persistedUriPermissions
                    .map {
                        Triple(it.uri, it.isReadPermission, it.isWritePermission)
                    }.toSet(),
            )
        } finally {
            app.deleteSharedPreferences(prefName)
        }
    }

    @Test
    fun projectLocationLabelDistinguishesSameNameOnDifferentVolumesAndPaths() {
        assertEquals("Documents/Helix/Projects", projectParentLabel("primary:Documents/Helix/Projects", "Projects"))
        assertEquals("Other/Projects", projectParentLabel("primary:Other/Projects", "Projects"))
        assertEquals("1234-5678:Other/Projects", projectParentLabel("1234-5678:Other/Projects", "Projects"))
        assertEquals("Projects", projectParentLabel("opaque", "Projects"))
    }
}
