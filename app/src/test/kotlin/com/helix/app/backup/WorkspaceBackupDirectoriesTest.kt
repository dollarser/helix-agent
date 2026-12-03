package com.helix.app.backup

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceBackupDirectoriesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun emptyDirectoriesNeedNoBlobAndCannotContainAnotherEntry() {
        val set = PortableFileSet(temporary.root) {}
        set.addWorkspaceDirectory("app/cache/nested/empty")
        set.addBytes("workspace", "app/cache/data", byteArrayOf())
        assertEquals(1, set.archiveFiles.size)
        assertEquals(2, PortableFileSet.validate(set.metadata, set.archiveFiles).getValue("workspace").size)
        set.addBytes("workspace", "app/cache/nested/empty/file", byteArrayOf(7))
        assertThrows(IllegalArgumentException::class.java) { PortableFileSet.validate(set.metadata, set.archiveFiles) }
    }

    @Test fun directoryMarkersRejectTraversalAndNonWorkspaceTargets() {
        val set = PortableFileSet(temporary.root) {}
        set.addWorkspaceDirectory("app/cache")
        val row = set.metadata.single() as JsonObject
        for ((key, value) in listOf("path" to "app/../escape", "group" to "attachment", "directory" to "true")) {
            val malformed = JsonArray(listOf(JsonObject(row + (key to JsonPrimitive(value)))))
            assertThrows(IllegalArgumentException::class.java) { PortableFileSet.validate(malformed, emptyMap()) }
        }
    }
}
