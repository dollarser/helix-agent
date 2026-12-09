package com.hilex.app.knowledge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class DirectLibraryRestoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun onlyReadsObservedLibraryFilesAndHonorsBounds() {
        val root = temp.root.toPath()
        val notes = Files.createDirectories(root.resolve("library/notes"))
        Files.write(notes.resolve("entry.md"), "note body".toByteArray())
        Files.createDirectories(root.resolve("notes"))
        Files.write(root.resolve("notes/foreign"), byteArrayOf(1))
        val source = DirectLibraryRestore(root.resolve("library"))
        assertThrows(IllegalArgumentException::class.java) { source.read("notes/entry.md", 20) }
        val entry = source.list("notes").single()
        assertEquals("note body", entry.bytes.toString(Charsets.UTF_8))
        assertThrows(IllegalArgumentException::class.java) { source.read(entry.reference, 3) }
        assertEquals(emptyList<Any>(), source.list("originals/missing"))
        assertFalse(Files.exists(root.resolve("library/originals")))
    }
}
