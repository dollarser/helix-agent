package com.hilex.app.chat

import com.hilex.app.agent.ChatContextProjection
import com.hilex.app.agent.ContextHistory
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.provider.ProviderModelsIntegrationDeviceTest
import com.hilex.app.test.settleFixtureTerminal
import com.hilex.app.test.startFixtureTurn
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.agent.turn.TurnRoundCoordinator
import com.hilex.core.model.Clock
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.TurnState
import com.hilex.core.storage.entity.transportIdentity
import com.hilex.provider.api.ProviderContextSettings
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.util.UUID

class SessionContextUsageDeviceTest {
    @Test fun stoppedBudgetDetailSurvivesAuditRemovalWithoutInventingATotalLimit() {
        ProviderModelsIntegrationDeviceTest.Fixture().use { f ->
            f.storage.sessions.create("s", "Budget", null, null, 1)
            val clock =
                object : Clock {
                    override fun now(): Instant = Instant.ofEpochMilli(10)
                }
            val turn =
                startFixtureTurn(
                    f.storage,
                    clock,
                    { UUID.randomUUID().toString() },
                    TurnStartSpec("s", "turn", "call", "{}", "fixture"),
                )
            val budget =
                """{"input":12,"inputLimit":16,"instructions":2,"tools":3,"history":6,""" +
                    """"images":1,"used":5,"totalLimit":null,"admissionInput":14,"window":16}"""
            kotlinx.coroutines.runBlocking { turn.recordBudgetRequest(budget, summary = false) }
            turn.settleFixtureTerminal(ModelStreamTerminal(TurnState.FAILED, "CONTEXT_WINDOW_LIMIT"))
            DiagnosticArchives.clear(DiagnosticFilter(turnId = "turn"))
            val reader =
                com.hilex.app.infrastructure.conversation.RoomConversationHistoryReader(
                    f.storage,
                    f.service,
                    { _, args -> args.joinToString(",") },
                    { 0 },
                )
            assertEquals("12,16,2,3,6,1,5,14,16", reader.turn("turn")?.budgetDetail)
        }
    }

    @Test fun anEmptyUnboundSessionIsZeroButImportedHistoryWithoutTelemetryIsUnknown() {
        ProviderModelsIntegrationDeviceTest.Fixture().use { f ->
            f.storage.sessions.create("empty-unbound", "Empty", null, null, 1)
            assertEquals(0L, ChatContextProjection.read(f.storage, "empty-unbound", f.service).usedTokens)
            f.storage.messages.append("imported-message", "empty-unbound", null, "USER", "TEXT", "Imported history")
            assertNull(ChatContextProjection.read(f.storage, "empty-unbound", f.service).usedTokens)
            val id = "empty-unbound"
            f.storage.messages.append("reply", id, null, "ASSISTANT", "TEXT", "New reply")
            val suffix = ContextHistory.loadAfter(f.storage, id, "imported-message")
            assertEquals(mapOf("reply" to "New reply"), suffix?.contents)
            assertNull(ContextHistory.loadAfter(f.storage, id, "unknown"))
        }
    }

    @Test fun usageBelongsToTheSessionAndSurvivesPendingAndDiscardedSummaryCalls() {
        ProviderModelsIntegrationDeviceTest.Fixture().use { f ->
            var time = 1000L
            val clock =
                object : Clock {
                    override fun now(): Instant = Instant.ofEpochMilli(time++)
                }
            val next = { UUID.randomUUID().toString() }
            val config = f.storage.providerConfigs.resolve("p")
            val snapshot =
                buildJsonObject {
                    put("transportIdentity", config.transportIdentity)
                    put("model", "a")
                }.toString()
            f.storage.sessions.create("a", "A", "p", "a", time++)
            f.storage.sessions.create("b", "B", "p", "a", time++)

            fun start(session: String) =
                startFixtureTurn(
                    f.storage,
                    clock,
                    next,
                    TurnStartSpec(session, next(), next(), snapshot, "fixture"),
                )

            fun completed(
                session: String,
                input: Long,
            ) {
                val turn = start(session)
                val stream = kotlinx.coroutines.runBlocking { turn.beginModelStream() }
                stream.apply(ModelEvent.TextDelta("ok"))
                stream.apply(ModelEvent.Usage(input, 1))
                stream.apply(ModelEvent.Completed("stop"))
                turn.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            }
            assertEquals(0L, ChatContextProjection.read(f.storage, "a", f.service).usedTokens)
            val initial = start("a")
            assertNull(ChatContextProjection.read(f.storage, "a", f.service).usedTokens)
            initial.settleFixtureTerminal(ModelStreamTerminal(TurnState.FAILED, "FIXTURE_NO_REQUEST"))
            completed("a", 7474)
            completed("b", 12345)
            f.service.contextSettingsStore
                .write("p", config.transportIdentity, "a", ProviderContextSettings(manualWindow = 128000))
            val updated = ChatContextProjection.read(f.storage, "a", f.service)
            assertEquals(128000L, updated.windowTokens)
            assertEquals("manual", updated.windowSource)

            fun input(session: String) = ChatContextProjection.read(f.storage, session, f.service).inputTokens
            assertEquals(7474L, input("a"))
            assertEquals(12345L, input("b"))
            val pending = start("a")
            assertEquals(7474L, input("a"))
            val stream = kotlinx.coroutines.runBlocking { pending.beginModelStream(compacting = true) }
            kotlinx.coroutines.runBlocking { pending.recordBudgetRequest("{}", summary = true) }
            stream.apply(ModelEvent.TextDelta("oversized summary"))
            stream.apply(ModelEvent.Usage(872, 971))
            stream.apply(ModelEvent.Completed("stop"))
            assertEquals(7474L, input("a"))
            pending.settleFixtureTerminal(ModelStreamTerminal(TurnState.FAILED, "CONTEXT_NO_GAIN"))
            assertEquals(7474L, input("a"))
            assertEquals(12345L, input("b"))
            completed("a", 8000)
            assertEquals(8000L, input("a"))
            assertEquals(12345L, input("b"))
            val working = start("a")
            kotlinx.coroutines.runBlocking { working.beginModelStream() }.apply {
                apply(ModelEvent.Usage(9200, 12))
                apply(ModelEvent.Completed("tool_calls"))
            }
            kotlinx.coroutines.runBlocking { working.beginToolBatch(listOf("tool")) }
            kotlinx.coroutines.runBlocking { working.commitModelToolStep("[]") }
            assertEquals(TurnState.RUNNING_TOOL, working.snapshot().phase)
            assertEquals(9200L, input("a"))
            assertEquals(12345L, input("b"))
        }
    }
}
