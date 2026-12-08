package com.hilex.app.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.application.agent.GoalContinuationDriver
import com.hilex.app.goal.GoalLifecycleService
import com.hilex.app.infrastructure.agent.GoalTurnStart
import com.hilex.app.infrastructure.agent.RoomGoalContinuationFacts
import com.hilex.app.infrastructure.agent.TurnRecovery
import com.hilex.app.test.FixtureGoalRunCoordinator
import com.hilex.app.test.settleFixtureTerminal
import com.hilex.app.test.startFixtureTurn
import com.hilex.core.agent.GoalWakeReason
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.agent.RunControlConfig
import com.hilex.core.agent.turn.TurnRoundCoordinator
import com.hilex.core.model.AgentMode
import com.hilex.core.model.Clock
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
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

@RunWith(AndroidJUnit4::class)
class GoalContinuationDeviceTest {
    private val clock =
        object : Clock {
            override fun now(): Instant = Instant.ofEpochMilli(2_000)
        }
    private val budgets = GoalBudgets(maxGoalRounds = 256)
    private val limits = TurnBudgets(maxOutputTokens = 800)
    private val ids = { UUID.randomUUID().toString() }

    @Test fun localBudgetLimitRetainsGoalIdentityAndRevalidatesTheClaim() =
        fixture { storage ->
            val coordinator = FixtureGoalRunCoordinator(storage, clock, ids)
            val goal = coordinator.create("Finish work", emptyList(), budgets)
            val first =
                requireNotNull(
                    coordinator.start(
                        GoalTurnStart(
                            goal,
                            GoalWakeReason.USER_OPEN,
                            TurnStartSpec("session", "limited", "limited-model", "snapshot", "work"),
                            limits,
                        ),
                    ),
                )
            val driver = GoalContinuationDriver(RoomGoalContinuationFacts(storage))
            val control =
                RunControlConfig(
                    mode = AgentMode.GOAL,
                    chatToolsEnabled = false,
                    budgets = limits,
                    goalBudgets = budgets,
                )
            driver.started("session", goal, "provider", control, "limited", null, "snapshot")
            kotlinx.coroutines.runBlocking { first.coordinator.beginModelStream() }
            first.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.FAILED, "MODEL_CALL_LIMIT"))
            assertNull(driver.next("session", "limited"))
            assertEquals(goal, storage.goalRuns.resolve(first.runId).goalId)
            assertEquals(budgets, storage.goals.resolve(goal).budgets)
            assertFalse(driver.hasActivation("session"))
        }

    @Test fun userSuccessorPreservesGoalPredecessorUntilExplicitStop() =
        fixture { storage ->
            val coordinator = FixtureGoalRunCoordinator(storage, clock, ids)
            val goal = coordinator.create("Finish work", emptyList(), budgets)
            val first =
                requireNotNull(
                    coordinator.start(
                        GoalTurnStart(
                            goal,
                            GoalWakeReason.USER_OPEN,
                            TurnStartSpec("session", "goal-first", "goal-model", "snapshot", "work"),
                            limits,
                        ),
                    ),
                )
            val driver = GoalContinuationDriver(RoomGoalContinuationFacts(storage))
            val control =
                RunControlConfig(
                    mode = AgentMode.GOAL,
                    chatToolsEnabled = false,
                    budgets = limits,
                    goalBudgets = budgets,
                )
            driver.started("session", goal, "provider", control, "goal-first", null, "snapshot")
            kotlinx.coroutines.runBlocking { first.coordinator.beginModelStream() }
            first.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            driver.reserveUserHandoff("session", "goal-first")
            val user = turn(storage, "user-successor")
            driver.finishHandoff("session", "goal-first")
            kotlinx.coroutines.runBlocking { user.beginModelStream() }
            user.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            driver.reserveEligibleHandoff("session", "user-successor")
            assertNull(driver.next("session", "user-successor"))
            assertTrue(driver.hasActivation("session"))
            val resumed = requireNotNull(driver.resumeEligible("session"))
            assertEquals("goal-first", resumed.goalContinuation?.previousTurnId)
            assertEquals(goal, resumed.goalId?.value)
            assertEquals("user-successor", driver.handoffOwner("session"))
            val claim = requireNotNull(resumed.goalContinuation)
            assertTrue(driver.admits("session", goal, claim, "snapshot"))
            driver.finishHandoff("session", "goal-first")
            assertEquals("user-successor", driver.handoffOwner("session"))
            driver.finishHandoff("session", "user-successor")
            assertFalse(driver.hasHandoff)
            assertTrue(driver.hasActivation("session"))
            driver.reserveEligibleHandoff("session", "user-successor")
            driver.disarm("session")
            assertFalse(driver.admits("session", goal, claim, "snapshot"))
            assertNull(driver.resumeEligible("session"))
            assertFalse(driver.hasHandoff)
        }

    @Test fun settledRoundContinuesWithoutActivityAndStopInvalidatesQueuedClaim() =
        fixture { storage ->
            val coordinator = FixtureGoalRunCoordinator(storage, clock, ids)
            val goal = coordinator.create("Finish work", emptyList(), budgets)
            val first =
                requireNotNull(
                    coordinator.start(
                        GoalTurnStart(
                            goal,
                            GoalWakeReason.USER_OPEN,
                            TurnStartSpec("session", "first", "model-first", "snapshot", "work"),
                            limits,
                        ),
                    ),
                )
            val driver = GoalContinuationDriver(RoomGoalContinuationFacts(storage))
            val control =
                RunControlConfig(
                    mode = AgentMode.GOAL,
                    chatToolsEnabled = false,
                    budgets = limits,
                    goalBudgets = budgets,
                )
            driver.started("session", goal, "provider", control, "first", null, "snapshot")
            assertNull(driver.next("session", "first"))
            // Re-arm after testing that an unfinished predecessor cannot grant continuation.
            driver.started("session", goal, "provider", control, "first", null, "snapshot")
            kotlinx.coroutines.runBlocking { first.coordinator.beginModelStream() }
            first.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            val next = requireNotNull(driver.next("session", "first"))
            assertTrue(driver.hasHandoff)
            assertTrue(driver.admits("session", goal, requireNotNull(next.goalContinuation), "snapshot"))
            assertFalse(driver.admits("session", goal, next.goalContinuation!!, "changed endpoint"))
            assertFalse(driver.admits("other-session", goal, next.goalContinuation!!, "snapshot"))
            driver.disarmAll()
            assertFalse(driver.hasHandoff)
            assertFalse(driver.admits("session", goal, next.goalContinuation!!, "snapshot"))
            assertNull(GoalContinuationDriver(RoomGoalContinuationFacts(storage)).next("session", "first"))
        }

    @Test fun creationIsOwnedDeferredAndRecoveryNeverArmsIt() =
        fixture { storage ->
            val turn = turn(storage, "create")
            val service = service(storage)
            val automatic = service(storage, human = false)
            assertTrue(
                automatic.execute(call("goal_create", "create", """{"objective":"Finish work"}"""))
                    is ToolExecutorResult.Failed,
            )
            assertNull(service.current("session"))
            val result =
                service.execute(
                    call(
                        "goal_create",
                        "create",
                        """{"objective":"Finish work","max_goal_rounds":5}""",
                    ),
                )
            assertTrue(result is ToolExecutorResult.Completed)
            val goal = requireNotNull(service.current("session"))
            assertEquals("READY", goal.state)
            assertEquals(5, goal.budgets.maxGoalRounds)
            assertEquals("session", storage.goalControls.find(goal.id)?.sessionId)
            assertTrue(storage.goalRuns.listByGoal(goal.id).isEmpty())
            assertNotNull(storage.goalControls.find(goal.id)?.pendingJson)
            kotlinx.coroutines.runBlocking { turn.beginModelStream() }
            turn.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            service.settle("create")
            assertNull(storage.goalControls.find(goal.id)?.pendingJson)
            assertEquals(2L, storage.goalControls.find(goal.id)?.revision)
            assertNull(GoalContinuationDriver(RoomGoalContinuationFacts(storage)).next("session", "create"))
        }

    @Test fun automaticAndForeignRequestsCannotEditAndStaleRevisionFails() =
        fixture { storage ->
            val service = service(storage)
            val goal = FixtureGoalRunCoordinator(storage, clock, ids).create("Original", emptyList(), budgets)
            service.bind(goal, "session")
            turn(storage, "edit")
            val args = """{"action":"edit","objective":"Changed"}"""
            val incomplete = call("goal_update", "edit", args)
            assertTrue(service.execute(incomplete) is ToolExecutorResult.Failed)
            val update = updateFromGoalRead(service, incomplete)
            val automatic = service(storage, human = false)
            assertTrue(automatic.execute(update) is ToolExecutorResult.Failed)
            assertTrue(service.execute(update.copy(sessionId = "foreign")) is ToolExecutorResult.Failed)
            assertTrue(
                FixtureGoalRunCoordinator(storage, clock, ids).updateBudgets(goal, budgets.copy(maxGoalRounds = 32), 0),
            )
            val refreshed = updateFromGoalRead(service, incomplete)
            assertEquals(
                "Goal changed; read goal_get again",
                (service.execute(update) as ToolExecutorResult.Failed).detail,
            )
            assertTrue(service.execute(refreshed) is ToolExecutorResult.Completed)
            val pending = requireNotNull(storage.goalControls.find(goal)?.pendingJson)
            assertEquals(refreshed.args, Json.parseToJsonElement(pending))
            val pendingEdit = updateFromGoalRead(service, incomplete)
            assertEquals(
                "A change is already pending settlement",
                (service.execute(pendingEdit) as ToolExecutorResult.Failed).detail,
            )
            assertEquals("Original", storage.goals.resolve(goal).objective)
            TurnRecovery(storage, clock).recover()
            assertNull(storage.goalControls.find(goal)?.pendingJson)
            assertEquals("Original", storage.goals.resolve(goal).objective)
        }

    @Test fun invalidActionsAndAutomaticLifecycleMutationsLeaveGoalUnchanged() =
        fixture { storage ->
            val goal = FixtureGoalRunCoordinator(storage, clock, ids).create("Original", emptyList(), budgets)
            val direct = service(storage)
            direct.bind(goal, "session")
            turn(storage, "edit")
            val automatic = service(storage, human = false)
            for ((executor, args) in listOf(
                direct to """{"action":"edit"}""",
                direct to """{"action":"pause","max_goal_rounds":3}""",
                direct to """{"action":"complete","summary":"done","objective":"other"}""",
                automatic to """{"action":"pause"}""",
                automatic to """{"action":"resume"}""",
            )) {
                val update = updateFromGoalRead(direct, call("goal_update", "edit", args))
                assertTrue(args, executor.execute(update) is ToolExecutorResult.Failed)
            }
            val control = requireNotNull(storage.goalControls.find(goal))
            assertNull(control.pendingJson)
            assertEquals(0L, control.revision)
            assertEquals("Original", storage.goals.resolve(goal).objective)
        }

    @Test fun directPauseAndResumeStageOnlyTheRequestedActivationChange() =
        fixture { storage ->
            val goal = FixtureGoalRunCoordinator(storage, clock, ids).create("Original", emptyList(), budgets)
            val activations = mutableListOf<Boolean?>()
            val service =
                GoalLifecycleService(storage, clock, ids, { budgets }, { _, _, _, active ->
                    activations +=
                        active
                })
            service.bind(goal, "session")
            for (action in listOf("pause", "resume")) {
                val turn = turn(storage, action)
                val update = updateFromGoalRead(service, call("goal_update", action, """{"action":"$action"}"""))
                assertTrue(service.execute(update) is ToolExecutorResult.Completed)
                assertEquals(
                    update.args,
                    Json.parseToJsonElement(requireNotNull(storage.goalControls.find(goal)?.pendingJson)),
                )
                kotlinx.coroutines.runBlocking { turn.beginModelStream() }
                turn.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
                service.settle(action)
                assertNull(storage.goalControls.find(goal)?.pendingJson)
            }
            assertEquals(listOf(false, true), activations)
            assertEquals("Original", storage.goals.resolve(goal).objective)
            assertEquals(budgets, storage.goals.resolve(goal).budgets)
        }

    @Test fun delayedUpdateRequiresANewReadAfterCurrentGoalReplacement() =
        fixture { storage ->
            val service = service(storage)
            val coordinator = FixtureGoalRunCoordinator(storage, clock, ids)
            val original = coordinator.create("Original", emptyList(), budgets)
            service.bind(original, "session")
            turn(storage, "edit")
            val args = """{"action":"edit","objective":"Changed"}"""
            val delayed = updateFromGoalRead(service, call("goal_update", "edit", args))
            val replacement = coordinator.create("Replacement", emptyList(), budgets)
            service.bind(replacement, "session")
            assertEquals(replacement, service.current("session")?.id)
            assertEquals(
                storage.goalControls.find(original)?.revision,
                storage.goalControls.find(replacement)?.revision,
            )

            assertEquals(
                "Goal changed; read goal_get again",
                (service.execute(delayed) as ToolExecutorResult.Failed).detail,
            )
            assertNull(storage.goalControls.find(original)?.pendingJson)
            assertNull(storage.goalControls.find(replacement)?.pendingJson)

            val refreshed = updateFromGoalRead(service, delayed)
            assertTrue(service.execute(refreshed) is ToolExecutorResult.Completed)
            assertNotNull(storage.goalControls.find(replacement)?.pendingJson)
            assertNull(storage.goalControls.find(original)?.pendingJson)
        }

    @Test fun editsCommitTogetherOnlyAfterSuccessfulSettlement() =
        fixture { storage ->
            val service = service(storage)
            val goal = FixtureGoalRunCoordinator(storage, clock, ids).create("Original", emptyList(), budgets)
            service.bind(goal, "session")
            val edit = turn(storage, "edit")
            val args = """{"action":"edit","objective":"Changed","max_goal_rounds":20}"""
            assertTrue(
                service.execute(
                    updateFromGoalRead(service, call("goal_update", "edit", args)),
                ) is ToolExecutorResult.Completed,
            )
            kotlinx.coroutines.runBlocking { edit.beginModelStream() }
            edit.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            service.settle("edit")
            assertEquals("Changed", storage.goals.resolve(goal).objective)
            assertEquals(
                20,
                storage.goals
                    .resolve(goal)
                    .budgets.maxGoalRounds,
            )
            val cancelled = turn(storage, "cancel")
            assertTrue(
                service.execute(
                    call(
                        "goal_update",
                        "cancel",
                        """{"action":"edit","objective":"Lost"}""",
                    ).let { updateFromGoalRead(service, it) },
                )
                    is ToolExecutorResult.Completed,
            )
            cancelled.settleFixtureTerminal(ModelStreamTerminal(TurnState.CANCELLED, null))
            service.settle("cancel")
            assertEquals("Changed", storage.goals.resolve(goal).objective)
            assertNull(storage.goalControls.find(goal)?.pendingJson)
        }

    @Test fun systemPauseIsDurableAndDoesNotContinue() =
        fixture { storage ->
            val coordinator = FixtureGoalRunCoordinator(storage, clock, ids)
            val goal = coordinator.create("Finish work", emptyList(), budgets)
            val started =
                requireNotNull(
                    coordinator.start(
                        GoalTurnStart(
                            goal,
                            GoalWakeReason.USER_OPEN,
                            TurnStartSpec("session", "timeout", "model-timeout", "snapshot", "work"),
                            limits,
                        ),
                    ),
                )
            val driver = GoalContinuationDriver(RoomGoalContinuationFacts(storage))
            driver.started(
                "session",
                goal,
                "provider",
                RunControlConfig(
                    AgentMode.GOAL,
                    false,
                    limits,
                    goalBudgets = budgets,
                ),
                "timeout",
                null,
                "snapshot",
            )
            assertTrue(storage.turns.requestPause("timeout", 2_000))
            started.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.CANCELLED, "FGS_TIMEOUT"))
            assertEquals("PAUSED", storage.goals.resolve(goal).state)
            assertEquals(
                "SYSTEM_PAUSED(FGS_TIMEOUT)",
                storage.goalRuns
                    .listByGoal(goal)
                    .single()
                    .outcome,
            )
            assertNull(driver.next("session", "timeout"))
        }

    @Test fun staleBudgetEditAndPendingDeletionAreRejected() =
        fixture { storage ->
            val coordinator = FixtureGoalRunCoordinator(storage, clock, ids)
            val goal = coordinator.create("Original", emptyList(), budgets)
            service(storage).bind(goal, "session")
            assertTrue(coordinator.updateBudgets(goal, budgets.copy(maxGoalRounds = 512), 0))
            assertFalse(coordinator.updateBudgets(goal, budgets.copy(maxGoalRounds = 1024), 0))
            turn(storage, "edit")
            val result =
                service(storage).execute(
                    call(
                        "goal_update",
                        "edit",
                        """{"action":"edit","objective":"Changed"}""",
                    ).let { updateFromGoalRead(service(storage), it) },
                )
            assertTrue(result is ToolExecutorResult.Completed)
            val row = GoalSummaryQuery(storage).forSession("session").single()
            assertFalse(row.canDelete)
            assertFalse(row.canEditBudgets)
            assertFalse(row.canEditObjective)
        }

    @Test fun currentGoalFollowsTheLastUsedGoalRatherThanControlInsertionOrder() =
        fixture { storage ->
            val coordinator = FixtureGoalRunCoordinator(storage, clock, ids)
            val first = coordinator.create("Current work", emptyList(), budgets)
            val other = coordinator.create("Other parked work", emptyList(), budgets)
            val service = service(storage)
            service.bind(first, "session")
            service.bind(other, "session")
            val started =
                requireNotNull(
                    coordinator.start(
                        GoalTurnStart(
                            first,
                            GoalWakeReason.USER_OPEN,
                            TurnStartSpec("session", "active", "model-active", "snapshot", "work"),
                            limits,
                        ),
                    ),
                )
            assertEquals(first, service.current("session")?.id)
            kotlinx.coroutines.runBlocking { started.coordinator.beginModelStream() }
            started.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            assertEquals(first, service.current("session")?.id)
        }

    private fun service(
        storage: HelixStorage,
        human: Boolean = true,
    ) = GoalLifecycleService(storage, clock, ids, { _ -> if (human) budgets else null }, { _, _, _, _ -> })

    private fun turn(
        storage: HelixStorage,
        id: String,
    ) = startFixtureTurn(
        storage,
        clock,
        ids,
        TurnStartSpec("session", id, "model-$id", "snapshot", "please"),
    )

    private fun call(
        name: String,
        turn: String,
        args: String,
    ) = ExecutableToolCall(
        ids(),
        name,
        "1",
        Json.parseToJsonElement(args).jsonObject,
        ExecutionTargetType.LOCAL_ANDROID,
        Instant.MAX,
        NoCancellation,
        "session",
        turn,
    )

    private fun fixture(block: (HelixStorage) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "goal-continuation-${ids()}.db"
        val content = File(context.cacheDir, "goal-continuation-${ids()}")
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

internal fun updateFromGoalRead(
    service: GoalLifecycleService,
    update: ExecutableToolCall,
): ExecutableToolCall {
    val read = update.copy(toolName = "goal_get", args = JsonObject(emptyMap()))
    val result = service.execute(read) as ToolExecutorResult.Completed
    val goal =
        result.output.jsonObject
            .getValue("goal")
            .jsonObject
    val reference = mapOf("goal_id" to goal.getValue("id"), "revision" to goal.getValue("revision"))
    return update.copy(args = JsonObject(update.args + reference))
}
