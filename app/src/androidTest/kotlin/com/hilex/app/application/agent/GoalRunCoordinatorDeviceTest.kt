package com.hilex.app.application.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.agent.GoalRunSettlement
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.infrastructure.agent.GoalTurnStart
import com.hilex.app.infrastructure.agent.RoomGoalBlockerResolution
import com.hilex.app.infrastructure.agent.TurnRecovery
import com.hilex.app.recovery.GoalDurableUsageLedger
import com.hilex.app.test.FixtureGoalRunCoordinator
import com.hilex.app.test.settleFixtureTerminal
import com.hilex.core.agent.GoalWakeReason
import com.hilex.core.agent.ModelFailureDiagnostics
import com.hilex.core.agent.ModelRecoveryPolicy
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.model.Clock
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.GoalState
import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelFailureDiagnostic
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class GoalRunCoordinatorDeviceTest {
    private val clock =
        object : Clock {
            override fun now(): Instant = Instant.ofEpochMilli(2_000)
        }
    private val budgets = GoalBudgets(maxGoalRounds = 256)
    private val limits = TurnBudgets(maxOutputTokens = 800)

    @Test
    fun explicitContinueStartsExactlyOneBoundRun() =
        withStorage { storage ->
            val coordinator = coordinator(storage)
            val id = coordinator.create("Check output", listOf("Verified output exists"), budgets)
            assertEquals(GoalState.READY.name, storage.goals.resolve(id).state)
            assertTrue(storage.goalRuns.listByGoal(id).isEmpty())
            val started = requireNotNull(coordinator.start(request(id, "turn-1")))
            assertEquals(limits, started.budgets)
            assertEquals(800L, started.budgets.maxOutputTokens)
            assertEquals(started.runId, storage.goalTurnBindings.byTurn("turn-1")?.runId)
            assertNull(coordinator.start(request(id, "turn-2")))
            assertEquals(1, storage.goalRuns.listByGoal(id).size)
            assertThrows(IllegalArgumentException::class.java) { storage.turns.resolve("turn-2") }
        }

    @Test
    fun recoveredGoalUsesRemainingBudgetAndKeepsOldRunClosed() =
        withStorage { storage ->
            val coordinator = coordinator(storage)
            val id = coordinator.create("Check output", listOf("Verified output exists"), budgets)
            val first = requireNotNull(coordinator.start(request(id, "first")))
            GoalDurableUsageLedger(storage).checkpoint(
                id,
                first.runId,
                GoalDurableUsageLedger.Boundary.MODEL,
                GoalDurableUsageLedger.Delta(modelCalls = 1, tokens = 30, durationMillis = 100),
                2_100,
            )
            TurnRecovery(storage, clock).recover()
            val old = storage.goalRuns.resolve(first.runId)
            val second = requireNotNull(coordinator.start(request(id, "second")))
            assertEquals(limits, second.budgets)
            assertEquals(30L, storage.goals.resolve(id).totalTokens)
            assertEquals(old, storage.goalRuns.resolve(first.runId))
            assertNotNull(old.endedAt)
            assertEquals(2, storage.goals.resolve(id).runCount)
        }

    @Test
    fun budgetExtensionPersistsAndDoesNotImplicitlyStart() =
        withStorage { storage ->
            val coordinator = coordinator(storage)
            val id = coordinator.create("Check output", listOf("Verified output exists"), budgets)
            val started = requireNotNull(coordinator.start(request(id, "first")))
            assertFalse(coordinator.updateBudgets(id, budgets.copy(maxGoalRounds = 512)))
            TurnRecovery(storage, clock).recover()
            assertTrue(coordinator.updateBudgets(id, budgets.copy(maxGoalRounds = 512)))
            val persisted = storage.goals.resolve(id)
            assertEquals(512, persisted.budgets.maxGoalRounds)
            assertEquals(GoalState.PAUSED.name, persisted.state)
            assertEquals(1, storage.goalRuns.listByGoal(id).size)
            assertNotNull(storage.goalRuns.resolve(started.runId).endedAt)
            val freshCoordinator = coordinator(storage)
            assertEquals(limits, requireNotNull(freshCoordinator.start(request(id, "second"))).budgets)
        }

    @Test
    fun reminderCheckpointPersistsWithoutStartingAnotherRun() =
        withStorage { storage ->
            val coordinator = coordinator(storage)
            val id = coordinator.create("Check output", listOf("Verified output exists"), budgets)
            val checkpoint =
                com.hilex.core.agent
                    .Checkpoint(99_000L)
            assertFalse(coordinator.setCheckpoint(id, checkpoint))
            val started = requireNotNull(coordinator.start(request(id, "first")))
            assertTrue(coordinator.setCheckpoint(id, checkpoint))
            TurnRecovery(storage, clock).recover()
            val paused = storage.goals.resolve(id)
            val closed = storage.goalRuns.resolve(started.runId)
            assertEquals(99_000L, paused.nextCheckpoint)
            assertTrue(coordinator(storage).setCheckpoint(id, null))
            assertEquals(paused.copy(nextCheckpoint = null), storage.goals.resolve(id))
            assertEquals(listOf(closed), storage.goalRuns.listByGoal(id))
            assertTrue(coordinator.setCheckpoint(id, checkpoint))
            assertEquals(paused, storage.goals.resolve(id))
        }

    @Test
    fun reminderReconciliationUsesDurableStateAndCancelsTerminalGoals() =
        withStorage { storage ->
            val coordinator = coordinator(storage)
            val id = coordinator.create("Check output", listOf("Verified output exists"), budgets)
            val queue = mutableMapOf<String, Long>()
            val cancelled = mutableListOf<String>()
            val enqueuer =
                object : com.hilex.app.goal.ReminderEnqueuer {
                    override fun enqueueOrReplace(
                        workName: String,
                        delayMillis: Long,
                        goalId: String,
                        objective: String,
                        checkpointEpochMillis: Long,
                    ) {
                        queue[workName] = delayMillis
                    }

                    override fun cancel(workName: String) {
                        queue.remove(workName)
                    }
                }
            val scheduler =
                com.hilex.app.goal
                    .GoalReminderScheduler(enqueuer) { cancelled.add(it) }
            val reconciler =
                com.hilex.app.goal
                    .GoalReminderReconciler(storage, scheduler, clock)
            val started = requireNotNull(coordinator.start(request(id, "first")))
            coordinator.setCheckpoint(
                id,
                com.hilex.core.agent
                    .Checkpoint(99_000L),
            )
            reconciler.reconcileAll()
            assertEquals(listOf(97_000L), queue.values.toList())
            TurnRecovery(storage, clock).recover()
            val paused = storage.goals.resolve(id)
            reconciler.reconcileAll()
            assertEquals(paused, storage.goals.resolve(id))
            assertEquals(1, queue.size)
            assertEquals(1, storage.goalRuns.listByGoal(id).size)
            assertNotNull(storage.goalRuns.resolve(started.runId).endedAt)
            coordinator.setCheckpoint(id, null)
            reconciler.reconcile(id)
            assertTrue(queue.isEmpty())
            assertEquals(id, cancelled.last())
            coordinator.setCheckpoint(
                id,
                com.hilex.core.agent
                    .Checkpoint(99_000L),
            )
            val next = requireNotNull(coordinator.start(request(id, "second")))
            next.coordinator.settleFixtureTerminal(ModelStreamTerminal(com.hilex.core.model.TurnState.CANCELLED, null))
            reconciler.reconcileAll()
            assertTrue(queue.isEmpty())
            assertEquals(GoalState.CANCELLED.name, storage.goals.resolve(id).state)
            assertFalse(
                coordinator.setCheckpoint(
                    id,
                    com.hilex.core.agent
                        .Checkpoint(100_000L),
                ),
            )
        }

    @Test
    fun invalidTurnRollsBackRunAndObjectiveOnlyCreationSucceeds() =
        withStorage { storage ->
            val coordinator = coordinator(storage)
            val objectiveOnly = coordinator.create("Explain clearly", emptyList(), budgets)
            assertTrue(
                storage.goals
                    .resolve(objectiveOnly)
                    .criteria
                    .isEmpty(),
            )
            val id = coordinator.create("Check output", listOf("Verified output exists"), budgets)
            val before = storage.goals.resolve(id)
            assertThrows(android.database.sqlite.SQLiteConstraintException::class.java) {
                coordinator.start(request(id, "bad").let { it.copy(turn = it.turn.copy(sessionId = "absent")) })
            }
            assertEquals(before, storage.goals.resolve(id))
            assertTrue(storage.goalRuns.listByGoal(id).isEmpty())
        }

    @Test
    fun normalTurnParksGoalAndContinueKeepsThePreviousOutcome() =
        withStorage { storage ->
            val coordinator = coordinator(storage)
            val id = coordinator.create("Check output", listOf("Verified output exists"), budgets)
            val first = requireNotNull(coordinator.start(request(id, "first")))
            kotlinx.coroutines.runBlocking { first.coordinator.beginModelStream() }
            first.coordinator.settleFixtureTerminal(ModelStreamTerminal(com.hilex.core.model.TurnState.COMPLETED, null))
            assertEquals(GoalState.PAUSED.name, storage.goals.resolve(id).state)
            val closed = storage.goalRuns.resolve(first.runId)
            assertEquals("RUN_FINISHED", closed.outcome)
            GoalRunSettlement(storage, clock).settle("first")
            assertEquals(closed, storage.goalRuns.resolve(first.runId))
            assertNotNull(coordinator.start(request(id, "second")))
            assertEquals(closed, storage.goalRuns.resolve(first.runId))
        }

    @Test
    fun cancelledAndFailedTurnsCloseGoalsAndCannotContinue() {
        for (state in listOf(com.hilex.core.model.TurnState.CANCELLED, com.hilex.core.model.TurnState.FAILED)) {
            withStorage { storage ->
                val coordinator = coordinator(storage)
                val id = coordinator.create("Check output", listOf("Verified output exists"), budgets)
                val started = requireNotNull(coordinator.start(request(id, "first")))
                started.coordinator.settleFixtureTerminal(ModelStreamTerminal(state, "INTERNAL"))
                assertEquals(state.name, storage.goals.resolve(id).state)
                assertEquals(state.name, storage.goalRuns.resolve(started.runId).outcome)
                assertNull(coordinator.start(request(id, "second")))
            }
        }
    }

    @Test
    fun uncertainSideEffectRequiresInputInsteadOfClaimingGoalCompletion() =
        withStorage { storage ->
            val coordinator = coordinator(storage)
            val id = coordinator.create("Check output", listOf("Verified output exists"), budgets)
            val started = requireNotNull(coordinator.start(request(id, "first")))
            storage.toolCalls.append("uncertain", "first", "uncertain", "files.write", "1", "{}", "NEEDS_REVIEW")
            kotlinx.coroutines.runBlocking { started.coordinator.beginModelStream() }
            started.coordinator.settleFixtureTerminal(
                ModelStreamTerminal(com.hilex.core.model.TurnState.COMPLETED, null),
            )
            assertEquals(GoalState.BLOCKED.name, storage.goals.resolve(id).state)
            assertEquals("BLOCKED(NEEDS_REVIEW)", storage.goalRuns.resolve(started.runId).outcome)
            assertEquals("NEEDS_REVIEW", storage.toolCalls.resolve("uncertain").state)
            assertNull(coordinator.start(request(id, "blocked-continue")))
        }

    @Test
    fun staleRunSnapshotsCannotDecreaseDurableUsage() =
        withStorage { storage ->
            val coordinator = coordinator(storage)
            val id = coordinator.create("Check output", listOf("Verified output exists"), budgets)
            val started = requireNotNull(coordinator.start(request(id, "first")))
            val stale = storage.goalRuns.resolve(started.runId)
            val latest = storage.goalRuns.checkpointUsage(stale, 2, 3, 40, 500)
            val decreasing =
                listOf(
                    GoalDurableUsageLedger.Delta(1, 3, 40, 500),
                    GoalDurableUsageLedger.Delta(2, 2, 40, 500),
                    GoalDurableUsageLedger.Delta(2, 3, 39, 500),
                    GoalDurableUsageLedger.Delta(2, 3, 40, 499),
                )
            for (usage in decreasing) {
                assertThrows(IllegalArgumentException::class.java) {
                    storage.goalRuns.checkpointUsage(
                        stale,
                        usage.modelCalls,
                        usage.toolCalls,
                        usage.tokens,
                        usage.durationMillis,
                    )
                }
                assertEquals(latest, storage.goalRuns.resolve(started.runId))
                assertThrows(IllegalArgumentException::class.java) {
                    storage.goalRuns.finish(
                        stale,
                        "RUN_FINISHED",
                        3_000,
                        usage.durationMillis,
                        usage.modelCalls,
                        usage.toolCalls,
                        usage.tokens,
                    )
                }
                assertEquals(latest, storage.goalRuns.resolve(started.runId))
            }
            storage.goalRuns.finish(stale, "RUN_FINISHED", 3_000, 500, 2, 3, 40)
            val closed = storage.goalRuns.resolve(started.runId)
            assertEquals(40L, closed.tokens)
            assertNotNull(closed.endedAt)
            assertThrows(IllegalArgumentException::class.java) {
                storage.goalRuns.checkpointUsage(stale, 3, 4, 50, 600)
            }
            assertEquals(closed, storage.goalRuns.resolve(started.runId))
        }

    @Test
    fun exhaustedInferenceBlocksGoalUntilExplicitResolutionAndNewRun() {
        for (code in listOf(ModelErrorCode.PROTOCOL, ModelErrorCode.TIMEOUT)) {
            withStorage { storage ->
                val coordinator = coordinator(storage)
                val id = coordinator.create("Check output", emptyList(), budgets)
                val first = requireNotNull(coordinator.start(request(id, "first")))
                val round = first.coordinator
                val reason =
                    if (code ==
                        ModelErrorCode.TIMEOUT
                    ) {
                        ModelFailureDiagnostic.Reason.TIMEOUT
                    } else {
                        ModelFailureDiagnostic.Reason.MISSING_TERMINAL
                    }
                val failure =
                    ModelEvent.Error(
                        code,
                        true,
                        ModelFailureDiagnostic(ModelFailureDiagnostic.Stage.STREAM, reason),
                    )
                runBlocking {
                    repeat(ModelRecoveryPolicy.MAX_RETRIES + 1) { retries ->
                        val stream = round.beginModelStream()
                        stream.apply(failure)
                        val recovery = ModelRecoveryPolicy.decide(true, retries, stream)
                        round.recordDiagnostic(
                            ModelFailureDiagnostics.TYPE,
                            ModelFailureDiagnostics.record(code.name, stream, recovery),
                        )
                        if (recovery.delayMillis != null) round.retryModelStream("retry-$retries")
                    }
                }
                round.settleFixtureTerminal(ModelStreamTerminal(TurnState.FAILED, code.name))
                assertEquals(code.name, storage.turns.resolve("first").errorCode)
                assertEquals(TurnState.FAILED.name, storage.turns.resolve("first").state)
                val calls = storage.modelCalls.listByTurn("first")
                assertEquals(ModelRecoveryPolicy.MAX_RETRIES + 1, calls.size)
                assertTrue(calls.all { it.state == "FAILED" })
                assertTrue(requireNotNull(calls.last().failureFacts).contains("RETRY_LIMIT_REACHED"))
                assertEquals(GoalState.BLOCKED.name, storage.goals.resolve(id).state)
                val closed = storage.goalRuns.resolve(first.runId)
                assertEquals("FAILED(${code.name})", closed.outcome)
                assertNotNull(closed.endedAt)
                GoalRunSettlement(storage, clock).settle("first")
                assertNull(coordinator.start(request(id, "blocked")))
                assertTrue(RoomGoalBlockerResolution(storage).resolve(id, "session", contextFits = true))
                assertEquals(listOf(closed), storage.goalRuns.listByGoal(id))
                assertNotNull(coordinator.start(request(id, "second")))
                assertEquals(2, storage.goalRuns.listByGoal(id).size)
            }
        }
    }

    @Test
    fun protocolFailureWithoutExhaustionKeepsOriginalGoalFailure() =
        withStorage { storage ->
            val coordinator = coordinator(storage)
            val id = coordinator.create("Check output", emptyList(), budgets)
            val first = requireNotNull(coordinator.start(request(id, "first")))
            runBlocking {
                val stream = first.coordinator.beginModelStream()
                stream.apply(ModelEvent.Error(ModelErrorCode.PROTOCOL, false))
                val decision = ModelRecoveryPolicy.decide(true, 0, stream)
                first.coordinator.recordDiagnostic(
                    ModelFailureDiagnostics.TYPE,
                    ModelFailureDiagnostics.record("PROTOCOL", stream, decision),
                )
            }
            first.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.FAILED, "PROTOCOL"))
            assertEquals(GoalState.FAILED.name, storage.goals.resolve(id).state)
            assertEquals("FAILED", storage.goalRuns.resolve(first.runId).outcome)
        }

    private fun request(
        goalId: String,
        turnId: String,
    ) = GoalTurnStart(
        goalId,
        GoalWakeReason.USER_OPEN,
        TurnStartSpec("session", turnId, "model-$turnId", "snapshot", "run"),
        limits,
    )

    private fun coordinator(storage: HelixStorage) =
        FixtureGoalRunCoordinator(storage, clock) {
            UUID.randomUUID().toString()
        }

    private fun withStorage(block: (HelixStorage) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "goal-run-${UUID.randomUUID()}.db"
        val content = File(context.cacheDir, "goal-run-${UUID.randomUUID()}")
        val storage = HelixStorage.open(context, name, content)
        try {
            storage.sessions.create("session", "Goal", null, null, 1_000)
            block(storage)
        } finally {
            storage.close()
            context.deleteDatabase(name)
            content.deleteRecursively()
        }
    }
}
