package com.hilex.app.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.CancellationException

class BackupDocumentExportTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun failedAndCancelledWritesRemoveOnlyTheCreatedDocument() {
        val previous = folder.newFile("helix-backup.zip").apply { writeText("old") }
        listOf(IOException("close failed"), CancellationException("cancelled")).forEach { failure ->
            val partial = folder.root.resolve("helix-backup (1).zip")
            val thrown =
                assertThrows(Exception::class.java) {
                    writeCreatedBackup({ folder.newFile(partial.name) }, { it.delete() }) {
                        it.writeText("partial")
                        throw failure
                    }
                }
            assertSame(failure, thrown)
            assertFalse(partial.exists())
            assertEquals("old", previous.readText())
        }
    }

    @Test fun failedCreateNeverDeletesAndSuccessfulWriteKeepsResult() {
        val existing = folder.newFile("backup.zip").apply { writeText("old") }
        assertThrows(IOException::class.java) {
            writeCreatedBackup(
                { folder.newFile(existing.name) },
                { error("unexpected delete") },
            ) { error("unexpected write") }
        }
        assertEquals("old", existing.readText())
        val created = folder.root.resolve("new.zip")
        writeCreatedBackup(
            { folder.newFile(created.name) },
            { error("unexpected delete") },
        ) { it.writeText("complete") }
        assertEquals("complete", created.readText())
    }

    @Test fun rejectedCleanupExposesPossiblePartialDocumentAndOriginalFailure() {
        val cancelled = CancellationException("cancelled")
        val denied = SecurityException("revoked")
        val cleanup =
            assertThrows(BackupDocumentCleanupFailed::class.java) {
                writeCreatedBackup({ "created" }, { throw denied }) { throw cancelled }
            }
        assertSame(cancelled, cleanup.cause)
        assertSame(denied, cleanup.suppressed.single())
    }

    @Test fun unconfirmedCleanupReportsPossiblePartialDocument() {
        assertThrows(BackupDocumentCleanupFailed::class.java) {
            writeCreatedBackup({ "created" }, { false }) { throw IOException("write failed") }
        }
    }
}
