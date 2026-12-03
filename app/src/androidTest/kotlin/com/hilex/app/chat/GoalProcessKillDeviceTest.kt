package com.hilex.app.chat

import android.content.Context
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.core.agent.GoalWakeReason
import com.helix.core.model.Clock
import com.helix.core.model.GoalBudgets
import com.helix.core.model.TurnBudgets
import com.helix.core.storage.HelixStorage
import com.hilex.app.agent.GoalTimeBudget
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.application.agent.GoalContinuationDriver
import com.hilex.app.infrastructure.agent.GoalTurnStart
import com.hilex.app.infrastructure.agent.RoomGoalBlockerResolution
import com.hilex.app.infrastructure.agent.RoomGoalContinuationFacts
import com.hilex.app.infrastructure.agent.RoomGoalRoundAllowance
import com.hilex.app.infrastructure.agent.RoomGoalRunCommands
import com.hilex.app.infrastructure.agent.TurnRecovery
import com.hilex.app.recovery.GoalUsageReservations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID

/** Host-driven SIGKILL phases; the default phase runs the same assertions as an in-process control. */
@RunWith(AndroidJUnit4::class)
class GoalProcessKillDeviceTest {
    @Test
    fun repeatedProcessDeathPreservesUsageAndAutomaticRoundsWithoutReplaying() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val phase = InstrumentationRegistry.getArguments().getString("goal.kill.phase") ?: "control"
        require(phase in setOf("control", "prepare", "recover-prepare", "recover-final"))
        val content = File(context.cacheDir, "goal-process-kill")
        val marker = File(content, "goal-id.txt")
        if (phase == "control" || phase == "prepare") {
            context.deleteDatabase(DATABASE)
            content.deleteRecursively()
            content.mkdirs()
        }
        val storage = HelixStorage.open(context, DATABASE, content)
        try {
            when (phase) {
                "prepare" -> {
                    marker.writeText(prepareFirst(storage))
                    awaitHostKill()
                }

                "recover-prepare" -> {
                    val goalId = marker.readText()
                    recoverAndCheck(storage, goalId, 1, 1)
                    reserveRun(storage, goalId, "second")
                    awaitHostKill()
                }

                "recover-final" -> {
                    recoverAndCheck(storage, marker.readText(), 2, 999_999_999)
                }

                else -> {
                    val goalId = prepareFirst(storage)
                    recoverAndCheck(storage, goalId, 1, 1)
                    reserveRun(storage, goalId, "second")
                    recoverAndCheck(storage, goalId, 2, 999_999_999)
                }
            }
        } finally {
            storage.close()
        }
        if (phase == "control" || phase == "recover-final") {
            context.deleteDatabase(DATABASE)
            content.deleteRecursively()
        }
    }

    private fun prepareFirst(storage: HelixStorage): String {
        storage.sessions.create("session", "Kill boundary fixture", null, null, 1_000)
        val goalId =
            coordinator(storage).create(
                "Bound interrupted execution",
                listOf("Verified result"),
                GoalBudgets(maxGoalRounds = 2),
            )
        reserveRun(storage, goalId, "first")
        return goalId
    }

    private fun reserveRun(
        storage: HelixStorage,
        goalId: String,
        turnId: String,
    ) {
        val started = requireNotNull(coordinator(storage).start(request(goalId, turnId)))
        if (storage.goalControls.find(goalId) == null) {
            storage.goalControls.insert(
                com.helix.core.storage.entity
                    .GoalControlEntity(goalId, "session", 0, null, null),
            )
        }
        val revision = requireNotNull(storage.goalControls.find(goalId)).revision
        assertEquals(
            1,
            storage.goalControls.stage(
                goalId,
                revision,
                turnId,
                """{"goal_id":"$goalId","revision":$revision,"action":"edit",
                    "objective":"Must not survive interruption"}""",
            ),
        )
        assertTrue(GoalTimeBudget(storage, clock(2_000), started.runId).start())
        assertTrue(
            GoalUsageReservations(storage).reserve(
                GoalUsageReservations.Request(
                    "model-$turnId",
                    started.runId,
                    GoalUsageReservations.Kind.MODEL,
                    tokens = 100,
                ),
            ),
        )
        assertEquals(2, storage.goalUsageReservations.pendingForRun(started.runId).size)
    }

    private fun recoverAndCheck(
        storage: HelixStorage,
        goalId: String,
        runs: Int,
        wallTime: Long,
    ) {
        val report = TurnRecovery(storage, clock(wallTime)).recover()
        assertEquals(1, report.closedRuns.size)
        val goal = storage.goals.resolve(goalId)
        assertEquals("PAUSED", goal.state)
        assertEquals(runs, RoomGoalRoundAllowance(storage).used(goalId))
        assertNull(storage.goalControls.find(goalId)?.pendingJson)
        assertEquals("Bound interrupted execution", goal.objective)
        assertTrue(!GoalContinuationDriver(RoomGoalContinuationFacts(storage)).isArmed("session", goalId))
        assertEquals(runs * 5_000L, goal.runTimeMillis)
        assertEquals(runs * 100L, goal.totalTokens)
        assertEquals(runs, goal.modelCalls)
        assertEquals(0L, goal.currentWakeMillis)
        assertEquals(runs, storage.turns.listBySession("session").size)
        storage.goalRuns.listByGoal(goalId).forEach {
            assertNotNull(it.endedAt)
            assertTrue(storage.goalUsageReservations.pendingForRun(it.id).isEmpty())
        }
        assertTrue(TurnRecovery(storage, clock(wallTime)).recover().closedRuns.isEmpty())
        assertEquals(goal, storage.goals.resolve(goalId))
        if (runs == 2) verifyExhaustedAllowance(storage, goalId, wallTime)
    }

    private fun verifyExhaustedAllowance(
        storage: HelixStorage,
        goalId: String,
        wallTime: Long,
    ) {
        val goal = storage.goals.resolve(goalId)
        repeat(2) { assertNull(coordinator(storage).start(request(goalId, "third"))) }
        val blocked = storage.goals.resolve(goalId)
        assertEquals("BLOCKED(round-limit)", blocked.finishReason)
        assertEquals(goal.totalTokens, blocked.totalTokens)
        assertEquals(goal.runTimeMillis, blocked.runTimeMillis)
        assertEquals(2, storage.turns.listBySession("session").size)
        assertEquals(2, storage.goalRuns.listByGoal(goalId).size)
        assertEquals(2, RoomGoalRoundAllowance(storage).used(goalId))
        val resolution = RoomGoalBlockerResolution(storage, clock(wallTime)) { UUID.randomUUID().toString() }
        assertFalse(resolution.resolve(goalId, "session", true))
        assertTrue(coordinator(storage).updateBudgets(goalId, GoalBudgets(maxGoalRounds = 3)))
        assertTrue(resolution.resolve(goalId, "session", true))
        assertNotNull(coordinator(storage).start(request(goalId, "third")))
        assertEquals(3, storage.turns.listBySession("session").size)
        assertEquals(3, RoomGoalRoundAllowance(storage).used(goalId))
    }

    private fun awaitHostKill() {
        InstrumentationRegistry.getInstrumentation().sendStatus(
            2,
            Bundle().apply { putString("stream", "GOAL_KILL_READY pid=${android.os.Process.myPid()}\n") },
        )
        Thread.sleep(30_000)
        error("Host did not kill the prepared process")
    }

    private fun coordinator(storage: HelixStorage) =
        RoomGoalRunCommands(storage, clock(2_000)) {
            UUID.randomUUID().toString()
        }

    private fun request(
        goalId: String,
        turnId: String,
    ) = GoalTurnStart(
        goalId,
        GoalWakeReason.FOREGROUND_CONTINUATION,
        TurnStartSpec("session", turnId, "message-$turnId", "snapshot", "run"),
        TurnBudgets(maxOutputTokens = 800),
    )

    private fun clock(millis: Long) =
        object : Clock {
            override fun now(): Instant = Instant.ofEpochMilli(millis)
        }

    companion object {
        private const val DATABASE = "goal-process-kill.db"
    }
}
