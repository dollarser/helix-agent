package com.hilex.app.infrastructure.conversation

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.infrastructure.agent.RoomGoalRunCommands
import com.hilex.app.plan.PlanReviewService
import com.hilex.app.plan.StoragePlanReviewPort
import com.hilex.core.model.Clock
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.PlanArtifact
import com.hilex.core.model.PlanExecutionBinding
import com.hilex.core.model.PlanId
import com.hilex.core.model.PlanStep
import com.hilex.core.storage.HelixStorage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Isolated Room fixtures only. No application container, provider account or production files. */
class ConversationGoalPlanBoundaryDeviceTest {
    @Test fun outerFailureRollsBackAllReviewDecisions() =
        Fixture().use { fixture ->
            val plan = fixture.plan()
            val service = PlanReviewService(StoragePlanReviewPort(fixture.storage, fixture.clock, fixture::id))
            val decisions =
                listOf<() -> Unit>(
                    { service.approve(plan.id.value) },
                    { service.revise(plan.id.value) },
                    { service.cancel(plan.id.value) },
                )
            decisions.forEach { decide ->
                assertThrows(IllegalStateException::class.java) {
                    fixture.storage.withTransaction {
                        decide()
                        error("outer transaction failed")
                    }
                }
                val row = fixture.storage.plans.resolveEntity(plan.id.value)
                assertEquals("READY", row.state)
                assertNull(row.approvedSnapshot)
            }
        }

    @Test fun outerFailureAfterNestedGoalCreationLeavesOnlyTheApprovedPlan() =
        Fixture().use { fixture ->
            val plan = fixture.plan()
            val service = PlanReviewService(StoragePlanReviewPort(fixture.storage, fixture.clock, fixture::id))
            val binding = service.approve(plan.id.value)
            assertThrows(IllegalStateException::class.java) {
                fixture.storage.withTransaction {
                    service.execute(binding, GoalBudgets(5))
                    error("outer transaction failed")
                }
            }
            val row = fixture.storage.plans.resolveEntity(plan.id.value)
            assertEquals("APPROVED", row.state)
            assertNull(row.evidenceRef)
            assertEquals(0, fixture.storage.goals.countByPlan(plan.id.value))
        }

    @Test fun adapterRejectsStaleExecutionBindingsWithoutCreatingGoals() =
        Fixture().use { fixture ->
            val plan = fixture.plan()
            val port = StoragePlanReviewPort(fixture.storage, fixture.clock, fixture::id)
            PlanReviewService(port).approve(plan.id.value)
            val stale = PlanExecutionBinding(plan.id, plan.version, plan.withNextVersion().sha256())
            assertThrows(IllegalArgumentException::class.java) { port.beginExecution(stale, GoalBudgets(5)) }
            assertEquals(
                "APPROVED",
                fixture.storage.plans
                    .resolveEntity(plan.id.value)
                    .state,
            )
            assertEquals(0, fixture.storage.goals.countByPlan(plan.id.value))
        }

    @Test fun concurrentApprovedExecutionReturnsOneBoundGoal() =
        Fixture().use { fixture ->
            val plan = fixture.plan()
            val service = PlanReviewService(StoragePlanReviewPort(fixture.storage, fixture.clock, fixture::id))
            val binding = service.approve(plan.id.value)
            val gate = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(2)
            fixture.workersStopped = false
            try {
                val results =
                    (1..2).map {
                        pool.submit(
                            Callable {
                                check(gate.await(10, TimeUnit.SECONDS))
                                service.execute(binding, GoalBudgets(5))
                            },
                        )
                    }
                gate.countDown()
                val ids = results.map { it.get(20, TimeUnit.SECONDS) }
                assertEquals(ids[0], ids[1])
                assertEquals(1, fixture.storage.goals.countByPlan(plan.id.value))
                assertEquals(
                    ids[0],
                    fixture.storage.plans
                        .resolveEntity(plan.id.value)
                        .evidenceRef,
                )
            } finally {
                pool.shutdownNow()
                fixture.workersStopped = pool.awaitTermination(10, TimeUnit.SECONDS)
                check(fixture.workersStopped) { "Fixture workers did not stop; private fixture retained" }
            }
        }

