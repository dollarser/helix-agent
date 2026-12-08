package com.hilex.app.audit

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.diagnostics.DiagnosticArchive
import com.hilex.app.diagnostics.DiagnosticArchiveCodec
import com.hilex.app.diagnostics.DiagnosticContext
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.diagnostics.DiagnosticKind
import com.hilex.app.diagnostics.DiagnosticRecord
import com.hilex.app.diagnostics.DiagnosticRetention
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/** Real, private JSONL bytes. No sparse files, production log directory, or Room fixtures. */
class PagedAuditHistoryDeviceTest {
    @Test fun firstPageAndExactCallAtDefaultBudget() {
        assumeTrue(Build.VERSION.SDK_INT in setOf(29, 36))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "audit-budget-")
        try {
            val (oldestId, lastId) = seedFullBudget(root)
            val firstStart = SystemClock.elapsedRealtimeNanos()
            val archive = DiagnosticArchive(root, { emptySet() })
            val first = archive.query(limit = 100)
            val firstNanos = SystemClock.elapsedRealtimeNanos() - firstStart
            val exactStart = SystemClock.elapsedRealtimeNanos()
            val exact = archive.query(DiagnosticFilter(toolCallId = "call-0"))
            val exactNanos = SystemClock.elapsedRealtimeNanos() - exactStart
            val detailStart = SystemClock.elapsedRealtimeNanos()
            val detail = archive.detail(oldestId)
            val detailNanos = SystemClock.elapsedRealtimeNanos() - detailStart
            Log.i(
                "AuditHistoryTiming",
                "api=${Build.VERSION.SDK_INT} bytes=$BUDGET firstNs=$firstNanos " +
                    "exactCallNs=$exactNanos exactRecordNs=$detailNanos",
            )
            assertEquals(100, first.entries.size)
            assertEquals(lastId, first.entries.first().id)
            assertNotNull(first.next)
            assertTrue(first.gaps.isEmpty() && exact.gaps.isEmpty())
            assertEquals(
                "call-0",
                exact.entries
                    .single()
                    .context.toolCallId,
            )
            assertNull(exact.next)
            assertTrue(!detail.isNullOrEmpty() && detail.all { it == 'a' })
            assertTrue("256 MiB first page: $firstNanos ns", firstNanos <= 1_000_000_000L)
            assertTrue("256 MiB exact call: $exactNanos ns", exactNanos <= 2_000_000_000L)
            assertTrue("256 MiB exact record: $detailNanos ns", detailNanos <= 2_000_000_000L)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test fun missingSegmentIndexRecoversWithoutDroppingNewerUnindexedRows() {
        val root =
            Files.createTempDirectory(
                ApplicationProvider.getApplicationContext<Context>().cacheDir.toPath(),
                "audit-rebuild-",
            )
        try {
            val writer = DiagnosticArchive(root, { emptySet() })
            val now = System.currentTimeMillis()
            repeat(2) { n ->
                writer.append(
                    DiagnosticKind.NORMAL,
                    "tool.observed",
                    "{}",
                    observedAt = now - n * 86_400_000L,
                    context = DiagnosticContext(toolCallId = "call-$n"),
                )
            }
            val lookup = root.resolve("lookup")
            Files.newDirectoryStream(lookup).use { files -> files.forEach(Files::delete) }
            Files.delete(lookup)
            val reader = DiagnosticArchive(root, { emptySet() })
            assertEquals(
                "call-0",
                reader
                    .query(DiagnosticFilter(toolCallId = "call-0"))
                    .entries
                    .single()
                    .context.toolCallId,
            )
            assertEquals(2, reader.query().entries.size)
            assertEquals(2, Files.newDirectoryStream(lookup, "*.idx").use { it.count() })
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /** Alternate two producer identities across segments of one long session, eight days, unique calls. */
    private fun seedFullBudget(root: Path): Pair<String, String> {
        val producers = List(2) { UUID.randomUUID().toString() }
        // Fill the entire 256 MiB data fixture without the normal 80% eviction threshold trimming the test.
        val writer = DiagnosticArchive(root, { null }, { 107L * 86_400_000L })
        writer.configure(DiagnosticRetention(budgetMiB = 512))
        var lastId = ""
        repeat(BUDGET / SEGMENT_BYTES) { segment ->
            val producer = producers[segment % producers.size]
            val day = 100L + segment / 16
            val batch =
                List(SEGMENT_BYTES / LINE_BYTES) { line ->
                    val index = segment * (SEGMENT_BYTES / LINE_BYTES) + line
                    val record =
                        DiagnosticRecord(
                            producer,
                            index + 1L,
                            null,
                            DiagnosticKind.NORMAL,
                            "dispatch.result",
                            day * 86_400_000L + index,
                            "",
                            null,
                            DiagnosticContext(
                                sessionId = "long-session",
                                turnId = "turn-$segment",
                                toolCallId = "call-$index",
                            ),
                        )
                    val overhead = DiagnosticArchiveCodec.record(record).toByteArray().size + 1
                    record.copy(body = "a".repeat(LINE_BYTES - overhead))
                }
            assertEquals(batch.size, writer.appendBatch(batch))
            lastId = batch.last().id
        }
        writer.configure(DiagnosticRetention())
        val bytes =
            Files.newDirectoryStream(root.resolve("records"), "*.jsonl").use { files ->
                files.sumOf { Files.size(it) }
            }
        assertEquals(BUDGET.toLong(), bytes)
        return "${producers.first()}-1" to lastId
    }

    private companion object {
        const val LINE_BYTES = 32 * 1024
        const val SEGMENT_BYTES = 2 * 1024 * 1024
        const val BUDGET = 256 * 1024 * 1024
    }
}
