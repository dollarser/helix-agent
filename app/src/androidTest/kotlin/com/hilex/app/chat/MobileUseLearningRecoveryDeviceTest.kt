package com.hilex.app.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.agent.WorkflowReviewTarget
import com.hilex.app.application.tools.PreDispatchDenialCommand
import com.hilex.app.application.tools.PreDispatchDenialKind
import com.hilex.app.application.tools.PrepareToolCall
import com.hilex.app.application.tools.ToolSettlementCommand
import com.hilex.app.application.tools.ToolSettlementOrigin
import com.hilex.app.approval.StorageAuditSink
import com.hilex.app.audit.diagnosticLines
import com.hilex.app.audit.fixtureToolObservation
import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticContext
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.infrastructure.agent.RoomTurnLifecycleStore
import com.hilex.app.infrastructure.agent.RoomTurnRoundStore
import com.hilex.app.infrastructure.tools.RoomToolGatewayStore
import com.hilex.app.infrastructure.tools.RoomToolSettlementStore
import com.hilex.core.agent.BufferedModelToolCall
import com.hilex.core.agent.LocalToolCallBatch
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.agent.TerminalCommitCommand
import com.hilex.core.agent.TurnMessageDraft
import com.hilex.core.agent.requireOutcome
import com.hilex.core.agent.turn.CancelTurnCommand
import com.hilex.core.agent.turn.TurnCancellationReceipt
import com.hilex.core.agent.turn.TurnRoundCoordinator
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelRole
import com.hilex.core.model.SystemClock
import com.hilex.core.model.ToolCallState
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MobileUseLearningRecoveryDeviceTest {
    @Test fun cancelAfterLearningOpensKeepsOriginalAnswer() =
        runBlocking {
            Fixture().use { f ->
                val round = f.openLearning()
                val lifecycle = f.lifecycle()
                assertEquals(
                    TurnCancellationReceipt.SignalLive,
                    lifecycle.cancel(
                        CancelTurnCommand(
                            TURN,
                            SESSION,
                            hasLiveDriver = true,
                            parkTerminalDelivery = true,
                            reason = "USER_STOP",
                        ),
                    ),
                )
                val stop = ModelStreamTerminal(TurnState.CANCELLED, "USER_STOP")
                val command = TerminalCommitCommand(round.terminalCheckpoint(), stop)
                assertEquals(stop, lifecycle.commitTerminal(command).requireOutcome())
                assertEquals(stop, lifecycle.commitTerminal(command).requireOutcome())
                f.reopen()
                assertTrue(
                    f
                        .lifecycle()
                        .recoverOnStartup()
                        .interruptedTurns
                        .isEmpty(),
                )
                assertEquals(
                    "CANCELLED",
                    f.storage.turns
                        .resolve(TURN)
                        .state,
                )
                assertEquals(
                    "CANCELLED",
                    f.storage.modelCalls
                        .resolve(REVIEW)
                        .state,
                )
                f.assertHistory(emptyList())
            }
        }

    @Test fun correctableRejectionIsBoundedAcrossDatabaseReopen() =
        runBlocking {
            for (attempts in 1..2) {
                Fixture().use { f ->
                    val round = f.openLearning()
                    repeat(attempts) { index ->
                        assertTrue(f.saveAvailable())
                        f.rejectInput(round, index)
                    }
                    val misleading =
                        (0 until attempts).map { index ->
                            val call = f.storage.toolCalls.resolve("rejected-$index")
                            assertEquals(true, call.correctableRejection)
                            assertEquals(false, call.executionStarted)
                            fixtureToolObservation(
                                DiagnosticContext(sessionId = SESSION, turnId = TURN, toolCallId = call.id),
                                "tool.execution_started",
                                "{}",
                            )
                        }
                    f.reopen()
                    assertEquals(attempts == 1, f.saveAvailable())
                    misleading.forEach { filter ->
                        assertEquals(1, DiagnosticArchives.clear(filter))
                        assertTrue(diagnosticLines(filter).isEmpty())
                    }
                    assertEquals(attempts == 1, f.saveAvailable())
                    if (attempts == 1) f.assertCorrectionBoundToOriginalDocument()
                    val before = f.storage.toolCalls.listByTurn(TURN)
                    f.lifecycle().recoverOnStartup()
                    assertFalse(f.saveAvailable())
                    assertEquals(before, f.storage.toolCalls.listByTurn(TURN))
                    assertEquals(
                        listOf(ANSWER),
                        f.storage.messages
                            .byTurn(TURN)
                            .filter { it.role == ModelRole.ASSISTANT.name && it.kind == ChatHistoryBuilder.KIND_TEXT }
                            .map(f.storage.messages::readContent),
                    )
                }
            }
        }

    @Test fun postAnswerCompleteEmptyDirectoryEnablesWriteImmediately() =
        runBlocking {
            Fixture().use { f ->
                val directory = PATH.substringBeforeLast('/')
                val initial = requireNotNull(WorkflowReviewTarget.create(directory, setOf("read")))
                val round = f.openLearning(initial.kind(setOf("read", "glob", "write", "edit")))
                f.completeReviewTool(
                    round,
                    "read",
                    """{"path":"$directory"}""",
                    """{"path":"$directory","type":"directory","entries":[],"offset":0,"nextOffset":0,"eof":true}""",
                )
                assertEquals(setOf(SAVE), f.target().tools)
                assertTrue(f.target().matches(SAVE, """{"path":"$PATH","content":"Learned steps"}"""))
            }
        }

    @Test fun postAnswerDirectoryReadAndExactMissEnableOnlyTheNamedWrite() =
        runBlocking {
            Fixture().use { f ->
                val directory = PATH.substringBeforeLast('/')
                val filename = PATH.substringAfterLast('/')
                val initial = requireNotNull(WorkflowReviewTarget.create(directory, setOf("read")))
                val round = f.openLearning(initial.kind(setOf("read", "glob", "write", "edit")))
                val readArgs = """{"path":"$directory"}"""
                val globArgs = """{"path":"$directory","pattern":"$filename"}"""
                val saveArgs = """{"path":"$PATH","content":"Learned steps"}"""
                assertTrue(f.target().matches("read", readArgs))
                assertFalse(f.target().matches("read", """{"path":"scope:mobile-use:com.example.other"}"""))
                assertFalse(f.target().matches(SAVE, saveArgs))
                f.completeReviewTool(
                    round,
                    "read",
                    readArgs,
                    """{"path":"$directory","type":"directory","entries":["Existing.md"],""" +
                        """"offset":0,"nextOffset":1,"eof":true}""",
                )
                assertTrue(f.target().matches("glob", globArgs))
                assertFalse(f.target().matches("glob", """{"path":"$directory","pattern":"*.md"}"""))
                assertFalse(f.target().matches(SAVE, saveArgs))
                f.completeReviewTool(
                    round,
                    "glob",
                    globArgs,
                    """{"path":"$directory","matches":[],"offset":0,"complete":true,"truncated":false}""",
                )
                f.reopen()
                assertTrue(f.target().matches(SAVE, saveArgs))
                assertFalse(f.target().matches(SAVE, """{"path":"$directory/Other.md","content":"x"}"""))
            }
        }

    @Test fun postAnswerReadOfListedDocumentEnablesEditOfThatDocument() =
        runBlocking {
            Fixture().use { f ->
                val directory = PATH.substringBeforeLast('/')
                val filename = PATH.substringAfterLast('/')
                val initial = requireNotNull(WorkflowReviewTarget.create(directory, setOf("read")))
                val round = f.openLearning(initial.kind(setOf("read", "glob", "write", "edit")))
                val directoryArgs = """{"path":"$directory"}"""
                val documentArgs = """{"path":"$PATH"}"""
                val editArgs = """{"path":"$PATH","oldText":"Original","newText":"Updated"}"""
                f.completeReviewTool(
                    round,
                    "read",
                    directoryArgs,
                    """{"path":"$directory","type":"directory","entries":["$filename"],""" +
                        """"offset":0,"nextOffset":1,"eof":true}""",
                )
                assertTrue(f.target().matches("read", documentArgs))
                assertFalse(f.target().matches("edit", editArgs))
                f.completeReviewTool(
                    round,
                    "read",
                    documentArgs,
                    """{"path":"$PATH","type":"file","text":"Original","offset":0,"eof":true}""",
                )
                assertTrue(f.target().matches("edit", editArgs))
                assertFalse(f.target().matches("edit", editArgs.replace(filename, "Other.md")))
            }
        }

    @Test fun dispatchedSaveWithoutReceiptIsParkedForReviewWithoutReplay() =
        runBlocking {
            Fixture().use { f ->
                f.dispatchSave(f.openLearning())
                assertNull(f.storage.toolResults.byToolCall(CALL))
                assertFalse(f.saveAvailable())
                // Simulate loss after RUNNING committed. Neither success nor absence of an effect is known.
                f.reopen()
                val report = f.lifecycle().recoverOnStartup()
                assertEquals(listOf(CALL), report.interruptedTurns.getValue(TURN))
                assertEquals(listOf(CALL), report.parkedToolCalls.getValue(TURN))
                f.assertRepeatedRecovery {
                    assertEquals(
                        "INTERRUPTED",
                        f.storage.toolCalls
                            .resolve(CALL)
                            .state,
                    )
                    val summary = RecoverySummaryBuilder.build(f.storage, TURN)
                    assertTrue(summary.contains("call=$CALL $SAVE [INTERRUPTED]"))
                    assertTrue(summary.contains(PATH))
                    assertFalse(summary.contains("\"content\""))
                    assertFalse(summary.contains("打开目标列表并确认标题"))
                    assertEquals(listOf(CALL), f.storage.toolCallReviews.unresolvedToolCallIds(TURN))
                    assertNull(f.storage.toolResults.byToolCall(CALL))
                }
            }
        }

    @Test fun committedSaveReceiptSurvivesRestartWithoutReplay() =
        runBlocking {
            Fixture().use { f ->
                f.dispatchSave(f.openLearning())
                // Synthetic executor output, written through the actual settlement transaction. Stop before backfill.
                val body = """{"path":"$PATH","overwritten":false,"sizeBytes":42}"""
                RoomToolSettlementStore(
                    f.storage,
                    StorageAuditSink(f.storage),
                    f.clock,
                    ::id,
                ).persist(
                    ToolSettlementCommand(CALL, ToolCallState.COMPLETED, "SUCCEEDED", "saved", body, true),
                )
                assertFalse(f.saveAvailable())
                val receipt = requireNotNull(f.storage.toolResults.byToolCall(CALL))
                f.reopen()
                val report = f.lifecycle().recoverOnStartup()
                assertTrue(report.interruptedTurns.getValue(TURN).isEmpty())
                assertTrue(report.parkedToolCalls.isEmpty())
                f.assertRepeatedRecovery {
                    assertEquals(
                        "COMPLETED",
                        f.storage.toolCalls
                            .resolve(CALL)
                            .state,
                    )
                    assertTrue(
                        f.storage.toolCallReviews
                            .unresolvedToolCallIds(TURN)
                            .isEmpty(),
                    )
                    val recovered = requireNotNull(f.storage.toolResults.byToolCall(CALL))
                    assertEquals(receipt, recovered)
                    assertEquals("SUCCEEDED", recovered.status)
                    assertTrue(recovered.verified)
                    assertEquals(body, f.storage.toolResults.readContent(recovered))
                }
            }
        }

    private class Fixture : AutoCloseable {
        private val context = ApplicationProvider.getApplicationContext<Context>()
        private val name = "mobile-use-learning-${id()}.db"
        private val content = File(context.cacheDir, name)
        val clock = SystemClock()
        var storage = HelixStorage.open(context, name, content)
            private set

        fun lifecycle() = RoomTurnLifecycleStore(storage, clock, ::id)

        private var markerKind = reviewKind

        suspend fun openLearning(kind: String = reviewKind): TurnRoundCoordinator {
            markerKind = kind
            storage.sessions.create(SESSION, "Learning recovery", null, null, clock.now().toEpochMilli())
            val round =
                RoomTurnRoundStore.start(
                    storage,
                    clock,
                    ::id,
                    TurnStartSpec(SESSION, TURN, FIRST, "fixture", "Open list"),
                )
            round.beginModelStream().apply(ModelEvent.TextDelta(ANSWER))
            // Start at the journal boundary: the eligible plugin notice and model output are fixture inputs.
            // No global plugin settings, provider, Android automation or workflow file are touched.
            val notice = TurnMessageDraft(ModelRole.SYSTEM, markerKind, "Consider saving the verified route.")
            assertTrue(round.openResponseReview(notice, REVIEW))
            assertEquals("WAITING_MODEL", storage.turns.resolve(TURN).state)
            assertEquals("RUNNING", storage.modelCalls.resolve(REVIEW).state)
            assertHistory(emptyList())
            return round
        }

        fun saveAvailable(): Boolean {
            val rows = storage.messages.byTurn(TURN)
            return availableReviewTarget(storage, rows.single { it.kind == markerKind }, rows) != null
        }

        fun assertCorrectionBoundToOriginalDocument() {
            val rows = storage.messages.byTurn(TURN)
            val target = requireNotNull(availableReviewTarget(storage, rows.single { it.kind == markerKind }, rows))
            assertEquals(PATH, target.path)
            assertFalse(target.matches(SAVE, """{"path":"${PATH.substringBeforeLast('/')}/Other.md"}"""))
        }

        suspend fun rejectInput(
            round: TurnRoundCoordinator,
            index: Int,
        ) {
            val call = "rejected-$index"
            val model = round.snapshot().modelCallId
            val args = """{"path":"$PATH","content":false}"""
            beginTool(round, call, args)
            RoomToolSettlementStore(storage, StorageAuditSink(storage), clock, ::id).persistDenied(
                PreDispatchDenialCommand(
                    TURN,
                    call,
                    SAVE,
                    args,
                    "1",
                    DispatchOutcomeCode.INVALID_ARGUMENTS,
                    "Invalid content",
                    PreDispatchDenialKind.FRAMEWORK_REJECTED,
                    null,
                    ToolSettlementOrigin(model, 0),
                ),
            )
            round.settleBatchCall(call, false)
            round.openNextModelCall(
                listOf(
                    TurnMessageDraft(
                        ModelRole.TOOL,
                        ChatHistoryBuilder.KIND_TOOL_RESULT,
                        """{"id":"provider-$call","tool":"$SAVE","status":"INVALID_ARGUMENTS",""" +
                            """"summary":"Invalid content"}""",
                    ),
                ),
                "next-$index",
            )
        }

        fun target(): WorkflowReviewTarget {
            val rows = storage.messages.byTurn(TURN)
            return requireNotNull(availableReviewTarget(storage, rows.single { it.kind == markerKind }, rows))
        }

        suspend fun completeReviewTool(
            round: TurnRoundCoordinator,
            name: String,
            args: String,
            body: String,
        ) {
            val model = round.snapshot().modelCallId
            val call = "$model-$name"
            beginTool(round, call, args, name)
            val gateway = RoomToolGatewayStore(storage, clock)
            val origin = ToolSettlementOrigin(model, 0)
            val row = gateway.prepare(PrepareToolCall(TURN, call, name, "1", args, null, origin))
            gateway.running(row.id)
            RoomToolSettlementStore(storage, StorageAuditSink(storage), clock, ::id).persist(
                ToolSettlementCommand(row.id, ToolCallState.COMPLETED, "SUCCEEDED", name, body, true),
            )
            round.settleBatchCall(call, sideEffectUnknown = false)
            round.openNextModelCall(
                listOf(
                    TurnMessageDraft(
                        ModelRole.TOOL,
                        ChatHistoryBuilder.KIND_TOOL_RESULT,
                        """{"id":"provider-$call","tool":"$name","status":"SUCCEEDED","result":$body}""",
                    ),
                ),
                "after-$call",
            )
        }

        private suspend fun beginTool(
            round: TurnRoundCoordinator,
            call: String,
            args: String,
            name: String = SAVE,
        ) {
            val batch = LocalToolCallBatch(listOf(BufferedModelToolCall("provider-$call", name, args))) { call }
            round.beginModelStream()
            round.beginToolBatch(listOf(call))
            val encoder = ChatToolMessageEncoder { res, values -> context.getString(res, *values) }
            round.commitModelToolStep(encoder.assistantToolStepJson(batch))
        }

        suspend fun dispatchSave(round: TurnRoundCoordinator) {
            val args = """{"path":"$PATH",
                "content":"# 步骤\n\n打开目标列表并确认标题。"}"""
            beginTool(round, CALL, args)
            val gateway = RoomToolGatewayStore(storage, clock)
            val row =
                gateway.prepare(
                    PrepareToolCall(TURN, CALL, SAVE, "1", args, null, ToolSettlementOrigin(REVIEW, 0)),
                )
            gateway.running(row.id)
            assertEquals("RUNNING", storage.toolCalls.resolve(CALL).state)
        }

        fun assertRepeatedRecovery(checkReceipt: () -> Unit) {
            val messages = storage.messages.byTurn(TURN)
            val sessionLog = DiagnosticFilter(sessionId = SESSION)
            val observations = diagnosticLines(sessionLog)
            val calls = storage.toolCalls.listByTurn(TURN)
            repeat(2) { pass ->
                if (pass > 0) {
                    reopen()
                    val next = lifecycle().recoverOnStartup()
                    assertTrue(next.interruptedTurns.isEmpty())
                    assertTrue(next.parkedToolCalls.isEmpty())
                }
                assertHistory(listOf(CALL))
                assertEquals("INTERRUPTED", storage.turns.resolve(TURN).state)
                assertEquals(REVIEW, storage.toolCalls.resolve(CALL).modelCallId)
                assertEquals(messages, storage.messages.byTurn(TURN))
                assertEquals(calls, storage.toolCalls.listByTurn(TURN))
                assertEquals(observations, diagnosticLines(sessionLog))
                checkReceipt()
            }
        }

        fun assertHistory(calls: List<String>) {
            val messages = storage.messages.byTurn(TURN)
            val answers =
                messages.filter {
                    it.role == ModelRole.ASSISTANT.name &&
                        it.kind == ChatHistoryBuilder.KIND_TEXT
                }
            assertEquals(listOf(ANSWER), answers.map(storage.messages::readContent))
            assertEquals(1, messages.count { storage.messages.readContent(it) == ANSWER })
            assertEquals(1, messages.count { it.role == ModelRole.SYSTEM.name && it.kind == markerKind })
            assertEquals(listOf(TURN), storage.turns.listBySession(SESSION).map { it.id })
            assertEquals(listOf(FIRST, REVIEW), storage.modelCalls.listByTurn(TURN).map { it.id })
            assertEquals("COMPLETED", storage.modelCalls.resolve(FIRST).state)
            assertEquals(calls, storage.toolCalls.listByTurn(TURN).map { it.callId })
        }

        fun reopen() {
            storage.close()
            storage = HelixStorage.open(context, name, content)
        }

        override fun close() {
            storage.close()
            context.deleteDatabase(name)
            content.deleteRecursively()
        }
    }

    private companion object {
        const val SESSION = "session"
        const val TURN = "turn"
        const val FIRST = "answer-model"
        const val REVIEW = "learning-model"
        const val SAVE = "write"
        const val CALL = "local-save"
        const val ANSWER = "The requested list is open."
        const val PATH = "scope:mobile-use:com.example.fixture/打开列表.md"
        val reviewKind = requireNotNull(WorkflowReviewTarget.create(PATH.substringBeforeLast('/'), setOf(SAVE))).kind()

        fun id() = UUID.randomUUID().toString()
    }
}
