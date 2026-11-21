package com.helix.feature.files.allfiles

import com.helix.core.workspace.FileScopePath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AllFilesRootCatalogTest {
    @Test
    fun theCatalogIsNonEmptyAndKeyUnique() {
        assertTrue(AllFilesRootCatalog.ROOTS.isNotEmpty())
        val keys = AllFilesRootCatalog.ROOTS.map { it.key }
        assertEquals("root keys must be unique", keys.size, keys.toSet().size)
        // Every root names a well-known public-storage directory type (non-empty).
        AllFilesRootCatalog.ROOTS.forEach { assertTrue(it.directoryType.isNotEmpty()) }
    }

    @Test
    fun everyRootScopeIdIsAFileScopePathScopeId() {
        AllFilesRootCatalog.ROOTS.forEach { root ->
            val scopeId = AllFilesRootCatalog.scopeId(root.key)
            assertTrue("scope id must carry the af- prefix: $scopeId", scopeId.startsWith("af-"))
            // Construction + round-trip of the model reference must succeed (a legal scope id).
            val path = FileScopePath(scopeId, "work/a.txt")
            assertEquals(scopeId, path.scopeId)
            val reparsed = FileScopePath.fromModelReference(path.toModelReference())
            assertEquals(scopeId, reparsed.scopeId)
        }
    }

    @Test
    fun availableRootsTrackGrantAndRevocationWithoutDirectorySelection() {
        var granted = false
        val probe = AllFilesSystemProbe { granted }
        assertTrue(probe.availableRoots().isEmpty())
        granted = true
        assertEquals(AllFilesRootCatalog.ROOTS, probe.availableRoots())
        granted = false
        assertTrue(probe.availableRoots().isEmpty())
    }
}
