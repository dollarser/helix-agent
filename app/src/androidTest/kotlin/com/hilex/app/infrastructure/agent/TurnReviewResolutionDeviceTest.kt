package com.hilex.app.infrastructure.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.chat.loadTurnRecoverySources
import com.hilex.app.infrastructure.agent.TurnReviewResolution
import com.hilex.app.infrastructure.agent.createRoomTurnEngine
import com.hilex.app.test.FixtureGoalRunCoordinator
import com.hilex.app.test.bindFixtureLifecycle
import com.hilex.app.test.fixtureAdmissionCommand
import com.hilex.app.test.parkFixtureForReview
import com.hilex.core.agent.GoalWakeReason
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.agent.RunControlConfig
import com.hilex.core.agent.TerminalCommitCommand
import com.hilex.core.agent.TurnMessageDraft
import com.hilex.core.agent.TurnTerminalCheckpoint
import com.hilex.core.agent.requireOutcome
import com.hilex.core.agent.turn.ReviewResolutionCommand
import com.hilex.core.agent.turn.ToolReviewSubmission
import com.hilex.core.agent.turn.TurnAdmissionResult
import com.hilex.core.agent.turn.TurnReviewResolutionResult
import com.hilex.core.agent.turn.TurnRoundCoordinator
import com.hilex.core.model.AgentMode
import com.hilex.core.model.Clock
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.GoalState
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.model.ToolCallState
import com.hilex.core.model.ToolEffectReviewDecision
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.repository.ProviderConfigSpec
import com.hilex.feature.conversation.presentation.recoverySummary
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class TurnReviewResolutionDeviceTest {
    @Test
    fun deterministicReviewClosesOldTurnAndGoalRunWithoutOpeningAnotherModelCall() =
        runBlocking {
            val storage = isolatedStorage()
            try {
                val fixture = createGoalFixture(storage)
                completeFirstRound(storage, fixture.coordinator)
                parkReviewBatch(storage, fixture.coordinator)
                val beforeModelCalls = storage.modelCalls.listByTurn(TURN).map { it.id }
                val beforeToolMessages = toolResultMessageIds(storage)

                val resolution = TurnReviewResolution(storage, fixture.clock)
                val command =
                    ReviewResolutionCommand(
                        turnId = TURN,
                        clientActionId = "review-action-1",
                        expectedTurnState = TurnState.NEEDS_REVIEW,
                        submissions =
                            listOf(
                                ToolReviewSubmission(
                                    LOCAL_UNKNOWN,
                                    ToolEffectReviewDecision.CONFIRMED_NOT_APPLIED,
                                    2_500L,
                                ),
                            ),
                    )

                assertTrue(resolution.resolve(command) is TurnReviewResolutionResult.Resolved)
                assertResolvedAttempt(
                    storage,
                    fixture,
                    beforeModelCalls,
                    beforeToolMessages,
                    "INTERRUPTED(REVIEW_RESOLVED)",
                )

                assertTrue(resolution.resolve(command) is TurnReviewResolutionResult.Resolved)
                assertResolvedAttempt(
                    storage,
                    fixture,
                    beforeModelCalls,
                    beforeToolMessages,
                    "INTERRUPTED(REVIEW_RESOLVED)",
                )
            } finally {
                storage.close()
            }
        }

    @Test
    fun acknowledgedUnknownClosesOldTurnWithoutCancellingOrReplaying() =
        runBlocking {
            val storage = isolatedStorage()
            try {
                val fixture = createGoalFixture(storage)
                parkReviewBatch(storage, fixture.coordinator)
                val beforeModelCalls = storage.modelCalls.listByTurn(TURN).map { it.id }
                val beforeToolMessages = toolResultMessageIds(storage)

                val result =
                    TurnReviewResolution(storage, fixture.clock).resolve(
                        ReviewResolutionCommand(
                            turnId = TURN,
                            clientActionId = "review-unknown-1",
                            expectedTurnState = TurnState.NEEDS_REVIEW,
                            submissions =
                                listOf(
                                    ToolReviewSubmission(
                                        LOCAL_UNKNOWN,
                                        ToolEffectReviewDecision.ACKNOWLEDGED_UNKNOWN,
                                        2_500L,
                                    ),
                                ),
                        ),
                    )

                assertTrue(result is TurnReviewResolutionResult.Resolved)
                val turn = storage.turns.resolve(TURN)
                assertEquals(TurnState.INTERRUPTED.name, turn.state)
                assertEquals("EFFECT_STATE_ACKNOWLEDGED_UNKNOWN", turn.errorCode)
                assertEquals(beforeModelCalls, storage.modelCalls.listByTurn(TURN).map { it.id })
                assertEquals(beforeToolMessages, toolResultMessageIds(storage))
                assertEquals(GoalState.PAUSED.name, storage.goals.resolve(fixture.goalId).state)
                assertEquals(
                    "INTERRUPTED(REVIEW_ACKNOWLEDGED_UNKNOWN)",
                    storage.goalRuns.resolve(fixture.bindingRunId).outcome,
                )
                assertEquals(
                    ToolEffectReviewDecision.ACKNOWLEDGED_UNKNOWN.name,
                    storage.toolCallReviews.findByToolCallId(LOCAL_UNKNOWN)?.decision,
                )
                val unknown = storage.toolCalls.resolve(LOCAL_UNKNOWN)
                assertEquals(ToolCallState.NEEDS_REVIEW.name, unknown.state)
                assertEquals(UNKNOWN_INTENT, unknown.modelIntent)
            } finally {
                storage.close()
            }
        }

    @Test
    fun laterObservationAndAssistantTextLeaveOriginalCallReviewable() =
        runBlocking {
            val storage = isolatedStorage()
            try {
                seedObservationHistory(storage)
                val checkpoint =
                    TurnTerminalCheckpoint(
                        SESSION,
                        TURN,
                        TurnState.RECEIVING_MODEL,
                        MODEL_CALL_2,
                        2,
                        false,
                        false,
                        "observed",
                        null,
                    )
                val clock = FixedClock(2_000L)
                val commit = TerminalCommitCommand(checkpoint, ModelStreamTerminal(TurnState.COMPLETED, null))
                val terminal = TurnSettlement(storage, clock) { "answer" }.commitTerminal(commit).requireOutcome()
                assertEquals(TurnState.INTERRUPTED, terminal.state)
                assertEquals("RECOVERY_HOST_FINISHED", storage.turns.resolve(TURN).recoveryEndedReason)
                assertTrue(!storage.turns.claimRecovery(TURN, 3_000L))
                assertEquals("COMPLETED", storage.modelCalls.resolve(MODEL_CALL_2).state)
                assertEquals("observed", storage.messages.readContent(storage.messages.resolve("answer")))
                val facts = loadTurnRecoverySources(storage, SESSION).single().facts
                val summary = recoverySummary(facts)
                assertEquals(listOf(LOCAL_UNKNOWN), summary.pendingReview.map { it.callId })
                val command =
                    ReviewResolutionCommand(
                        TURN,
                        "manual-review",
                        TurnState.INTERRUPTED,
                        listOf(ToolReviewSubmission(LOCAL_UNKNOWN, ToolEffectReviewDecision.CONFIRMED_APPLIED)),
                    )
                val resolution = TurnReviewResolution(storage, clock)
                val wrongTarget =
                    command.copy(
                        submissions =
                            listOf(
                                ToolReviewSubmission(LOCAL_OK, ToolEffectReviewDecision.CONFIRMED_APPLIED),
                            ),
                    )
                val rejected = runCatching { resolution.resolve(wrongTarget) }.exceptionOrNull()
                assertTrue(rejected?.message.orEmpty().contains("REVIEW_TARGET_MISMATCH"))
                assertEquals(null, storage.turnReviewReceipts.find(TURN))
                assertEquals(resolution.resolve(command), resolution.resolve(command))
                assertEquals("CONFIRMED_APPLIED", storage.toolCallReviews.findByToolCallId(LOCAL_UNKNOWN)?.decision)
                assertEquals("NEEDS_REVIEW", storage.toolCalls.resolve(LOCAL_UNKNOWN).state)
                assertEquals("NEEDS_REVIEW", storage.toolResults.byToolCall(LOCAL_UNKNOWN)?.status)
                assertEquals(listOf("later-result"), toolResultMessageIds(storage))
            } finally {
                storage.close()
            }
        }

    private fun seedObservationHistory(storage: HelixStorage) {
        storage.sessions.create(SESSION, "Review", null, null, 1_000L)
        var turn = storage.turns.start(TURN, SESSION, 1_000L)
        for (phase in listOf(TurnState.BUILDING_CONTEXT, TurnState.WAITING_MODEL, TurnState.RECEIVING_MODEL)) {
            turn = storage.turns.updateState(turn, phase, 2, null, null)
        }
        storage.messages.append(
            "original-batch",
            SESSION,
            TURN,
            "ASSISTANT",
            ChatHistoryBuilder.KIND_TOOL_CALLS,
            """[{"id":"wire-unknown","localId":"local-unknown","name":"bash","arguments":"{}"}]""",
        )
        storage.toolCalls.append(LOCAL_UNKNOWN, TURN, LOCAL_UNKNOWN, "bash", "1", "{}", "NEEDS_REVIEW")
        storage.toolResults.append("result-unknown", LOCAL_UNKNOWN, "NEEDS_REVIEW", "effect uncertain", null)
        storage.messages.append(
            "later-batch",
            SESSION,
            TURN,
            "ASSISTANT",
            ChatHistoryBuilder.KIND_TOOL_CALLS,
            """[{"id":"wire-ok","localId":"local-ok","name":"time_now","arguments":"{}"}]""",
        )
        storage.toolCalls.append(LOCAL_OK, TURN, LOCAL_OK, "time_now", "1", "{}", "COMPLETED")
        storage.toolResults.append("result-ok", LOCAL_OK, "SUCCEEDED", "observed", null)
        storage.messages.append(
            "later-result",
            SESSION,
            TURN,
            "TOOL",
            ChatHistoryBuilder.KIND_TOOL_RESULT,
            "observed",
        )
        storage.modelCalls.append(MODEL_CALL_2, TURN, SNAPSHOT, "RUNNING")
    }

    private fun assertResolvedAttempt(
        storage: HelixStorage,
        fixture: GoalFixture,
        modelCalls: List<String>,
        toolMessages: List<String>,
        runOutcome: String,
    ) {
        val turn = storage.turns.resolve(TURN)
        assertEquals(TurnState.INTERRUPTED.name, turn.state)
        assertEquals("EFFECT_REVIEW_RESOLVED", turn.errorCode)
        assertEquals(modelCalls, storage.modelCalls.listByTurn(TURN).map { it.id })
        assertEquals(toolMessages, toolResultMessageIds(storage))
        val unknown = storage.toolCalls.resolve(LOCAL_UNKNOWN)
        assertEquals(ToolCallState.NEEDS_REVIEW.name, unknown.state)
        assertEquals(UNKNOWN_INTENT, unknown.modelIntent)
        assertEquals("NEEDS_REVIEW", storage.toolResults.byToolCall(LOCAL_UNKNOWN)?.status)
        assertEquals(GoalState.PAUSED.name, storage.goals.resolve(fixture.goalId).state)
        assertEquals(fixture.runCount, storage.goals.resolve(fixture.goalId).runCount)
        val run = storage.goalRuns.resolve(fixture.bindingRunId)
        assertNotNull(run.endedAt)
        assertEquals(runOutcome, run.outcome)
    }

    private fun createGoalFixture(storage: HelixStorage): GoalFixture {
        val clock = FixedClock(2_000L)
        var nextId = 0
        val ids = { "review-id-" + nextId++ }
        // `sessions.providerId` is a real FK to `provider_configs` (SET NULL on delete), so the
        // provider row must exist before the session binds to it.
        storage.providerConfigs.save(
            ProviderConfigSpec(
                id = PROVIDER,
                displayName = "Review provider",
                protocol = ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                endpoint = "https://provider-review.invalid/v1",
                model = MODEL,
                headersJson = "{}",
                secretAlias = "review-provider-secret",
                capabilitySnapshot = "{}",
            ),
        )
        storage.sessions.create(SESSION, "Review", PROVIDER, MODEL, 1_000L)
        val goalBudgets = GoalBudgets(maxGoalRounds = 256)
        val goalId = FixtureGoalRunCoordinator(storage, clock, ids).create("finish safely", emptyList(), goalBudgets)
        val control =
            RunControlConfig(
                AgentMode.GOAL,
                true,
                TurnBudgets(maxOutputTokens = 4_000),
                ReasoningEffort.LOW,
                goalBudgets,
            )
        val engine =
            createRoomTurnEngine(storage, clock, ids)
        val admitted =
            engine
                .admit(
                    fixtureAdmissionCommand(
                        TurnStartSpec(SESSION, TURN, MODEL_CALL_1, SNAPSHOT, "do work"),
                        control = control,
                        wakeReason = GoalWakeReason.USER_OPEN,
                        providerId = PROVIDER,
                        modelId = MODEL,
                        goal =
                            com.hilex.core.agent.turn.TurnGoalIntent
                                .Explicit(goalId),
                    ),
                ).bindFixtureLifecycle(engine) as TurnAdmissionResult.Started
        val binding = requireNotNull(storage.goalTurnBindings.byTurn(TURN))
        return GoalFixture(
            clock,
            ids,
            goalId,
            admitted.turn.coordinator,
            binding.runId,
            storage.goals.resolve(goalId).runCount,
        )
    }

    private fun completeFirstRound(
        storage: HelixStorage,
        coordinator: TurnRoundCoordinator,
    ) {
        kotlinx.coroutines.runBlocking { coordinator.beginModelStream() }
        kotlinx.coroutines.runBlocking { coordinator.beginToolBatch(listOf(LOCAL_OLD)) }
        kotlinx.coroutines.runBlocking {
            coordinator.commitModelToolStep(
                "[{\"id\":\"$WIRE_OLD\",\"localId\":\"$LOCAL_OLD\",\"name\":\"time_now\",\"arguments\":\"{}\"}]",
            )
        }
        storage.toolCalls.append(LOCAL_OLD, TURN, LOCAL_OLD, "time_now", "1", "{}", ToolCallState.COMPLETED.name)
        storage.toolResults.append("result-old", LOCAL_OLD, "SUCCEEDED", "old-ok", null)
        coordinator.settleBatchCall(LOCAL_OLD, sideEffectUnknown = false)
        kotlinx.coroutines.runBlocking {
            coordinator.openNextModelCall(
                listOf(
                    TurnMessageDraft(
                        ModelRole.TOOL,
                        ChatHistoryBuilder.KIND_TOOL_RESULT,
                        "{\"id\":\"$WIRE_OLD\",\"tool\":\"time_now\",\"status\":\"SUCCEEDED\",\"summary\":\"old-ok\"}",
                    ),
                ),
                MODEL_CALL_2,
            )
        }
    }

    private fun parkReviewBatch(
        storage: HelixStorage,
        coordinator: TurnRoundCoordinator,
    ) {
        kotlinx.coroutines.runBlocking { coordinator.beginModelStream() }
        kotlinx.coroutines.runBlocking { coordinator.beginToolBatch(listOf(LOCAL_OK, LOCAL_UNKNOWN)) }
        kotlinx.coroutines.runBlocking {
            coordinator.commitModelToolStep(
                "[{\"id\":\"$WIRE_OK\",\"localId\":\"$LOCAL_OK\",\"name\":\"time_now\"," +
                    "\"arguments\":\"{}\"},{\"id\":\"$WIRE_UNKNOWN\",\"localId\":\"$LOCAL_UNKNOWN\"," +
                    "\"name\":\"bash\",\"arguments\":\"{}\"}]",
            )
        }
        storage.toolCalls.append(LOCAL_OK, TURN, LOCAL_OK, "time_now", "1", "{}", ToolCallState.COMPLETED.name)
        storage.toolResults.append("result-ok", LOCAL_OK, "SUCCEEDED", "new-ok", null)
        storage.toolCalls.append(
            LOCAL_UNKNOWN,
            TURN,
            LOCAL_UNKNOWN,
            "bash",
            "1",
            "{}",
            ToolCallState.NEEDS_REVIEW.name,
            UNKNOWN_INTENT,
        )
        storage.toolResults.append("result-unknown", LOCAL_UNKNOWN, "NEEDS_REVIEW", "effect uncertain", null)
        coordinator.settleBatchCall(LOCAL_OK, sideEffectUnknown = false)
        coordinator.settleBatchCall(LOCAL_UNKNOWN, sideEffectUnknown = true)
        coordinator.parkFixtureForReview(listOf(LOCAL_UNKNOWN))
    }

    private fun toolResultMessageIds(storage: HelixStorage): List<String> =
        storage.messages
            .listBySession(SESSION)
            .filter {
                it.turnId == TURN && it.role == ModelRole.TOOL.name && it.kind == ChatHistoryBuilder.KIND_TOOL_RESULT
            }.map { it.id }

    private fun isolatedStorage(): HelixStorage {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val suffix = UUID.randomUUID().toString()
        return HelixStorage.open(context, "turn-review-$suffix.db", File(context.filesDir, "turn-review-$suffix"))
    }

    private class FixedClock(
        private val millis: Long,
    ) : Clock {
        override fun now(): Instant = Instant.ofEpochMilli(millis)
    }

    private data class GoalFixture(
        val clock: Clock,
        val ids: () -> String,
        val goalId: String,
        val coordinator: TurnRoundCoordinator,
        val bindingRunId: String,
        val runCount: Int,
    )

    private companion object {
        const val SESSION = "session-review"
        const val TURN = "turn-review"
        const val PROVIDER = "provider-review"
        const val UNKNOWN_INTENT = "Write requested file"
        const val MODEL = "model-review"
        const val SNAPSHOT = """{"providerId":"provider-review","model":"model-review"}"""
        const val MODEL_CALL_1 = "model-call-1"
        const val MODEL_CALL_2 = "model-call-2"
        const val LOCAL_OLD = "local-old"
        const val LOCAL_OK = "local-ok"
        const val LOCAL_UNKNOWN = "local-unknown"
        const val WIRE_OLD = "wire-old"
        const val WIRE_OK = "wire-ok"
        const val WIRE_UNKNOWN = "wire-unknown"
    }
}
