package com.hilex.app.ui

import com.hilex.app.approval.AuditLogFilter
import com.hilex.app.diagnostics.DiagnosticContext
import com.hilex.app.diagnostics.DiagnosticKind
import com.hilex.app.diagnostics.DiagnosticRecord
import com.hilex.core.model.ToolOperationClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class LogBrowserSearchTest {
    private val sources = mapOf("display" to "后台屏", "process" to "应用进程")
    private val events = mapOf("display.lifecycle.display.ACTIVE" to "后台屏已就绪")
    private val entries =
        listOf(
            record(4, "display.lifecycle.display.RELEASED", "display-a-1"),
            record(3, "process.start", null),
            record(2, "display.lifecycle.display.ACTIVE", "display-a-10"),
            record(1, "display.lifecycle.display.ACTIVE", "display-a-1"),
        )

    @Test fun mixedSourcesRetainServiceOrder() {
        assertEquals(listOf(4L, 3L, 2L, 1L), search(""))
    }

    @Test fun matchesRawAndLocalizedSourcesAndEventsBeforePagination() {
        assertEquals(listOf(3L), search("PROCESS"))
        assertEquals(listOf(3L), search("应用进程"))
        assertEquals(listOf(4L, 2L, 1L), search("后台屏"))
        assertEquals(listOf(2L, 1L), search("已就绪"))
        assertEquals(listOf(2L, 1L), search("display.active"))
        assertEquals(emptyList<Long>(), search("unknown"))
    }

    @Test fun exactOwnerUsesSequenceOrderedArchiveFilterAndExcludesPrefixCollisions() {
        assertEquals("display-a-1", filter("display-a-1").owner)
        assertEquals(listOf(4L, 1L), search("display-a-1"))
        assertEquals(listOf(4L, 2L, 1L), search("display-a-"))
    }

    @Test fun retainedCorrelationsAreSearchableWithoutAnyRoomRows() {
        val orphan = entries.first().copy(context = DiagnosticContext("session-x", "turn-x", "model-x", "tool-x"))
        listOf("session-x", "turn-x", "model-x", "tool-x").forEach { assertTrue(filter(it).matches(orphan)) }
        assertFalse(filter("secret body").matches(orphan))
    }

    @Test fun operationPresetKeepsSessionToolClassAndInclusiveLocalDays() {
        val args = AuditLogFilter("s", "bash", ToolOperationClass.CODE_EXECUTION, "2025-03-09", "2025-03-09", "done")
        val selected = requireNotNull(browserFilter(args, args.keyword, sources, events, ZoneId.of("America/New_York")))
        assertEquals("tool", selected.source)
        assertEquals("s", selected.sessionId)
        assertEquals("bash", selected.toolName)
        assertEquals("CODE_EXECUTION", selected.operationClass)
        assertEquals("done", selected.keyword)
        assertEquals(Instant.parse("2025-03-09T05:00:00Z").toEpochMilli(), selected.from)
        assertEquals(Instant.parse("2025-03-10T04:00:00Z").toEpochMilli() - 1, selected.through)
    }

    @Test fun invalidOrReversedDatesDoNotSilentlyBroadenScope() {
        listOf(AuditLogFilter(fromDay = "2025-02-31"), AuditLogFilter(fromDay = "2025-06-02", toDay = "2025-06-01"))
            .forEach { assertNull(browserFilter(it, "", sources, events)) }
    }

    private fun record(
        id: Long,
        event: String,
        owner: String?,
    ) = DiagnosticRecord("instance", id, owner, DiagnosticKind.LOG, event, id, "secret body", id, DiagnosticContext())

    private fun filter(query: String) = requireNotNull(browserFilter(null, query, sources, events))

    private fun search(query: String) = entries.filter(filter(query)::matches).map { it.processSequence }
}
