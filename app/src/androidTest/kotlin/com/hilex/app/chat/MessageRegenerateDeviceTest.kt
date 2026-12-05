package com.hilex.app.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.audit.diagnosticLines
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.infrastructure.agent.RoomGoalRoundAllowance
import com.hilex.app.infrastructure.agent.TurnAdmission
import com.hilex.app.infrastructure.agent.createRoomTurnEngine
import com.hilex.app.test.bindFixtureLifecycle
import com.hilex.app.test.fixtureAdmissionCommand
import com.hilex.app.test.settleFixtureTerminal
import com.hilex.core.agent.GoalWakeReason
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.agent.RunControlConfig
import com.hilex.core.agent.runtime.TurnEngine
import com.hilex.core.agent.turn.TurnAdmissionResult
import com.hilex.core.agent.turn.TurnRoundCoordinator
import com.hilex.core.model.AgentMode
import com.hilex.core.model.Clock
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.repository.ProviderConfigSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.UUID

class MessageRegenerateDeviceTest {
    @Test
    fun regenerateSupersedesOldAssistantAndSubsequentTurnArtifacts() =
        fixture { storage ->
            // `messages.turnId` is a real FK to `turns`; the Turn row must exist before its
            // messages are written (production order: admit the Turn, then append its messages).
            val turn1 = start(storage, "t1", null)
            storage.messages.append("u1", "s", "t1", "USER", "TEXT", "Calculate 2+2")
            val asst1 = storage.messages.append("a1", "s", "t1", "ASSISTANT", "TEXT", "It is 5")
            storage.messages.append("tool-1", "s", "t1", "TOOL", "TOOL_RESULT", "tool result")
            turn1.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))

            val replacement = start(storage, "t2", null, regenerateTarget = asst1.id)
            replacement.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))

            val reloadedUser = storage.messages.resolve("u1")
            val reloadedAsst = storage.messages.resolve("a1")
            val reloadedTool = storage.messages.resolve("tool-1")

            assertNull("user message must remain active", reloadedUser.supersededBy)
            assertEquals("req-t2", reloadedAsst.supersededBy)
            assertEquals("req-t2", reloadedTool.supersededBy)
            assertEquals(2, storage.turns.listBySession("s").size)
            assertNotNull(storage.turnRuntimeRecords.find("t2"))
        }

    @Test
    fun failedAtomicRegenerateRollsBackSupersedingAndPreservesOldAnswer() =
        fixture { storage ->
            val turn1 = start(storage, "t1", null)
            storage.messages.append("u1", "s", "t1", "USER", "TEXT", "Hello")
            val asst1 = storage.messages.append("a1", "s", "t1", "ASSISTANT", "TEXT", "Original answer")
            // Intentionally leave turn1 running (non-terminal) so session is busy!
            // Attempting to regenerate while session is busy must fail atomically
            val refused =
                TurnAdmission(storage, testClock) { UUID.randomUUID().toString() }
                    .start(
                        fixtureAdmissionCommand(
                            TurnStartSpec(
                                sessionId = "s",
                                turnId = "t-fail",
                                firstModelCallId = "m-fail",
                                providerSnapshot = "snapshot",
                                userText = null,
                                clientRequestId = "req-fail",
                                inputFingerprint = "fp-fail",
                                regenerateMessageId = asst1.id,
                            ),
                            control = control,
                            wakeReason = GoalWakeReason.USER_OPEN,
                            providerId = "provider",
                            modelId = "model",
                        ),
                    )
            assertTrue(refused is TurnAdmissionResult.Blocked)

            val preservedAsst = storage.messages.resolve(asst1.id)
            assertNull("old answer must NOT be superseded after admission failure", preservedAsst.supersededBy)
            assertEquals("Original answer", storage.messages.readContent(preservedAsst))
            assertEquals(1, storage.turns.listBySession("s").size)
        }

    @Test
    fun staleOrAlreadySupersededTargetFailsClosedWithoutModifyingStorage() =
        fixture { storage ->
            val turn1 = start(storage, "t1", null)
            storage.messages.append("u1", "s", "t1", "USER", "TEXT", "Question 1")
            val asst1 = storage.messages.append("a1", "s", "t1", "ASSISTANT", "TEXT", "Answer 1")
            turn1.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))

            // Regenerate a1 once
            val turn2 = start(storage, "t2", null, regenerateTarget = asst1.id)
            val asst2 = storage.messages.append("a2", "s", "t2", "ASSISTANT", "TEXT", "Answer 2")
            turn2.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))

            // Trying to regenerate a1 again fails because it is already superseded
            assertThrows(Exception::class.java) {
                start(storage, "t3", null, regenerateTarget = asst1.id)
            }

            // a2 is the latest active assistant message and is not affected
            val currentAsst = storage.messages.resolve(asst2.id)
            assertNull(currentAsst.supersededBy)
            assertEquals(2, storage.turns.listBySession("s").size)
        }

    @Test
    fun duplicateRegenerateReceiptReturnsOriginalReplacementBeforeAnyFreshSideEffect() =
        fixture { storage ->
            val answerId = completedOriginalAnswer(storage)
            val ids = { UUID.randomUUID().toString() }
            val admission = TurnAdmission(storage, testClock, ids)
            val engine =
                createRoomTurnEngine(
                    storage,
                    testClock,
                    ids,
                )
            val first =
                admitRegenerate(admission, "t2", "regen-request", "regen-fingerprint", answerId)
                    .bindFixtureLifecycle(engine)
                    as TurnAdmissionResult.Started
            kotlinx.coroutines.runBlocking { first.turn.coordinator.beginModelStream() }
            first.turn.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))

            val goalsBeforeReplay = storage.goals.list()
            val duplicate =
                admitRegenerate(
                    admission,
                    "t3",
                    "regen-request",
                    "regen-fingerprint",
                    answerId,
                    poisonFreshExpectations = true,
                )

            assertEquals(TurnAdmissionResult.Deduplicated("t2"), duplicate)
            assertEquals(goalsBeforeReplay, storage.goals.list())
            assertNoProposedTurn(storage, "t3")
            assertEquals("regen-request", storage.messages.resolve(answerId).supersededBy)

            val conflict =
                admitRegenerate(
                    admission,
                    "t4",
                    "regen-request",
                    "different-fingerprint",
                    answerId,
                    poisonFreshExpectations = true,
                )
            assertEquals(TurnAdmissionResult.Conflict, conflict)
            assertEquals(goalsBeforeReplay, storage.goals.list())
            assertNoProposedTurn(storage, "t4")
        }

    @Test
    fun completedAndBlockedGoalsRefuseRegenerationWithoutHidingHistory() {
        for (state in listOf("COMPLETED", "BLOCKED")) {
            fixture { storage ->
                val answer = completedOriginalAnswer(storage)
                val goal = regenerationGoal(storage, state)
                val history = storage.messages.allRevisions("s")
                assertEquals(TurnAdmissionResult.GoalRefused, regenerateGoal(storage, goal, answer))
                assertEquals(history, storage.messages.allRevisions("s"))
                assertEquals(state, storage.goals.resolve(goal).state)
                assertTrue(storage.goalRuns.listByGoal(goal).isEmpty())
                assertNoProposedTurn(storage, "replacement")
            }
        }
    }

    @Test
    fun exhaustedGoalKeepsBudgetBlockButDoesNotSupersedeAnswer() =
        fixture { storage ->
            val answer = completedOriginalAnswer(storage)
            val goal = regenerationGoal(storage, "RUNNING")
            val run = storage.goalRuns.open("used-round", goal, "FOREGROUND_CONTINUATION", 1)
            storage.goalTurnBindings.bind("t1", run.id)
            storage.goalRuns.finish(run, "COMPLETED", 2, 0, 0, 0, 0)
            storage.goals.updateGoal(storage.goals.resolve(goal).copy(state = "PAUSED"))
            assertEquals(1, RoomGoalRoundAllowance(storage).used(goal))
            assertTrue(storage.goalRuns.listOpenByGoal(goal).isEmpty())
            val history = storage.messages.allRevisions("s")
            assertEquals(TurnAdmissionResult.GoalRefused, regenerateGoal(storage, goal, answer))
            assertEquals("BLOCKED", storage.goals.resolve(goal).state)
            assertEquals("BLOCKED(round-limit)", storage.goals.resolve(goal).finishReason)
            assertEquals(history, storage.messages.allRevisions("s"))
            assertEquals(1, storage.goalRuns.listByGoal(goal).size)
            assertNoProposedTurn(storage, "replacement")
        }

    @Test
    fun admittedGoalRegenerationCommitsHistoryRunAndRuntimeTogether() =
        fixture { storage ->
            val answer = completedOriginalAnswer(storage)
            val goal = regenerationGoal(storage, "READY")
            assertTrue(regenerateGoal(storage, goal, answer) is TurnAdmissionResult.Started)
            assertEquals("goal-regenerate", storage.messages.resolve(answer).supersededBy)
            assertEquals(1, storage.goalRuns.listByGoal(goal).size)
            assertNotNull(storage.turnRuntimeRecords.find("replacement"))
            assertNotNull(storage.goalTurnBindings.byTurn("replacement"))
        }

    @Test
    fun invalidHistoryAfterGoalAdmissionRollsBackTheNewRunAndTurn() =
        fixture { storage ->
            completedOriginalAnswer(storage)
            val goal = regenerationGoal(storage, "READY")
            val before = storage.goals.resolve(goal)
            val history = storage.messages.allRevisions("s")
            val goalLog = DiagnosticFilter(owner = goal)
            val beforeLog = diagnosticLines(goalLog)
            assertThrows(IllegalArgumentException::class.java) {
                regenerateGoal(storage, goal, "missing-answer")
            }
            assertEquals(before, storage.goals.resolve(goal))
            assertEquals(history, storage.messages.allRevisions("s"))
            assertEquals(beforeLog, diagnosticLines(goalLog))
            assertTrue(storage.goalRuns.listByGoal(goal).isEmpty())
            assertNoProposedTurn(storage, "replacement")
        }

    private fun regenerationGoal(
        storage: HelixStorage,
        state: String,
    ): String {
        val id =
            com.hilex.app.infrastructure.agent
                .RoomGoalRunCommands(storage, testClock) {
                    UUID.randomUUID().toString()
                }.create("Synthetic objective", listOf("Verified result"), GoalBudgets(maxGoalRounds = 1))
        storage.goals.updateGoal(storage.goals.resolve(id).copy(state = state))
        return id
    }

    private fun regenerateGoal(
        storage: HelixStorage,
        goal: String,
        answer: String,
    ): TurnAdmissionResult =
        TurnAdmission(storage, testClock) { UUID.randomUUID().toString() }.start(
            fixtureAdmissionCommand(
                TurnStartSpec(
                    sessionId = "s",
                    turnId = "replacement",
                    firstModelCallId = "replacement-model",
                    providerSnapshot = "snapshot",
                    userText = null,
                    clientRequestId = "goal-regenerate",
                    inputFingerprint = "goal-regenerate-fingerprint",
                    regenerateMessageId = answer,
                ),
                control = control,
                wakeReason = GoalWakeReason.USER_OPEN,
                providerId = "provider",
                modelId = "model",
                goal =
                    com.hilex.core.agent.turn.TurnGoalIntent
                        .Explicit(goal),
            ),
        )

    private fun completedOriginalAnswer(storage: HelixStorage): String {
        val original = start(storage, "t1", null)
        storage.messages.append("u1", "s", "t1", "USER", "TEXT", "Question")
        val answer = storage.messages.append("a1", "s", "t1", "ASSISTANT", "TEXT", "Original")
        original.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
        return answer.id
    }

    private fun admitRegenerate(
        admission: TurnAdmission,
        turnId: String,
        requestId: String,
        fingerprint: String,
        answerId: String,
        poisonFreshExpectations: Boolean = false,
    ): TurnAdmissionResult =
        admission.start(
            fixtureAdmissionCommand(
                TurnStartSpec(
                    sessionId = "s",
                    turnId = turnId,
                    firstModelCallId = "model-$turnId",
                    providerSnapshot = "snapshot",
                    userText = null,
                    clientRequestId = requestId,
                    inputFingerprint = fingerprint,
                    regenerateMessageId = answerId,
                ),
                control = control,
                wakeReason = GoalWakeReason.USER_OPEN,
                providerId = "provider",
                modelId = "model",
                expectedSessionModelId = if (poisonFreshExpectations) "changed-model" else "model",
                goal =
                    if (poisonFreshExpectations) {
                        com.hilex.core.agent.turn.TurnGoalIntent
                            .Explicit("missing-goal")
                    } else {
                        com.hilex.core.agent.turn.TurnGoalIntent.None
                    },
            ),
        )

    private fun assertNoProposedTurn(
        storage: HelixStorage,
        turnId: String,
    ) {
        assertNull(storage.turns.find(turnId))
        assertNull(storage.turnRuntimeRecords.find(turnId))
        assertTrue(storage.modelCalls.listByTurn(turnId).isEmpty())
    }

    private fun start(
        storage: HelixStorage,
        id: String,
        text: String?,
        regenerateTarget: String? = null,
    ): TurnRoundCoordinator {
        val engine =
            createRoomTurnEngine(storage, testClock, idGenerator = {
                UUID.randomUUID().toString()
            })
        return (
            engine
                .admit(
                    fixtureAdmissionCommand(
                        TurnStartSpec(
                            sessionId = "s",
                            turnId = id,
                            firstModelCallId = "model-$id",
                            providerSnapshot = "snapshot",
                            userText = text,
                            clientRequestId = "req-$id",
                            inputFingerprint = "fp-$id",
                            regenerateMessageId = regenerateTarget,
                        ),
                        control = control,
                        wakeReason = GoalWakeReason.USER_OPEN,
                        providerId = "provider",
                        modelId = "model",
                    ),
                ).bindFixtureLifecycle(engine) as TurnAdmissionResult.Started
        ).turn.coordinator.also { kotlinx.coroutines.runBlocking { it.beginModelStream() } }
    }

    private val control =
        RunControlConfig(
            mode = AgentMode.CHAT,
            chatToolsEnabled = true,
            budgets = TurnBudgets(maxOutputTokens = 2_000),
            reasoning = ReasoningEffort.LOW,
            goalBudgets = GoalBudgets(maxGoalRounds = 256),
        )

    private val testClock =
        object : Clock {
            override fun now(): Instant = Instant.ofEpochMilli(1000)
        }

    private fun fixture(block: (HelixStorage) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "regenerate-${UUID.randomUUID()}.db"
        val root = File(context.filesDir, name)
        val storage = HelixStorage.open(context, name, File(root, "content"))
        try {
            // `sessions.providerId` is a real FK to `provider_configs`; seed the parent row first.
            storage.providerConfigs.save(
                ProviderConfigSpec(
                    id = "provider",
                    displayName = "Regenerate provider",
                    protocol = ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                    endpoint = "https://regenerate.invalid/v1",
                    model = "model",
                    headersJson = "{}",
                    secretAlias = "regenerate-provider-secret",
                    capabilitySnapshot = "{}",
                ),
            )
            storage.sessions.create("s", "RegenerateSession", "provider", "model", 1)
            block(storage)
        } finally {
            storage.close()
            context.deleteDatabase(name)
            root.deleteRecursively()
        }
    }
}