    @Test fun invalidAndStaleObjectiveEditsDoNotClaimAnUnboundGoal() =
        Fixture().use { fixture ->
            runBlocking {
                val goal = fixture.goal()
                val actions = fixture.goals()
                assertFalse(actions.editGoalObjective("session", goal, 0, " "))
                assertNull(fixture.storage.goalControls.find(goal))
                assertFalse(actions.editGoalObjective("session", goal, 7, "changed"))
                assertNull(fixture.storage.goalControls.find(goal))
                assertEquals(
                    "original",
                    fixture.storage.goals
                        .resolve(goal)
                        .objective,
                )
            }
        }

    @Test fun objectiveEditCommitsOwnershipAndRevisionTogether() =
        Fixture().use { fixture ->
            runBlocking {
                val goal = fixture.goal()
                val actions = fixture.goals()
                assertTrue(actions.editGoalObjective("session", goal, 0, "changed"))
                assertEquals(
                    "changed",
                    fixture.storage.goals
                        .resolve(goal)
                        .objective,
                )
                assertEquals(
                    "session",
                    fixture.storage.goalControls
                        .find(goal)
                        ?.sessionId,
                )
                assertEquals(
                    1L,
                    fixture.storage.goalControls
                        .find(goal)
                        ?.revision,
                )
                assertFalse(actions.editGoalObjective("session", goal, 0, "stale"))
                assertFalse(actions.editGoalObjective("other-session", goal, 1, "foreign"))
                assertEquals(
                    "changed",
                    fixture.storage.goals
                        .resolve(goal)
                        .objective,
                )
                assertEquals(
                    1L,
                    fixture.storage.goalControls
                        .find(goal)
                        ?.revision,
                )
            }
        }

    @Test fun objectiveRevisionFailureRollsBackTheEditAndNewOwnership() =
        Fixture().use { fixture ->
            val goal = fixture.goal()
            fixture.rejectControlSettlement()
            val actions = fixture.goals()
            assertThrows(android.database.sqlite.SQLiteConstraintException::class.java) {
                runBlocking { actions.editGoalObjective("session", goal, 0, "changed") }
            }
            assertNull(fixture.storage.goalControls.find(goal))
            assertEquals(
                "original",
                fixture.storage.goals
                    .resolve(goal)
                    .objective,
            )
        }

    private class Fixture : AutoCloseable {
        var workersStopped = true
        private val context = ApplicationProvider.getApplicationContext<Context>()
        private val name = "conversation-goal-plan-${UUID.randomUUID()}"
        private val root = File(context.cacheDir, name)
        val storage = HelixStorage.open(context, name, File(root, "content"))
        val clock =
            object : Clock {
                override fun now(): Instant = Instant.ofEpochMilli(2000)
            }

        init {
            storage.sessions.create("session", "Fixture", null, null, 1000)
            storage.sessions.create("other-session", "Other", null, null, 1000)
        }

        fun id(): String = UUID.randomUUID().toString()

        fun goal(): String = RoomGoalRunCommands(storage, clock, ::id).create("original", emptyList(), GoalBudgets(5))

        fun rejectControlSettlement() {
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                db.execSQL(
                    "CREATE TRIGGER reject_revision BEFORE UPDATE OF revision ON goal_controls " +
                        "BEGIN SELECT RAISE(ABORT, 'fixture revision failure'); END",
                )
            }
        }

        fun goals() = RoomConversationGoals(storage, clock, ::id, { _, _ -> true }, Any(), {})

        fun plan(): PlanArtifact =
            PlanArtifact(
                PlanId(id()),
                "Isolated Plan review",
                emptyList(),
                listOf(PlanStep("Inspect", "Verify invariants")),
                listOf("one bound Goal"),
                emptyList(),
                1,
            ).also { storage.plans.save(it, "READY", null) }

        override fun close() {
            // A failed termination check must not close or delete resources still used by a worker.
            if (!workersStopped) return
            storage.close()
            context.deleteDatabase(name)
            root.deleteRecursively()
        }
    }
}
