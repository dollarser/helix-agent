package com.hilex.app.infrastructure.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.audit.runLog
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.core.agent.RequestBudgetDiagnostics
import com.hilex.core.agent.turn.TurnRoundCoordinator
import com.hilex.core.model.Clock
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ModelToolSchema
import com.hilex.core.model.ToolName
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.UUID

/** Exercises the production diagnostic producer and Room sink before model streaming. */
class TurnDiagnosticStoreDeviceTest {
    @Test fun emptyToolCostDoesNotPreventModelStreaming() = verifyToolCost(emptyList())

    @Test fun manyToolCostsRemainBoundedAndDoNotPersistToolContent() =
        verifyToolCost(
            (0 until 100).map { index ->
                ModelToolSchema(
                    ToolName("private_tool_$index"),
                    "private description",
                    "{\"description\":\"${"x".repeat(index * 10)}\"}",
                )
            },
        )

    @Test fun unknownDiagnosticsAndOversizedCostsAreRejectedWithoutJournalChanges() =
        fixture { storage, turn ->
            val before = runLog(DiagnosticFilter(modelCallId = "model"))
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { turn.recordDiagnostic("tools.unknown", "{}") }
            }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { turn.recordDiagnostic("tools.cost", "x".repeat(513)) }
            }
            assertEquals(before, runLog(DiagnosticFilter(modelCallId = "model")))
            assertEquals(TurnState.WAITING_MODEL.name, storage.turns.resolve("turn").state)
            turn.beginModelStream()
            assertEquals(TurnState.RECEIVING_MODEL.name, storage.turns.resolve("turn").state)
        }

    private fun verifyToolCost(tools: List<ModelToolSchema>) =
        fixture { storage, turn ->
            val request = ModelRequest("model", listOf(ModelMessage(ModelRole.USER, "private question")), tools)
            val payload = RequestBudgetDiagnostics.tools(request)
            assertTrue(payload.length <= 512)
            val prior = runLog(DiagnosticFilter(modelCallId = "model"))
            turn.recordDiagnostic("tools.cost", payload)
            val record =
                runLog(DiagnosticFilter(modelCallId = "model"))
                    .drop(prior.size)
                    .single { it.event == "tools.cost" }
            assertEquals(payload, record.body)
            assertEquals("model", record.modelCallId)
            assertFalse(record.body.contains("private"))
            assertEquals(TurnState.WAITING_MODEL.name, storage.turns.resolve("turn").state)
            turn.beginModelStream()
            assertEquals(TurnState.RECEIVING_MODEL.name, storage.turns.resolve("turn").state)
            assertEquals("RUNNING", storage.modelCalls.resolve("model").state)
        }

    private fun fixture(block: suspend (HelixStorage, TurnRoundCoordinator) -> Unit) =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val name = "turn-diagnostics-${UUID.randomUUID()}.db"
            val files = File(context.cacheDir, name)
            val storage = HelixStorage.open(context, name, files)
            val clock =
                object : Clock {
                    override fun now(): Instant = Instant.ofEpochMilli(2_000)
                }
            try {
                storage.sessions.create("session", "Diagnostics fixture", null, null, 1_000)
                val turn =
                    RoomTurnRoundStore.start(
                        storage,
                        clock,
                        { UUID.randomUUID().toString() },
                        TurnStartSpec("session", "turn", "model", "snapshot", "question"),
                    )
                block(storage, turn)
            } finally {
                storage.close()
                context.deleteDatabase(name)
                files.deleteRecursively()
            }
        }
}
