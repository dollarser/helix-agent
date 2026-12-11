package com.hilex.app.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.infrastructure.agent.GoalTurnStart
import com.hilex.app.infrastructure.agent.RoomGoalBlockerResolution
import com.hilex.app.infrastructure.agent.TurnRecovery
import com.hilex.app.test.FixtureGoalRunCoordinator
import com.hilex.app.test.ForegroundDeviceTestHost
import com.hilex.app.test.settleFixtureTerminal
import com.hilex.app.test.startFixtureTurn
import com.hilex.core.agent.GoalWakeReason
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.agent.turn.TurnRoundCoordinator
import com.hilex.core.model.Clock
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

class BackgroundTaskStorageDeviceTest : ForegroundDeviceTestHost() {
    private val clock =
        object : Clock {
            override fun now(): Instant = Instant.ofEpochMilli(2000)
        }

    @Test fun collectionIsTerminalOnlyIdempotentAndSurvivesReopen() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "task-results-${UUID.randomUUID()}.db"
        try {
            HelixStorage.open(context, name, java.io.File(context.cacheDir, name)).withClose { storage ->
                storage.sessions.create("s", "Fixture", null, null, 1000)
                val turn =
                    startFixtureTurn(
                        storage,
                        clock,
                        ::id,
                        TurnStartSpec("s", "t", "m", "snapshot", "input"),
                    )
                assertFalse(storage.turns.collectResult("t", 2001))
                turn.settleFixtureTerminal(ModelStreamTerminal(TurnState.CANCELLED, null))
                assertTrue(storage.turns.collectResult("t", 2001))
                assertFalse(storage.turns.collectResult("t", 2002))
            }
            HelixStorage.open(context, name, java.io.File(context.cacheDir, name)).withClose { storage ->
                assertEquals(2001L, storage.turns.resolve("t").resultCollectedAt)
                assertTrue(BackgroundTaskQuery(storage).read().single().collected)
                assertEquals("CANCELLED", storage.turns.resolve("t").state)
                assertEquals(1, storage.modelCalls.listByTurn("t").size)
            }
        } finally {
            context.deleteDatabase(name)
            java.io.File(context.cacheDir, name).deleteRecursively()
        }
    }

    @Test fun userPauseKeepsGoalResumableAndNeverReplaysTheCancelledTurn() =
        fixture { storage, coordinator, goal ->
            val first = requireNotNull(coordinator.start(request(goal, "first")))
            assertTrue(storage.turns.requestPause("first", 2001))
            first.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.CANCELLED, null))
            assertEquals("PAUSED", storage.goals.resolve(goal).state)
            assertEquals("USER_PAUSED", storage.goalRuns.resolve(first.runId).outcome)
            assertFalse(storage.turns.requestPause("first", 2002))
            assertNotNull(coordinator.start(request(goal, "second")))
            assertEquals("CANCELLED", storage.turns.resolve("first").state)
            assertEquals(2, storage.goalRuns.listByGoal(goal).size)
        }

    @Test fun missingBindingsNeverBlockOrdinaryProgress() =
        fixture { storage, coordinator, goal ->
            val first = requireNotNull(coordinator.start(request(goal, "first")))
            kotlinx.coroutines.runBlocking { first.coordinator.beginModelStream() }
            first.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            assertEquals("PAUSED", storage.goals.resolve(goal).state)
            TurnRecovery(storage, clock).recover()
            assertNotNull(coordinator.start(request(goal, "second")))
        }

    @Test fun contextBlockerCannotBeAcknowledgedWhileCapacityStillFails() =
        fixture { storage, coordinator, goal ->
            val first = requireNotNull(coordinator.start(request(goal, "first")))
            first.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.FAILED, "CONTEXT_WINDOW_LIMIT"))
            val resolution = RoomGoalBlockerResolution(storage)
            assertEquals("BLOCKED", storage.goals.resolve(goal).state)
            assertFalse(resolution.resolve(goal, "other-session", true))
            assertFalse(resolution.resolve(goal, "s", false))
            assertTrue(resolution.resolve(goal, "s", true))
            assertEquals("PAUSED", storage.goals.resolve(goal).state)
            assertEquals(1, storage.goalRuns.listByGoal(goal).size)
        }

    @Test fun processRecoveryKeepsUnknownEffectsBlockedEvenAfterPauseRequest() =
        fixture { storage, coordinator, goal ->
            requireNotNull(coordinator.start(request(goal, "first")))
            storage.toolCalls.append("unknown", "first", "unknown", "files.write", "1", "{}", "NEEDS_REVIEW")
            assertTrue(storage.turns.requestPause("first", 2001))
            TurnRecovery(storage, clock).recover()
            assertEquals("BLOCKED", storage.goals.resolve(goal).state)
            assertFalse(RoomGoalBlockerResolution(storage).resolve(goal, "s", true))
            assertNull(coordinator.start(request(goal, "second")))
            assertEquals("NEEDS_REVIEW", storage.toolCalls.resolve("unknown").state)
        }

    @Test fun recoveryChargesReservedUsageOnceWithoutBlockingFreshRounds() =
        fixture { storage, coordinator, goal ->
            val first = requireNotNull(coordinator.start(request(goal, "first")))
            val journal =
                com.hilex.app.recovery
                    .GoalUsageReservations(storage)
            assertTrue(
                journal.reserve(
                    com.hilex.app.recovery.GoalUsageReservations.Request(
                        "reservation",
                        first.runId,
                        com.hilex.app.recovery.GoalUsageReservations.Kind.MODEL,
                        10000,
                        0,
                    ),
                ),
            )
            TurnRecovery(storage, clock).recover()
            assertEquals("PAUSED", storage.goals.resolve(goal).state)
            assertEquals(10000L, storage.goals.resolve(goal).totalTokens)
            assertFalse(RoomGoalBlockerResolution(storage).resolve(goal, "s", true))
            TurnRecovery(storage, clock).recover()
            assertEquals(10000L, storage.goals.resolve(goal).totalTokens)
            val second = requireNotNull(coordinator.start(request(goal, "second")))
            assertEquals(2, storage.goalRuns.listByGoal(goal).size)
            assertEquals("INTERRUPTED", storage.turns.resolve("first").state)
            assertEquals("RUNNING", storage.goals.resolve(goal).state)
            second.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.CANCELLED, null))
            assertEquals(10000L, storage.goals.resolve(goal).totalTokens)
        }

    @Test fun uncollectedResultsRemainVisibleBeyondRecentHistoryLimit() =
        fixture { storage, _, _ ->
            repeat(205) { index ->
                val turn =
                    startFixtureTurn(
                        storage,
                        clock,
                        ::id,
                        TurnStartSpec("s", "t-$index", "m-$index", "snapshot", "input"),
                    )
                turn.settleFixtureTerminal(ModelStreamTerminal(TurnState.CANCELLED, null))
            }
            assertEquals(205, BackgroundTaskQuery(storage).read().size)
            assertTrue(BackgroundTaskQuery(storage).read().any { it.id == "t-0" && it.canCollect })
        }

    @Test fun foregroundLossChecksOnlyOriginalTransportsThatStillNeedTheService() =
        fixture { storage, _, _ ->
            val query = BackgroundTaskQuery(storage)

            fun startTransport(id: String) {
                storage.sessions.create(id, id, null, null, 1000)
                val turn = storage.turns.start(id, id, 1001)
                storage.turns.updateState(turn, TurnState.BUILDING_CONTEXT, 0, null, null)
            }
            startTransport("waiting")
            startTransport("active")
            val original = query.read().filter { it.usesDataSync }.map { it.id }
            storage.toolCalls.append("approval", "waiting", "approval", "fixture", "1", "{}", "AWAITING_APPROVAL")
            startTransport("newer")
            val remaining = query.read(original).filter { it.usesDataSync }.map { it.id }
            assertEquals(listOf("active"), remaining)
            assertEquals("AWAITING_APPROVAL", storage.toolCalls.resolve("approval").state)
        }

    @Test fun taskMetadataBatchesPreserveApprovalGoalAndCollectionAcrossSessions() =
        fixture { storage, coordinator, goal ->
            storage.sessions.create("other", "Other", null, null, 1001)
            repeat(505) { index ->
                val turn = storage.turns.start("metadata-$index", if (index % 2 == 0) "s" else "other", index.toLong())
                storage.turns.updateState(turn, TurnState.INTERRUPTED, 0, 2000, null)
                if (index == 504) storage.turns.collectResult(turn.id, 2001)
                storage.toolCalls.append(
                    "call-$index",
                    turn.id,
                    "call-$index",
                    "fixture.read",
                    "1",
                    """{"payload":"${"x".repeat(2048)}"}""",
                    if (index % 5 == 0) "AWAITING_APPROVAL" else "COMPLETED",
                )
            }
            val goalTurn = requireNotNull(coordinator.start(request(goal, "goal-metadata")))
            goalTurn.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.CANCELLED, null))
            val rows = BackgroundTaskQuery(storage).read()
            assertEquals(506, rows.size)
            rows.filter { it.id.startsWith("metadata-") }.forEach { row ->
                val index = row.id.removePrefix("metadata-").toInt()
                assertEquals(index % 5 == 0, row.awaitingApproval)
                assertEquals(index == 504, row.collected)
                assertEquals(if (index % 2 == 0) "Fixture" else "Other", row.title)
                assertNull(row.goalId)
            }
            assertEquals(goal, rows.single { it.id == "goal-metadata" }.goalId)
            val binding = requireNotNull(storage.goalTurnBindings.byTurn("goal-metadata"))
            assertEquals(
                storage.goalRuns.resolve(binding.runId).outcome,
                rows.single { it.id == "goal-metadata" }.outcome,
            )
        }

    @Test fun taskAndGoalSnapshotsStayConsistentDuringGoalDeletion() =
        fixture { storage, coordinator, _ ->
            val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
            val start = java.util.concurrent.CountDownLatch(1)
            val reader =
                Thread {
                    try {
                        start.await()
                        repeat(100) {
                            BackgroundTaskQuery(storage).read()
                            GoalSummaryQuery(storage).forSession("s")
                        }
                    } catch (error: Throwable) {
                        errors.add(error)
                    }
                }
            reader.start()
            start.countDown()
            repeat(30) { index ->
                val goal = coordinator.create("Goal $index", emptyList(), GoalBudgets(maxGoalRounds = 256))
                val turn = requireNotNull(coordinator.start(request(goal, "race-$index")))
                turn.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.CANCELLED, null))
                storage.withTransaction { storage.goals.delete(goal) }
            }
            reader.join(10000)
            assertFalse("Snapshot reader did not finish", reader.isAlive)
            assertTrue(errors.joinToString(), errors.isEmpty())
        }

    private fun request(
        goal: String,
        turn: String,
    ) = GoalTurnStart(
        goal,
        GoalWakeReason.USER_OPEN,
        TurnStartSpec("s", turn, "m-$turn", "snapshot", "input"),
        TurnBudgets(maxOutputTokens = 800),
    )

    private fun fixture(block: (HelixStorage, FixtureGoalRunCoordinator, String) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "goal-blocker-${id()}.db"
        try {
            HelixStorage.open(context, name, java.io.File(context.cacheDir, name)).withClose { storage ->
                storage.sessions.create("s", "Fixture", null, null, 1000)
                val coordinator = FixtureGoalRunCoordinator(storage, clock, ::id)
                val goal = coordinator.create("Fixture", listOf("Evidence"), GoalBudgets(maxGoalRounds = 256))
                block(storage, coordinator, goal)
            }
        } finally {
            context.deleteDatabase(name)
            java.io.File(context.cacheDir, name).deleteRecursively()
        }
    }

    private fun HelixStorage.withClose(block: (HelixStorage) -> Unit) {
        try {
            block(this)
        } finally {
            close()
        }
    }

    private fun id(): String = UUID.randomUUID().toString()
}
