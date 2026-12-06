package com.hilex.app.export

import com.hilex.app.diagnostics.DiagnosticArchive
import com.hilex.app.diagnostics.DiagnosticContext
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.diagnostics.DiagnosticGap
import com.hilex.app.diagnostics.DiagnosticGapReason
import com.hilex.app.diagnostics.DiagnosticKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CancellationException

class RuntimeLogExportTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun savedPickerScopeIncludesEveryFilterAndSurvivesArchiveCleanup() {
        val archive = DiagnosticArchive(folder.newFolder().toPath(), { emptySet() }, { 200L })
        val context = DiagnosticContext("session", "turn", "model", "call", 1, "read", "READ")

        fun add(
            time: Long,
            event: String = "tool.done",
            scope: DiagnosticContext = context,
        ) = assertTrue(archive.append(DiagnosticKind.NORMAL, event, "结果\nsecond line", "owner", time, context = scope))
        add(99)
        add(100)
        add(110)
        add(111)
        add(105, "display.done")
        add(105, scope = context.copy(turnId = "other"))
        val filter =
            DiagnosticFilter(
                source = "tool",
                event = "tool.done",
                level = "info",
                from = 100,
                through = 110,
                sessionId = "session",
                turnId = "turn",
                modelCallId = "model",
                toolCallId = "call",
                owner = "owner",
                keyword = "完成",
                toolName = "read",
                operationClass = "READ",
                keywordAliases = setOf("tool.done"),
            )
        val frozen = restoreExportScope(filter.exportScope().toString())
        assertEquals(filter, frozen)
        val document = folder.newFile("user.jsonl")
        val result = document.outputStream().use { writeRuntimeLogExport(frozen, it, {}, archive::export) }
        assertEquals(RuntimeLogCoverage(2, 0), result)
        assertEquals(2, archive.clear(filter))
        val rows = document.readLines(Charsets.UTF_8).map { Json.parseToJsonElement(it).jsonObject }
        assertEquals(filter.exportScope(), rows.first()["scope"])
        assertEquals(
            listOf("100", "110"),
            rows.subList(1, 3).map { it.getValue("createdAt").jsonPrimitive.content }.sorted(),
        )
        assertTrue(rows.subList(1, 3).all { it.getValue("body").jsonPrimitive.content == "结果\nsecond line" })
        assertEquals(
            "coverage",
            rows
                .last()
                .getValue("type")
                .jsonPrimitive.content,
        )
    }

    @Test fun emptyScopeAndDamageDoNotClaimHistoricalCompleteness() {
        val bytes = ByteArrayOutputStream()
        val result =
            writeRuntimeLogExport(DiagnosticFilter(), bytes, {}, { _, _, _ ->
                listOf(DiagnosticGap("seg", 8, 24, DiagnosticGapReason.INVALID_RECORD))
            })
        assertEquals(RuntimeLogCoverage(0, 1), result)
        val rows =
            bytes
                .toString(
                    "UTF-8",
                ).lines()
                .filter(String::isNotEmpty)
                .map { Json.parseToJsonElement(it).jsonObject }
        assertEquals("8", rows[1].getValue("byteStart").jsonPrimitive.content)
        assertEquals("24", rows[1].getValue("byteEndExclusive").jsonPrimitive.content)
        assertEquals(
            "unknown",
            rows
                .last()
                .getValue("historicalCompleteness")
                .jsonPrimitive.content,
        )
    }

    @Test fun cancelledScanAndWriteFailureCannotPublishSuccess() {
        val bytes = ByteArrayOutputStream()
        var cancelled = false
        assertThrows(CancellationException::class.java) {
            writeRuntimeLogExport(
                DiagnosticFilter(),
                bytes,
                { if (cancelled) throw CancellationException() },
            ) { _, check, _ ->
                cancelled = true
                check()
                emptyList()
            }
        }
        assertFalse(bytes.toString("UTF-8").contains("historicalCompleteness"))
        val failed =
            object : OutputStream() {
                override fun write(b: Int): Unit = throw IOException()
            }
        assertThrows(IOException::class.java) {
            writeRuntimeLogExport(
                DiagnosticFilter(),
                failed,
                {},
            ) { _, _, _ -> error("Must not scan after write failure") }
        }
    }
}
