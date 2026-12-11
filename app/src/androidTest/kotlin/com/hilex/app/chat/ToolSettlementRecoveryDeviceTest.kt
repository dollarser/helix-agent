package com.hilex.app.chat

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.HelixApplication
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.application.tools.PreDispatchDenialKind
import com.hilex.app.application.tools.ToolPresentationFact
import com.hilex.app.application.tools.ToolPresentationSink
import com.hilex.app.application.tools.ToolSettlement
import com.hilex.app.application.tools.ToolSettlementCommand
import com.hilex.app.approval.StorageAuditSink
import com.hilex.app.audit.diagnosticLines
import com.hilex.app.audit.fixtureToolObservation
import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticContext
import com.hilex.app.infrastructure.agent.GoalTurnStart
import com.hilex.app.infrastructure.agent.RoomGoalRunCommands
import com.hilex.app.infrastructure.agent.TurnRecovery
import com.hilex.app.infrastructure.tools.RoomGoalToolCallBudget
import com.hilex.app.infrastructure.tools.RoomToolSettlementStore
import com.hilex.app.provider.InAppMcpServer
import com.hilex.core.agent.GoalWakeReason
import com.hilex.core.model.BoundToolResult
import com.hilex.core.model.Clock
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.Sha256
import com.hilex.core.model.ToolCallState
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.extensions.mcp.McpCredentialLookup
import com.hilex.extensions.mcp.McpEndpointGate
import com.hilex.extensions.mcp.McpNetworkPermit
import com.hilex.extensions.mcp.McpResultBlock
import com.hilex.extensions.mcp.McpServerConfig
import com.hilex.extensions.mcp.McpToolRuntime
import com.hilex.tools.framework.DecisionSource
import com.hilex.tools.framework.DispatchAuditEvent
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ToolSettlementRecoveryDeviceTest {
    @Test fun gatewayPreparationRollsBackAndBudgetReservationCannotReplay() =
        Fixture().use { f ->
            val store =
                com.hilex.app.infrastructure.tools
                    .RoomToolGatewayStore(f.storage, f.clock)
            val command =
                com.hilex.app.application.tools.PrepareToolCall(
                    "turn",
                    "gateway-call",
                    "read",
                    "1",
                    "{}",
                    "intent",
                    null,
                )
            assertThrows(IllegalStateException::class.java) {
                f.storage.withTransaction {
                    store.prepare(command)
                    error("rollback preparation")
                }
            }
            assertNull(f.storage.toolCalls.byTurnAndCallId("turn", "gateway-call"))
            assertTrue(store.reserveGoalCall("turn", command.callId))
            assertEquals(false, store.reserveGoalCall("turn", command.callId))
            val row = store.prepare(command)
            assertEquals("session", store.awaitingApproval("turn", row.callId))
            assertEquals(false, store.canReviewApproval("another-session", "turn", row.callId))
            assertEquals("session", store.running(row.id).sessionId)
        }

    @Test fun gatewayScriptParentChecksOwnershipAndCommitsProvenanceAtomically() =
        Fixture().use { f ->
            val store =
                com.hilex.app.infrastructure.tools
                    .RoomToolGatewayStore(f.storage, f.clock)
            val row = f.call("gateway-parent")
            val child =
                com.hilex.app.application.tools.ScriptParentCommand(
                    "another-session",
                    "turn",
                    "child-call",
                    row.callId,
                    "read",
                    false,
                )
            assertThrows(IllegalArgumentException::class.java) { store.recordScriptParent(child) }
            assertNull(f.storage.scriptParentId("turn", child.callId))
            store.recordScriptParent(child.copy(sessionId = "session"))
            assertEquals(row.id, f.storage.scriptParentId("turn", child.callId))
            assertThrows(IllegalStateException::class.java) {
                f.storage.withTransaction {
                    store.recordScriptParent(child.copy(sessionId = "session", callId = "rolled-back-child"))
                    error("rollback script provenance")
                }
            }
            assertNull(f.storage.scriptParentId("turn", "rolled-back-child"))
        }

    @Test fun gatewayLoopSnapshotHonorsSteeringAndRejectsUntrustedObservationAudit() =
        Fixture().use { f ->
            val store =
                com.hilex.app.infrastructure.tools
                    .RoomToolGatewayStore(f.storage, f.clock)
            f.call("first-loop-call")
            f.persist("first-loop-call")
            val snapshot = store.loopHistory("turn")
            assertEquals(listOf("first-loop-call"), snapshot.calls.map { it.id })
            assertEquals(true, snapshot.results["first-loop-call"]?.verified)
            store.resetLoopProgress("turn")
            assertTrue(store.loopHistory("turn").calls.isEmpty())
            f.call("second-loop-call")
            f.persist("second-loop-call")
            val event =
                DispatchAuditEvent(
                    correlationId = "second-loop-call",
                    turnId = "turn",
                    sessionId = "session",
                    toolName = "read",
                    toolVersion = "1",
                    startedAt = 1L,
                    policyDecidedAt = null,
                    approvalAcquiredAt = null,
                    executionStartedAt = 1L,
                    finishedAt = 1L,
                    code = DispatchOutcomeCode.SUCCESS,
                    decisionSource = DecisionSource.POLICY,
                    operationClass = ToolOperationClass.READ_ONLY,
                    bindingHash = null,
                    actionFingerprint = null,
                    outputHash = null,
                    outputTruncated = false,
                    executionDetail = buildJsonObject { put("trusted", true) },
                    jobObservation = true,
                )
            val payload = requireNotNull(event.executionDetail).toString()
            val misleading =
                fixtureToolObservation(
                    DiagnosticContext(sessionId = "session", turnId = "turn", toolCallId = "second-loop-call"),
                    "tool.execution_finished",
                    payload,
                )
            assertTrue(store.loopHistory("turn").observations.isEmpty())
            StorageAuditSink(f.storage).record(event)
            assertEquals(1, DiagnosticArchives.clear(misleading))
            assertTrue(diagnosticLines(misleading).isEmpty())
            val next = store.loopHistory("turn")
            assertEquals(listOf("second-loop-call"), next.calls.map { it.id })
            assertEquals(JsonPrimitive(true), next.observations["second-loop-call"]?.get("trusted"))
            assertEquals(listOf("first-loop-call"), snapshot.calls.map { it.id })
        }

    @Test fun committedFactsReachPresentationOnlyAfterResultAndBudgetCommit() =
        Fixture().use { f ->
            val call = f.call("fact-order")
            var published = 0
            val settlement =
                ToolSettlement(
                    RoomToolSettlementStore(
                        f.storage,
                        StorageAuditSink(f.storage),
                        f.clock,
                    ) { UUID.randomUUID().toString() },
                    ToolPresentationSink { fact ->
                        published++
                        check(fact is ToolPresentationFact.Settled)
                        assertEquals(ToolCallState.COMPLETED, fact.state)
                        assertEquals(
                            "COMPLETED",
                            f.storage.toolCalls
                                .resolve(call.id)
                                .state,
                        )
                        assertEquals(
                            true,
                            f.storage.toolResults
                                .byToolCall(call.id)
                                ?.verified,
                        )
                        assertEquals(
                            1,
                            f.storage.goals
                                .resolve(f.goalId)
                                .toolCalls,
                        )
                    },
                    { null },
                )
            val outcome = ToolDispatchOutcome.Succeeded(BoundToolResult("saved", Sha256("a".repeat(64)), false, 1))
            settlement.settleToolCall(call.id, call.callId, call.name, outcome)
            settlement.settleToolCall(call.id, call.callId, call.name, outcome)
            assertEquals(2, published)
            assertEquals(
                1,
                f.storage.goals
                    .resolve(f.goalId)
                    .toolCalls,
            )
            assertEquals(
                1,
                f.storage.toolCalls
                    .listByTurn("turn")
                    .size,
            )
        }

    @Test fun preDispatchRejectionCommitsOriginalIdentityResultAndDispatchFactsBeforeProjection() =
        Fixture().use { f ->
            var published = 0
            val settlement =
                ToolSettlement(
                    RoomToolSettlementStore(
                        f.storage,
                        StorageAuditSink(f.storage),
                        f.clock,
                    ) { UUID.randomUUID().toString() },
                    ToolPresentationSink { fact ->
                        published++
                        check(fact is ToolPresentationFact.Settled)
                        assertEquals(true, fact.preDispatch)
                        assertEquals(
                            "FAILED",
                            f.storage.toolCalls
                                .resolve("malformed-call")
                                .state,
                        )
                        assertEquals(
                            "FAILED",
                            f.storage.toolResults
                                .byToolCall("malformed-call")
                                ?.status,
                        )
                        assertEquals(
                            false,
                            f.storage.toolCalls
                                .resolve("malformed-call")
                                .executionStarted,
                        )
                    },
                    { null },
                )
            val outcome =
                settlement.persistPreDispatchDenied(
                    "turn",
                    "malformed-call",
                    "bad name",
                    "[]",
                    "unknown",
                    DispatchOutcomeCode.UNKNOWN_TOOL,
                    "Unavailable binding",
                    PreDispatchDenialKind.FRAMEWORK_REJECTED,
                )
            fixtureToolObservation(
                DiagnosticContext(sessionId = "session", turnId = "turn", toolCallId = "malformed-call"),
                "tool.execution_started",
                "{}",
            )
            assertEquals(
                com.hilex.feature.conversation.presentation.StopEffect.NOT_STARTED,
                loadStopFacts(f.storage, "turn").actions.single().effect,
            )
            assertEquals(DispatchOutcomeCode.UNKNOWN_TOOL, outcome.code)
            assertEquals(1, published)
        }

    @Test
    @Suppress("LongMethod") // Keep each injected transaction failure, rollback and retry assertion together.
    fun preDispatchFactAndBudgetFailureRollBackTheWholeCommand() {
        for (phase in listOf("UPDATE OF executionStarted ON tool_calls", "UPDATE ON goal_usage_reservations")) {
            Fixture().use { f ->
                val callId = "rejected"
                check(RoomGoalToolCallBudget(f.storage, f.clock).reserve("turn", callId))
                var published = 0
                val settlement =
                    ToolSettlement(
                        RoomToolSettlementStore(
                            f.storage,
                            StorageAuditSink(f.storage),
                            f.clock,
                        ) { UUID.randomUUID().toString() },
                        ToolPresentationSink { published++ },
                        { null },
                    )
                f.sql("CREATE TRIGGER fail_denial BEFORE $phase BEGIN SELECT RAISE(ABORT, 'fixture failure'); END")
                assertThrows(RuntimeException::class.java) {
                    settlement.persistPreDispatchDenied(
                        "turn",
                        callId,
                        "bad name",
                        "[]",
                        "unknown",
                        DispatchOutcomeCode.UNKNOWN_TOOL,
                        "Unavailable binding",
                        PreDispatchDenialKind.FRAMEWORK_REJECTED,
                    )
                }
                assertEquals(0, published)
                assertNull(f.storage.toolCalls.byTurnAndCallId("turn", callId))
                assertNull(f.storage.toolResults.byToolCall(callId))
                assertEquals(
                    0,
                    f.storage.goals
                        .resolve(f.goalId)
                        .toolCalls,
                )
                f.sql("DROP TRIGGER fail_denial")
                settlement.persistPreDispatchDenied(
                    "turn",
                    callId,
                    "bad name",
                    "[]",
                    "unknown",
                    DispatchOutcomeCode.UNKNOWN_TOOL,
                    "Unavailable binding",
                    PreDispatchDenialKind.FRAMEWORK_REJECTED,
                )
                assertEquals(1, published)
                assertEquals(
                    1,
                    f.storage.goals
                        .resolve(f.goalId)
                        .toolCalls,
                )
                f.reopen()
                assertEquals(
                    "FAILED",
                    f.storage.toolCalls
                        .resolve(callId)
                        .state,
                )
                assertNotNull(f.storage.toolResults.byToolCall(callId))
                assertEquals(
                    false,
                    f.storage.toolCalls
                        .resolve(callId)
                        .executionStarted,
                )
            }
        }
    }

    @Test fun failedDiagnosticsSurviveProjectionFailureAndRoomReopenWithoutReplay() =
        Fixture().use { f ->
            val call = f.call("failed-diagnostics")
            val app = ApplicationProvider.getApplicationContext<HelixApplication>().appContainer
            val strings: (Int, Array<out Any>) -> String = { _, _ -> error("projection unavailable") }
            val settlement =
                ToolSettlement(
                    RoomToolSettlementStore(
                        f.storage,
                        app.toolPipeline.auditSink,
                        f.clock,
                    ) { UUID.randomUUID().toString() },
                    ToolPresentationSink { strings(0, emptyArray()) },
                    { null },
                )
            val outcome =
                ToolDispatchOutcome.ExecutionFailed(
                    DispatchOutcomeCode.TOOL_FAILED,
                    "failure-prefix " + "诊断😀".repeat(5000),
                    requiresReview = true,
                )
            settlement.settleToolCall(call.id, call.callId, call.name, outcome, sideEffectUnknown = true)
            f.reopen()
            val result = f.storage.toolResults.byToolCall(call.id)!!
            assertEquals(false, result.verified)
            assertEquals("NEEDS_REVIEW", result.status)
            assertEquals(
                "NEEDS_REVIEW",
                f.storage.toolCalls
                    .resolve(call.id)
                    .state,
            )
            val request = failedReadRequest()
            val page = ToolResultReadTool.read(f.storage, request) as ToolExecutorResult.Completed
            assertTrue(page.output.toString().contains("failure-prefix"))
            assertEquals(
                1,
                f.storage.toolCalls
                    .listByTurn("turn")
                    .size,
            )
            assertEquals(
                1,
                f.storage.goals
                    .resolve(f.goalId)
                    .toolCalls,
            )
        }

    @Test
    fun failedCommitStillPropagatesBeforeAnyProjection() =
        Fixture().use { f ->
            val call = f.call("failed-commit")
            val app = ApplicationProvider.getApplicationContext<HelixApplication>().appContainer
            var notifications = 0
            val strings: (Int, Array<out Any>) -> String = { _, _ ->
                notifications++
                "projection"
            }
            val settlement =
                ToolSettlement(
                    RoomToolSettlementStore(
                        f.storage,
                        app.toolPipeline.auditSink,
                        f.clock,
                    ) { UUID.randomUUID().toString() },
                    ToolPresentationSink { strings(0, emptyArray()) },
                    { null },
                )
            val outcome = ToolDispatchOutcome.Succeeded(BoundToolResult("payload", Sha256("a".repeat(64)), false, 1))
            f.sql(
                "CREATE TRIGGER fail_settle BEFORE INSERT ON tool_results " +
                    "BEGIN SELECT RAISE(ABORT, 'fixture failure'); END",
            )
            assertThrows(RuntimeException::class.java) {
                settlement.settleToolCall(call.id, call.callId, call.name, outcome)
            }
            assertEquals(0, notifications)
            assertEquals(
                "RUNNING",
                f.storage.toolCalls
                    .resolve(call.id)
                    .state,
            )
            assertNull(f.storage.toolResults.byToolCall(call.id))
            assertEquals(
                0,
                f.storage.goals
                    .resolve(f.goalId)
                    .toolCalls,
            )
        }

    @Test
    fun committedResultSurvivesProjectionFailureAndRepeatedRecovery() =
        Fixture().use { f ->
            val call = f.call("committed")
            val app = ApplicationProvider.getApplicationContext<HelixApplication>().appContainer
            var notifications = 0
            val strings: (Int, Array<out Any>) -> String = { _, _ ->
                notifications++
                error("injected projection failure after commit")
            }
            val settlement =
                ToolSettlement(
                    RoomToolSettlementStore(
                        f.storage,
                        app.toolPipeline.auditSink,
                        f.clock,
                    ) { UUID.randomUUID().toString() },
                    ToolPresentationSink { strings(0, emptyArray()) },
                    { null },
                )
            val outcome = ToolDispatchOutcome.Succeeded(BoundToolResult("payload", Sha256("a".repeat(64)), false, 1))
            settlement.settleToolCall(call.id, call.callId, call.name, outcome)
            assertEquals(1, notifications)
            val saved = f.storage.toolResults.byToolCall(call.id)
            assertNotNull(saved)
            f.reopen()
            repeat(2) { TurnRecovery(f.storage, f.clock).recover() }
            assertEquals(
                "COMPLETED",
                f.storage.toolCalls
                    .resolve(call.id)
                    .state,
            )
            assertEquals(saved, f.storage.toolResults.byToolCall(call.id))
            assertEquals(
                1,
                f.storage.goals
                    .resolve(f.goalId)
                    .toolCalls,
            )
        }

    @Test
    fun effectBeforeFailedCommitRemainsUncertainAfterRepeatedRecovery() =
        Fixture().use { f ->
            f.call("effect")
            val effect = File(f.context.cacheDir, "${f.name}-effect")
            try {
                effect.appendText("executed once\n")
                f.sql(
                    "CREATE TRIGGER fail_settle BEFORE INSERT ON tool_results " +
                        "BEGIN SELECT RAISE(ABORT, 'fixture failure'); END",
                )
                assertThrows(RuntimeException::class.java) { f.persist("effect") }
                f.sql("DROP TRIGGER fail_settle")
                f.reopen()
                repeat(2) { TurnRecovery(f.storage, f.clock).recover() }
                assertEquals(
                    "INTERRUPTED",
                    f.storage.toolCalls
                        .resolve("effect")
                        .state,
                )
                assertNull(f.storage.toolResults.byToolCall("effect"))
                assertEquals(listOf("executed once"), effect.readLines())
                assertEquals(
                    "INTERRUPTED",
                    f.storage.turns
                        .resolve("turn")
                        .state,
                )
            } finally {
                effect.delete()
            }
        }

    @Test fun repliedMcpWriteIsNotReplayedWhenResultInsertFails() {
        org.junit.Assume.assumeTrue(com.hilex.app.profile.ChannelCapabilities.ADVANCED_AVAILABLE)
        Fixture().use { f ->
            val effects = java.util.concurrent.CopyOnWriteArrayList<String>()
            InAppMcpServer(readOnlyHint = false, toolReply = { args ->
                effects.add(args.getString("case"))
                org.json.JSONObject().put(
                    "content",
                    org.json.JSONArray().put(
                        org.json
                            .JSONObject()
                            .put("type", "text")
                            .put("text", "write receipt"),
                    ),
                )
            }).use { peer ->
                peer.start()
                val config =
                    McpServerConfig
                        .disabled(
                            "fixture",
                            "http://127.0.0.1:${peer.port}/mcp",
                        ).copy(enabled = true)
                val runtime =
                    McpToolRuntime(
                        McpCredentialLookup { error("unexpected credential request") },
                        McpEndpointGate { McpNetworkPermit(it.host, listOf(byteArrayOf(127, 0, 0, 1))) },
                        "helix-test",
                        "1",
                    )
                val id = "mcp-write"
                val args = buildJsonObject { put("case", id) }
                val call = f.call(id, "mcp.fixture.${InAppMcpServer.TOOL_NAME}", args.toString())
                val request =
                    ExecutableToolCall(
                        call.id,
                        call.name,
                        "1",
                        args,
                        ExecutionTargetType.LOCAL_ANDROID,
                        Instant.now().plusSeconds(15),
                        NoCancellation,
                    )
                val result = runtime.caller(config).call(request, InAppMcpServer.TOOL_NAME)
                val receipt = (result.blocks.single() as McpResultBlock.Text).text
                assertEquals("write receipt", receipt)
                verifyRecoveryAfterMcpInsertFailure(f, call.id, receipt)
                assertEquals(listOf(call.id), effects.toList())
            }
        }
    }

    private fun verifyRecoveryAfterMcpInsertFailure(
        f: Fixture,
        callId: String,
        receipt: String,
    ) {
        f.sql(
            "CREATE TRIGGER fail_mcp BEFORE INSERT ON tool_results " +
                "BEGIN SELECT RAISE(ABORT, 'mcp insert failed'); END",
        )
        val failure = assertThrows(RuntimeException::class.java) { f.persist(callId, receipt) }
        val causes = generateSequence<Throwable>(failure) { it.cause }
        assertTrue(causes.any { "mcp insert failed" in it.message.orEmpty() })
        assertEquals(
            "RUNNING",
            f.storage.toolCalls
                .resolve(callId)
                .state,
        )
        assertNull(f.storage.toolResults.byToolCall(callId))
        f.sql("DROP TRIGGER fail_mcp")
        f.reopen()
        repeat(2) { TurnRecovery(f.storage, f.clock).recover() }
        assertEquals(
            "INTERRUPTED",
            f.storage.toolCalls
                .resolve(callId)
                .state,
        )
        assertEquals(
            "INTERRUPTED",
            f.storage.turns
                .resolve("turn")
                .state,
        )
        assertNull(f.storage.toolResults.byToolCall(callId))
    }

    @Test
    fun failedStartCommitLeavesPendingCallCancelledAfterRecovery() =
        Fixture().use { f ->
            val call = f.call("not-started")
            f.storage.toolCalls.updateState(call, ToolCallState.PENDING)
            f.sql(
                "CREATE TRIGGER fail_start BEFORE UPDATE OF state ON tool_calls " +
                    "BEGIN SELECT RAISE(ABORT, 'fixture failure'); END",
            )
            assertThrows(RuntimeException::class.java) { f.storage.toolCalls.updateState(call, ToolCallState.RUNNING) }
            f.sql("DROP TRIGGER fail_start")
            f.reopen()
            repeat(2) { TurnRecovery(f.storage, f.clock).recover() }
            assertEquals(
                "CANCELLED",
                f.storage.toolCalls
                    .resolve(call.id)
                    .state,
            )
            assertEquals(
                "CANCELLED",
                f.storage.toolResults
                    .byToolCall(call.id)
                    ?.status,
            )
            assertEquals(
                1,
                f.storage.goals
                    .resolve(f.goalId)
                    .toolCalls,
            )
        }

    @Test
    fun bodyWriteFailureLeavesCallAndBudgetUnsettled() =
        Fixture().use { f ->
            f.call("body")
            val backup = File(f.content.parentFile, "${f.content.name}-backup")
            check(f.content.renameTo(backup))
            try {
                f.content.writeText("not a directory")
                assertThrows(Exception::class.java) { f.persist("body") }
                assertEquals(
                    "RUNNING",
                    f.storage.toolCalls
                        .resolve("body")
                        .state,
                )
                assertNull(f.storage.toolResults.byToolCall("body"))
                assertEquals(
                    0,
                    f.storage.goals
                        .resolve(f.goalId)
                        .toolCalls,
                )
            } finally {
                f.content.delete()
                check(backup.renameTo(f.content))
            }
            f.persist("body")
            assertEquals(
                1,
                f.storage.goals
                    .resolve(f.goalId)
                    .toolCalls,
            )
        }

    @Test
    fun resultVerificationStateAndBudgetFailuresRollBackTogether() {
        for (phase in listOf(
            "INSERT ON tool_results",
            "UPDATE OF verified ON tool_results",
            "UPDATE OF state ON tool_calls",
            "UPDATE ON goal_usage_reservations",
        )) {
            Fixture().use { f ->
                val call = f.call("first")
                f.sql("CREATE TRIGGER fail_settle BEFORE $phase BEGIN SELECT RAISE(ABORT, 'fixture failure'); END")
                assertThrows(RuntimeException::class.java) { f.persist(call.id) }
                assertEquals(
                    "RUNNING",
                    f.storage.toolCalls
                        .resolve(call.id)
                        .state,
                )
                assertNull(f.storage.toolResults.byToolCall(call.id))
                assertEquals(
                    0,
                    f.storage.goals
                        .resolve(f.goalId)
                        .toolCalls,
                )
                f.sql("DROP TRIGGER fail_settle")
                f.persist(call.id)
                f.persist(call.id)
                f.reopen()
                assertEquals(
                    "COMPLETED",
                    f.storage.toolCalls
                        .resolve(call.id)
                        .state,
                )
                assertEquals(
                    true,
                    f.storage.toolResults
                        .byToolCall(call.id)
                        ?.verified,
                )
                assertEquals(
                    1,
                    f.storage.goals
                        .resolve(f.goalId)
                        .toolCalls,
                )
            }
        }
    }

    @Test
    fun terminalParentDoesNotHideUnsettledChildrenAfterReopen() =
        Fixture().use { f ->
            f.call("lost")
            val queued = f.call("queued")
            f.storage.toolCalls.updateState(queued, ToolCallState.PENDING)
            f.call("saved")
            f.persist("saved")
            val turn = f.storage.turns.resolve("turn")
            f.storage.turns.updateState(turn, TurnState.FAILED, turn.stepCount, 2_000, "SETTLEMENT_FAILED")
            f.reopen()
            TurnRecovery(f.storage, f.clock).recover()
            assertEquals(
                "NEEDS_REVIEW",
                f.storage.toolCalls
                    .resolve("lost")
                    .state,
            )
            assertEquals(
                "COMPLETED",
                f.storage.toolCalls
                    .resolve("saved")
                    .state,
            )
            assertNotNull(f.storage.toolResults.byToolCall("saved"))
            assertEquals(
                "CANCELLED",
                f.storage.toolCalls
                    .resolve("queued")
                    .state,
            )
            assertEquals(
                "CANCELLED",
                f.storage.toolResults
                    .byToolCall("queued")
                    ?.status,
            )
            assertEquals(
                3,
                f.storage.goals
                    .resolve(f.goalId)
                    .toolCalls,
            )
            TurnRecovery(f.storage, f.clock).recover()
            assertEquals(
                3,
                f.storage.goals
                    .resolve(f.goalId)
                    .toolCalls,
            )
        }

    private fun failedReadRequest() =
        ExecutableToolCall(
            "reader",
            ToolResultReadTool.NAME,
            "1",
            buildJsonObject {
                put("resultRef", JsonPrimitive("turn/failed-diagnostics"))
                put("offset", JsonPrimitive(0))
            },
            ExecutionTargetType.LOCAL_ANDROID,
            Instant.now().plusSeconds(5),
            NoCancellation,
            "session",
            "turn",
        )

    private class Fixture : AutoCloseable {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "settlement-${UUID.randomUUID()}.db"
        val content = File(context.cacheDir, name)
        var storage = HelixStorage.open(context, name, content)
        val clock =
            object : Clock {
                override fun now(): Instant = Instant.ofEpochMilli(2_000)
            }
        val goalId: String

        init {
            storage.sessions.create("session", "Settlement", null, null, 1_000)
            val goals = RoomGoalRunCommands(storage, clock) { UUID.randomUUID().toString() }
            goalId = goals.create("Check settlement", listOf("Saved"), GoalBudgets(maxGoalRounds = 256))
            requireNotNull(
                goals.start(
                    GoalTurnStart(
                        goalId,
                        GoalWakeReason.USER_OPEN,
                        TurnStartSpec("session", "turn", "model", "snapshot", "run"),
                        TurnBudgets(maxOutputTokens = 800),
                    ),
                ),
            )
        }

        fun call(
            id: String,
            name: String = "read",
            args: String = "{}",
        ) = storage.toolCalls.append(id, "turn", id, name, "1", args, "RUNNING").also {
            check(RoomGoalToolCallBudget(storage, clock).reserve("turn", id))
        }

        fun persist(
            id: String,
            payload: String = "payload",
        ) = RoomToolSettlementStore(
            storage,
            StorageAuditSink(storage),
            clock,
        ) { UUID.randomUUID().toString() }.persist(
            ToolSettlementCommand(
                id,
                ToolCallState.COMPLETED,
                "SUCCEEDED",
                "saved",
                payload,
                true,
            ),
        )

        fun sql(statement: String) =
            SQLiteDatabase
                .openDatabase(
                    context.getDatabasePath(name).path,
                    null,
                    SQLiteDatabase.OPEN_READWRITE,
                ).use { it.execSQL(statement) }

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
}
