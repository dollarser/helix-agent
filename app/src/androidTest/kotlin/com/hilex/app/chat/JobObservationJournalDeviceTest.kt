package com.hilex.app.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.core.storage.HelixStorage
import com.hilex.tools.framework.JobObservation
import com.hilex.tools.framework.JobObservationBinding
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Real Room journal and reopen; no Runtime, model or device command is executed by the fixture itself. */
class JobObservationJournalDeviceTest {
    @Test fun repeatedSnapshotsDeduplicateAndForkDoesNotInheritJournal() =
        fixture { storage ->
            val journal = JobObservationJournal(storage)
            journal.record(value())
            journal.record(value().copy(observedAtMillis = 99))
            assertEquals(1, storage.jobObservations.recent("s", 64).size)
            assertTrue(storage.jobObservations.recent("fork", 64).isEmpty())
        }

    @Test fun publicationOrderSurvivesClockRollbackAndSettlementIsDistinct() =
        fixture { storage ->
            val journal = JobObservationJournal(storage)
            journal.record(value().copy(observedAtMillis = 100))
            val terminal =
                value().copy(
                    state = "SUCCEEDED",
                    terminal = true,
                    revision = "terminal",
                    observedAtMillis = 10,
                )
            journal.record(terminal)
            journal.record(terminal.copy(settlementPending = false))
            val rows = storage.jobObservations.recent("s", 64)
            assertEquals(3, rows.size)
            val last = Json.parseToJsonElement(rows.first().payload).jsonObject
            assertEquals("false", last.getValue("settlementPending").jsonPrimitive.content)
        }

    @Test fun reopeningTheDatabasePreservesOriginalObservationIdentity() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "job-observation-${UUID.randomUUID()}.db"
        val files = File(context.filesDir, name)
        try {
            withStorage(context, name, files) {
                it.sessions.create("s", "Job", null, null, 1)
                JobObservationJournal(it).record(value())
                DiagnosticArchives.clear(DiagnosticFilter(sessionId = "s"))
            }
            withStorage(context, name, files) { storage ->
                val row = storage.jobObservations.recent("s", 64).single()
                assertEquals("s", row.sessionId)
                JobObservationJournal(storage).record(value())
                assertEquals(1, storage.jobObservations.recent("s", 64).size)
            }
        } finally {
            context.deleteDatabase(name)
            files.deleteRecursively()
        }
    }

    private fun withStorage(
        context: Context,
        name: String,
        files: File,
        block: (HelixStorage) -> Unit,
    ) {
        val storage = HelixStorage.open(context, name, files)
        try {
            block(storage)
        } finally {
            storage.close()
        }
    }

    private fun value() =
        JobObservation(
            JobObservationBinding("s", "t", "c", "p", "e", "g", "a".repeat(64)),
            "RUNNING",
            false,
            false,
            true,
            "r",
            1,
        )

    private fun fixture(block: (HelixStorage) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "job-observation-${UUID.randomUUID()}.db"
        val files = File(context.filesDir, name)
        try {
            withStorage(context, name, files) {
                it.sessions.create("s", "Job", null, null, 1)
                block(it)
            }
        } finally {
            context.deleteDatabase(name)
            files.deleteRecursively()
        }
    }
}
