package com.hilex.app.chat

import com.helix.core.storage.dao.WorkspaceDao
import com.helix.core.storage.entity.WorkspaceEntity
import com.helix.core.storage.repository.WorkspaceRepository
import com.helix.core.workspace.FileScopePath
import com.helix.core.workspace.ScopeNotAvailable
import com.helix.core.workspace.ScopeRootResolver
import com.hilex.app.files.SharedStorageAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy

class SelectedPathWorkspaceTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun internalStorageAndRegisteredAliasesCannotBecomeWorkingDirectories() {
        val records = mutableMapOf<String, WorkspaceEntity>()
        val repository = WorkspaceRepository(dao(records), temp.newFolder().toPath())
        val roots = ScopeRootResolver { error("Internal storage must be rejected before resolution") }
        val service = SessionWorkspaceService(repository, roots) { error("No SAF") }
        listOf("scope:app:", "scope:app:work").forEach { reference ->
            assertThrows(IllegalArgumentException::class.java) { service.bind(reference) }
        }
        assertEquals(0, records.size)
        records["alias"] =
            WorkspaceEntity("alias", "PATH", "scope:app:work", "fixture", "EXTERNAL", "READY", "witness", null, 1)
        assertThrows(IllegalArgumentException::class.java) { service.bind("scope:alias:") }
        assertEquals("READY", records.getValue("alias").availability)
    }

    @Test fun chosenRootRetainsItsScopeAndRevocationCannotOpenUnselectedGlobalAlias() {
        val root = temp.newFolder().toPath().toRealPath()
        var granted = true
        val records = mutableMapOf<String, WorkspaceEntity>()
        val repository = WorkspaceRepository(dao(records), temp.newFolder().toPath())
        val legacy = ScopeRootResolver { throw ScopeNotAvailable("Not a global Agent scope") }
        val selected =
            ScopeRootResolver { id ->
                if (!granted || id != SharedStorageAccess.SCOPE_ID) throw ScopeNotAvailable("Permission absent")
                root
            }
        val service = SessionWorkspaceService(repository, legacy, selected) { error("No SAF") }
        val reference = service.bind(FileScopePath(SharedStorageAccess.SCOPE_ID, "").toModelReference())
        val id = FileScopePath.fromModelReference(reference).scopeId
        assertEquals(root, service.resolveRoot(id))
        assertThrows(ScopeNotAvailable::class.java) { service.resolveRoot(SharedStorageAccess.SCOPE_ID) }
        granted = false
        assertThrows(ScopeNotAvailable::class.java) { service.resolveRoot(id) }
        assertEquals("UNAVAILABLE", records.getValue(id).availability)
        granted = true
        val fresh = service.bind(FileScopePath(SharedStorageAccess.SCOPE_ID, "").toModelReference())
        org.junit.Assert.assertNotEquals(reference, fresh)
        assertEquals(root, service.resolveRoot(FileScopePath.fromModelReference(fresh).scopeId))
        assertEquals("UNAVAILABLE", records.getValue(id).availability)
    }

    @Test fun sharedProjectReopensByLocationWithoutAllocationGeneration() {
        val volume = temp.newFolder().toPath().toRealPath()
        val directory =
            java.nio.file.Files
                .createDirectory(volume.resolve("project"))
        val scope = SharedStorageAccess.volumeScope("test-volume")
        val selected = FileScopePath(scope, "project")
        val records = mutableMapOf<String, WorkspaceEntity>()
        val repository =
            WorkspaceRepository(dao(records), temp.newFolder().toPath()) {
                throw java.io.IOException("No allocation generation")
            }

        fun service() = SessionWorkspaceService(repository, ScopeRootResolver { volume }) { error("No SAF") }
        val reference = service().bindProject(selected)
        val bound = FileScopePath.fromModelReference(reference)
        java.nio.file.Files
            .move(directory, volume.resolve("old"))
        java.nio.file.Files
            .createDirectory(directory)
        val reopened = service()
        assertEquals(reference, reopened.bind(reference))
        assertEquals(reference, reopened.bindProject(selected))
        assertEquals(directory, reopened.resolveRoot(bound.scopeId))
        assertEquals(selected, reopened.source(bound))
        assertThrows(java.io.IOException::class.java) { reopened.bind(selected.toModelReference()) }
        assertThrows(java.io.IOException::class.java) { reopened.bindProject(FileScopePath("other", "project")) }
        org.junit.Assert.assertNotEquals(
            reference,
            reopened.bindProject(FileScopePath(SharedStorageAccess.SCOPE_ID, "project")),
        )
    }

    @Test fun revokedMissingMovedOrRedirectedProjectCannotBeUsedThroughStoredReference() {
        val original = temp.newFolder().toPath().toRealPath()
        val other = temp.newFolder().toPath().toRealPath()
        java.nio.file.Files
            .createDirectory(other.resolve("project"))
        val selected = FileScopePath(SharedStorageAccess.SCOPE_ID, "project")
        var volume = original
        var granted = true
        val repository = WorkspaceRepository(dao(mutableMapOf()), temp.newFolder().toPath())
        val roots = ScopeRootResolver { if (granted) volume else throw ScopeNotAvailable("Permission absent") }
        val service = SessionWorkspaceService(repository, roots) { error("No SAF") }
        val directory = original.resolve("project")
        assertThrows(ScopeNotAvailable::class.java) { service.bindProject(selected) }
        java.nio.file.Files
            .createFile(directory)
        assertThrows(ScopeNotAvailable::class.java) { service.bindProject(selected) }
        java.nio.file.Files
            .delete(directory)
        java.nio.file.Files
            .createDirectory(directory)

        fun bound() = FileScopePath.fromModelReference(service.bindProject(selected))
        val revoked = bound()
        granted = false
        assertThrows(ScopeNotAvailable::class.java) { service.source(revoked) }
        granted = true
        val moved = bound()
        volume = other
        assertThrows(ScopeNotAvailable::class.java) { service.bind(moved.toModelReference()) }
        volume = original
        val missing = bound()
        java.nio.file.Files
            .delete(directory)
        assertThrows(ScopeNotAvailable::class.java) { service.resolveRoot(missing.scopeId) }
        java.nio.file.Files
            .createDirectory(directory)
        val redirected = bound()
        java.nio.file.Files
            .delete(directory)
        java.nio.file.Files
            .createSymbolicLink(directory, other.resolve("project"))
        assertThrows(ScopeNotAvailable::class.java) { service.source(redirected) }
        listOf(revoked, moved, missing, redirected).forEach { path ->
            assertEquals("UNAVAILABLE", repository.find(path.scopeId)?.availability)
        }
    }

    private fun dao(records: MutableMap<String, WorkspaceEntity>): WorkspaceDao =
        Proxy.newProxyInstance(
            WorkspaceDao::class.java.classLoader,
            arrayOf(WorkspaceDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "find" -> {
                    records[args!![0]]
                }

                "byIdentity" -> {
                    records.values.firstOrNull { it.identityKey == args!![0] }
                }

                "insert" -> {
                    val row = args!![0] as WorkspaceEntity
                    records[row.id] = row
                    null
                }

                "compareAvailability" -> {
                    val id = args!![0] as String
                    val row = records.getValue(id)
                    if (row.availability ==
                        args[1]
                    ) {
                        records[id] = row.copy(availability = args[2] as String)
                        1
                    } else {
                        0
                    }
                }

                "retire" -> {
                    val id = args!![0] as String
                    val row = records.getValue(id)
                    records[id] =
                        row.copy(identityKey = row.identityKey + ":retired:" + id, availability = "UNAVAILABLE")
                    1
                }

                else -> {
                    error("Unexpected DAO call: ${method.name}")
                }
            }
        } as WorkspaceDao
}
