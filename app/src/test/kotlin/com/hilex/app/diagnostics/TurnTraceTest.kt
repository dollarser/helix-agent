package com.hilex.app.diagnostics

import com.hilex.core.storage.dao.LogTurnRow
import com.hilex.core.storage.dao.TraceModelRow
import com.hilex.core.storage.dao.TraceRows
import com.hilex.core.storage.dao.TraceToolRow
import com.hilex.core.storage.dao.TraceTurnRow
import com.hilex.core.storage.entity.MessageEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

class TurnTraceTest {
    private val turn = TraceTurnRow("turn", "session")
    private val tool = TraceToolRow("row", "local-call", "read", "DONE", "first")
    private val message = MessageEntity("message", "session", "turn", "TOOL", "TOOL_RESULT", null, 3)
    private val first = TraceModelRow("first", 1, "DONE", 100, 120, "{}", null, null)
    private val second =
        first.copy(
            id = "second",
            ordinal = 2,
            settledAt = null,
            providerSnapshot = """{"model":"target","private":"do-not-show"}""",
            usage = """{"inputTokens":0,"outputTokens":19}""",
            requestManifest = """{"c":"second","t":130,"cp":5,"tr":true,"m":[["message","t"]],"i":["input"]}""",
        )
    private val rows = TraceRows(turn, listOf(first, second), listOf(tool), listOf(message))
    private val body =
        """{"id":"provider-call","callRef":"turn/local-call","tool":"read","status":"OK","summary":"do-not-show"}"""

    @Test
    fun sessionTurnSummaryIsSingleLineAndFallsBackWhenBlank() {
        val row = LogTurnRow("turn", 42, "  第一行\n\t第二行  ")
        assertEquals(LogTurn("turn", 42, "第一行 第二行"), row.toLogTurn())
        assertNull(row.copy(summary = "\t\n").toLogTurn().summary)
        assertNull(row.copy(summary = null).toLogTurn().summary)
        val credential = "sk-" + "a".repeat(24)
        assertFalse(requireNotNull(row.copy(summary = credential).toLogTurn().summary).contains(credential))
    }

    @Test
    fun reportsExactLaterManifestReferenceWithoutCopyingContents() {
        val raw = requireNotNull(second.requestManifest).replace("second", "latest")
        val latest = second.copy(id = "latest", ordinal = 3, requestManifest = raw)
        var reads = 0
        val trace =
            rows.copy(models = listOf(first, second, latest)).projectTurnTrace {
                reads++
                body
            }
        assertEquals(1, reads)
        assertEquals("second", trace.toolCalls.single().resultReferencedByModelCallId)
        val model = trace.modelCalls[1]
        assertEquals("target", model.model)
        assertEquals(0L, model.inputTokens)
        assertEquals(19L, model.outputTokens)
        assertNull(model.settledAt)
        assertFalse(trace.toString().contains("do-not-show"))
    }

    @Test
    fun deliveryEvidenceRequiresItsOwnManifestAndSeparatesAttempts() {
        val manifest = """{"c":"second","delivery":[
            {"attempt":1,"stage":"ENCODED","results":[{"position":2,"tool":"view_image","text":"INLINE","images":1}]},
            {"attempt":2,"stage":"BODY_WRITTEN","results":[{"position":2,"tool":"view_image","text":"REQUEST_BUDGET",
            "images":0,"omitted":"IMAGE_BUDGET_EXCEEDED"}]}]}"""

        fun trace(raw: String) =
            rows
                .copy(models = listOf(second.copy(requestManifest = raw)))
                .projectTurnTrace { error("manifest facts do not depend on logs or message content") }
                .modelCalls
                .single()
        assertEquals(listOf("ENCODED", "BODY_WRITTEN"), trace(manifest).deliveries.map { it.stage })
        assertEquals(
            TraceResultDelivery(2, "view_image", "REQUEST_BUDGET", 0, "IMAGE_BUDGET_EXCEEDED"),
            trace(manifest)
                .deliveries
                .last()
                .results
                .single(),
        )
        assertEquals(emptyList<TraceDeliveryAttempt>(), trace(manifest.replace("second", "other")).deliveries)
    }

    @Test
    fun rejectsOtherCallWrongRoleWrongManifestOwnerAndMissingEvidence() {
        val manifest = requireNotNull(second.requestManifest)
        for (raw in listOf(manifest.replace("second", "other"), manifest.replace("\"t\"]", "\"a\"]"), "{", null)) {
            val sample = rows.copy(models = listOf(first, second.copy(requestManifest = raw)))
            val trace = sample.projectTurnTrace { error("unexpected read") }
            assertNull(trace.toolCalls.single().resultReferencedByModelCallId)
        }
        for (bad in listOf(body.replace("local-call", "another"), body.replace("read", "bash"), "{", null)) {
            assertNull(
                rows
                    .projectTurnTrace { bad }
                    .toolCalls
                    .single()
                    .resultReferencedByModelCallId,
            )
        }
        assertNull(
            rows
                .projectTurnTrace { throw IOException() }
                .toolCalls
                .single()
                .resultReferencedByModelCallId,
        )
        val tooLarge = rows.projectTurnTrace { throw IllegalArgumentException("exceeds budget") }
        assertNull(tooLarge.toolCalls.single().resultReferencedByModelCallId)
        val invalid = second.copy(ordinal = 0, usage = """{"inputTokens":-1,"outputTokens":"19"}""")
        val trace = rows.copy(models = listOf(invalid, first)).projectTurnTrace { body }
        assertNull(trace.toolCalls.single().resultReferencedByModelCallId)
        assertNull(trace.modelCalls.first().inputTokens)
        assertNull(trace.modelCalls.first().outputTokens)
    }
}
