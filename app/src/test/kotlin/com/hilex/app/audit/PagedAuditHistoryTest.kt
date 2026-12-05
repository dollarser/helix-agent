package com.hilex.app.audit

import com.hilex.app.approval.AuditLogFilter
import com.hilex.app.diagnostics.DiagnosticArchive
import com.hilex.app.diagnostics.DiagnosticContext
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.diagnostics.DiagnosticKind
import com.hilex.app.ui.browserFilter
import com.hilex.core.model.ToolOperationClass
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.StandardOpenOption.APPEND
import java.time.Instant
import java.time.ZoneId

class PagedAuditHistoryTest {
    @get:Rule val temp = TemporaryFolder()
    private val root by lazy { temp.newFolder().toPath() }
    private val archive by lazy { DiagnosticArchive(root, { emptySet() }, { 100L }, segmentBytes = 1024) }

    private fun append(
        time: Long,
        call: String,
        tool: String? = null,
    ) {
        val context =
            DiagnosticContext(
                sessionId = "session",
                turnId = "turn",
                toolCallId = call,
                toolName = tool,
                operationClass = tool?.let { ToolOperationClass.LOCAL_MUTATION.name },
            )
        assertTrue(
            archive.append(
                DiagnosticKind.NORMAL,
                "tool.result",
                "private-argument",
                observedAt = time,
                context = context,
            ),
        )
    }

    @Test fun tiedPagesContinueAfterDeletedCursorAndIgnoreNewerInserts() {
        repeat(13) { append(90, "call-$it") }
        val expected =
            archive
                .query()
                .entries
                .map { it.id }
                .sortedDescending()
        val first = archive.query(limit = 4)
        val seen = first.entries.map { it.id }.toMutableList()
        assertEquals(4, seen.size)
        append(100, "newer")
        val removed =
            first.entries
                .last()
                .context.toolCallId!!
        assertEquals(1, archive.clear(DiagnosticFilter(toolCallId = removed)))
        var cursor = first.next
        while (cursor != null) {
            val page = archive.query(cursor = cursor, limit = 4)
            assertTrue(page.entries.isNotEmpty() && seen.size < expected.size)
            seen += page.entries.map { it.id }
            cursor = page.next
        }
        assertEquals(expected, seen)
    }

    @Test fun typedFiltersIntersectOnInclusiveBoundariesWithoutSearchingBodies() {
        append(10, "old", "write")
        append(20, "start", "write")
        append(25, "missing")
        append(30, "end", "write")
        repeat(10) { append(80, "new-$it", "read") }
        val filter =
            DiagnosticFilter(
                source = "tool",
                event = "tool.result",
                level = "info",
                from = 20,
                through = 30,
                sessionId = "session",
                turnId = "turn",
                toolName = "write",
                operationClass = ToolOperationClass.LOCAL_MUTATION.name,
                keyword = "WrItE",
            )
        val first = archive.query(filter, limit = 1)
        assertEquals(
            "end",
            first.entries
                .single()
                .context.toolCallId,
        )
        val last = archive.query(filter, requireNotNull(first.next), limit = 1)
        assertEquals(
            "start",
            last.entries
                .single()
                .context.toolCallId,
        )
        assertNull(last.next)
        val misses =
            listOf(
                filter.copy(sessionId = "other"),
                filter.copy(toolCallId = "missing"),
                DiagnosticFilter(keyword = "private-argument"),
            )
        for (miss in misses) {
            assertTrue(archive.query(miss).entries.isEmpty())
        }
    }

    @Test fun interruptionAndTornRecordsAreNotEmptySuccessfulHistory() {
        append(50, "good")
        val segment = Files.newDirectoryStream(root.resolve("records")).use { it.single() }
        val end = Files.size(segment)
        Files.write(segment, "broken".toByteArray(), APPEND)
        val page = archive.query()
        assertEquals(
            "good",
            page.entries
                .single()
                .context.toolCallId,
        )
        assertEquals(end, page.gaps.single().start)
        assertEquals(end + 6, page.gaps.single().endExclusive)
        var checkpoints = 0
        val error =
            runCatching {
                archive.query(checkpoint = {
                    checkpoints++
                    if (checkpoints == 2) throw CancellationException("cancel audit query")
                })
            }.exceptionOrNull()
        assertTrue(error is CancellationException)
    }

    @Test fun uiDayFiltersUseLocalMidnightAcrossDaylightSavingChanges() {
        val day = "2024-03-10"
        val ui = AuditLogFilter.fromUi("session", "write", ToolOperationClass.LOCAL_MUTATION, day, day)
        val filter = requireNotNull(browserFilter(ui, "", emptyMap(), emptyMap(), ZoneId.of("America/New_York")))
        val start = Instant.parse("2024-03-10T05:00:00Z").toEpochMilli()
        val end = Instant.parse("2024-03-11T04:00:00Z").toEpochMilli()
        append(start - 1, "before", "write")
        append(start, "start", "write")
        append(end - 1, "end", "write")
        append(end, "after", "write")
        assertEquals(listOf("end", "start"), archive.query(filter).entries.map { it.context.toolCallId })
    }

    @Test fun blankUiDatesDoNotConstrainHistory() {
        assertEquals(AuditLogFilter(), AuditLogFilter.fromUi(null, null, null, "", ""))
        val filter = AuditLogFilter.fromUi("s-1", null, ToolOperationClass.LOCAL_MUTATION, "2023-11-14", "   ")
        assertFalse(filter.isEmpty)
        assertEquals("s-1", filter.sessionId)
        assertEquals(ToolOperationClass.LOCAL_MUTATION, filter.operationClass)
        assertEquals("2023-11-14", filter.fromDay)
        assertNull(filter.toDay)
    }
}
