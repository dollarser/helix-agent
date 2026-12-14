package com.hilex.app.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.application.tools.ToolModelSchemaProjection
import com.hilex.app.goal.GoalLifecycleService
import com.hilex.app.goal.GoalLifecycleTools
import com.hilex.app.goal.goalModelReport
import com.hilex.app.infrastructure.agent.GoalTurnStart
import com.hilex.app.infrastructure.agent.RoomGoalBlockerResolution
import com.hilex.app.infrastructure.agent.StartedGoalTurn
import com.hilex.app.recovery.GoalUsageReservations
import com.hilex.app.test.FixtureGoalRunCoordinator
import com.hilex.app.test.settleFixtureTerminal
import com.hilex.core.agent.GoalWakeReason
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.Clock
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolVersion
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ExecutionOwnership
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.UUID

class GoalModelReportDeviceTest {
    private val clock =
        object : Clock {
            override fun now(): Instant = Instant.ofEpochMilli(2000)
        }

    @Test fun modelCanCompleteAnOpenEndedUnboundGoal() =
        fixture { s, g, start ->
            report(s, "t", "complete")
            kotlinx.coroutines.runBlocking { start.coordinator.beginModelStream() }
            start.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            assertEquals("COMPLETED", s.goals.resolve(g).state)
            assertEquals("MODEL_COMPLETED", s.goalRuns.resolve(start.runId).outcome)
            assertEquals(
                "Checked the work",
                GoalSummaryQuery(s)
                    .forSession("s")
                    .single()
                    .status.modelSummary,
            )
            val accepted = requireNotNull(s.goalModelReport("t"))
            assertEquals("complete", accepted.status)
            assertTrue(requireNotNull(s.toolResults.byToolCall(accepted.callId)).verified)
        }

    @Test fun noReportDoesNotCompleteOrBlockForMissingBindings() =
        fixture { s, g, start ->
            kotlinx.coroutines.runBlocking { start.coordinator.beginModelStream() }
            start.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            assertEquals("PAUSED", s.goals.resolve(g).state)
            assertTrue(GoalSummaryQuery(s).forSession("s").single().canContinue)
        }

    @Test fun unfinishedReportRemainsResumable() =
        fixture { s, g, start ->
            report(s, "t", "in_progress")
            kotlinx.coroutines.runBlocking { start.coordinator.beginModelStream() }
            start.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            assertEquals("PAUSED", s.goals.resolve(g).state)
        }

    @Test fun modelBlockerRequiresExplicitRepair() =
        fixture { s, g, start ->
            report(s, "t", "blocked")
            kotlinx.coroutines.runBlocking { start.coordinator.beginModelStream() }
            start.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            assertEquals("BLOCKED", s.goals.resolve(g).state)
            assertFalse(GoalSummaryQuery(s).forSession("s").single().canContinue)
            assertTrue(RoomGoalBlockerResolution(s).resolve(g, "s", true))
            assertEquals("PAUSED", s.goals.resolve(g).state)
            assertEquals(1, s.goalRuns.listByGoal(g).size)
        }

    @Test fun cancellationOverridesCompletedReport() =
        fixture { s, g, start ->
            report(s, "t", "complete")
            start.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.CANCELLED, null))
            assertEquals("CANCELLED", s.goals.resolve(g).state)
        }

    @Test fun manualPauseOverridesCompletedReport() =
        fixture { s, g, start ->
            report(s, "t", "complete")
            s.turns.requestPause("t", 2001)
            start.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.CANCELLED, null))
            assertEquals("PAUSED", s.goals.resolve(g).state)
        }

    @Test fun unknownEffectOverridesCompletedReport() =
        fixture { s, g, start ->
            s.toolCalls.append("unknown", "t", "unknown", "files.write", "1", "{}", "NEEDS_REVIEW")
            report(s, "t", "complete")
            kotlinx.coroutines.runBlocking { start.coordinator.beginModelStream() }
            start.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            assertEquals("BLOCKED", s.goals.resolve(g).state)
        }

    @Test fun laterWorkInvalidatesEarlierReport() =
        fixture { s, g, start ->
            report(s, "t", "complete")
            s.toolCalls.append("later", "t", "later", "time_now", "1", "{}", "COMPLETED")
            assertNull(s.goalModelReport("t"))
            kotlinx.coroutines.runBlocking { start.coordinator.beginModelStream() }
            start.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            assertEquals("PAUSED", s.goals.resolve(g).state)
        }

    @Test fun capacityStopDoesNotCompleteDespiteReport() =
        fixture { s, g, start ->
            report(s, "t", "complete")
            start.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.FAILED, "CONTEXT_WINDOW_LIMIT"))
            assertEquals("BLOCKED", s.goals.resolve(g).state)
        }

    @Test fun executorRejectsForeignSessionAndMissingBinding() =
        fixture { s, _, _ ->

            val registry = ToolRegistry()
            val service = lifecycle(s)
            GoalLifecycleTools.register(registry, execute = service::execute)
            val descriptor = registry.resolve(ToolName("goal_update"), ToolVersion(1))
            ToolModelSchemaProjection.project(descriptor)
            val executor = registry.executor(ToolName("goal_update"), ToolVersion(1))
            val call = updateFromGoalRead(service, executableReport())
            assertTrue(executor.execute(call) is ToolExecutorResult.Completed)
            assertTrue(executor.execute(call.copy(sessionId = "foreign")) is ToolExecutorResult.Failed)
            assertTrue(executor.execute(call.copy(turnId = null)) is ToolExecutorResult.Failed)
            assertTrue(executor.execute(call.copy(turnId = "missing")) is ToolExecutorResult.Failed)
        }

    @Test fun executorRejectsCancelledAndClosedRuns() =
        fixture { s, _, start ->

            val registry = ToolRegistry()
            val service = lifecycle(s)
            GoalLifecycleTools.register(registry, execute = service::execute)
            val executor = registry.executor(ToolName("goal_update"), ToolVersion(1))
            val call = updateFromGoalRead(service, executableReport())
            val cancelled =
                object : CancelSignal {
                    override fun isCancelled(): Boolean = true
                }
            assertEquals(ToolExecutorResult.Cancelled, executor.execute(call.copy(cancel = cancelled)))
            kotlinx.coroutines.runBlocking { start.coordinator.beginModelStream() }
            start.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            assertTrue(executor.execute(call) is ToolExecutorResult.Failed)
        }

    @Test fun unverifiedReportCannotCompleteGoal() =
        fixture { s, g, start ->
            val args = updateFromGoalRead(lifecycle(s), executableReport()).args.toString()
            s.toolCalls.append("unverified", "t", "report", "goal_update", "1", args, "COMPLETED")
            s.toolResults.append("result", "unverified", "SUCCEEDED", "unchecked", args)
            assertNull(s.goalModelReport("t"))
            kotlinx.coroutines.runBlocking { start.coordinator.beginModelStream() }
            start.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            assertEquals("PAUSED", s.goals.resolve(g).state)
        }

    @Test fun failedTurnOverridesCompletedReport() =
        fixture { s, g, start ->
            report(s, "t", "complete")
            start.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.FAILED, "NETWORK"))
            assertEquals("FAILED", s.goals.resolve(g).state)
        }

    @Test fun reportRequiresExactReferenceActionAndSummary() =
        fixture { s, _, _ ->
            val registry = ToolRegistry()
            val service = lifecycle(s)
            GoalLifecycleTools.register(registry, execute = service::execute)
            val schema = registry.resolve(ToolName("goal_update"), ToolVersion(1)).inputSchema
            val call = updateFromGoalRead(service, executableReport())
            val args = call.args
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schema, args))
            for (bad in listOf(
                args - "goal_id",
                args - "revision",
                args + ("goalId" to JsonPrimitive("foreign")),
                args + ("action" to JsonPrimitive("anything")),
                args + ("summary" to JsonPrimitive("")),
                args + ("summary" to JsonPrimitive("a".repeat(4097))),
            )) {
                assertTrue(ToolSchemaValidator.validate(schema, JsonObject(bad)) is ToolSchemaValidation.Invalid)
            }
            for (bad in listOf(
                args - "summary",
                args + ("summary" to JsonPrimitive("  ")),
                args + ("revision" to JsonPrimitive(Long.MAX_VALUE)),
                args + ("goal_id" to JsonPrimitive("foreign")),
                args + ("objective" to JsonPrimitive("change")),
            )) {
                assertTrue(service.execute(call.copy(args = JsonObject(bad))) is ToolExecutorResult.Failed)
            }
        }

    private fun lifecycle(s: HelixStorage) = GoalLifecycleService(s, clock, ::id, { _ -> null }, { _, _, _, _ -> })

    @Test fun previousTurnReportCannotCompleteAResumedGoal() =
        fixture { s, g, start ->
            report(s, "t", "complete")
            s.turns.requestPause("t", 2001)
            start.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.CANCELLED, null))
            val next =
                requireNotNull(
                    FixtureGoalRunCoordinator(s, clock, ::id).start(
                        GoalTurnStart(
                            g,
                            GoalWakeReason.USER_OPEN,
                            TurnStartSpec("s", "next", "next-message", "snapshot", "continue"),
                            TurnBudgets(maxOutputTokens = 800),
                        ),
                    ),
                )
            kotlinx.coroutines.runBlocking { next.coordinator.beginModelStream() }
            next.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            assertEquals("PAUSED", s.goals.resolve(g).state)
            assertNull(
                GoalSummaryQuery(s)
                    .forSession("s")
                    .single()
                    .status.modelSummary,
            )
        }

    @Test fun newestContextBlockerWinsWhenRunTimestampsTie() =
        fixture { s, g, start ->
            kotlinx.coroutines.runBlocking { start.coordinator.beginModelStream() }
            start.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            val next =
                requireNotNull(
                    FixtureGoalRunCoordinator(s, clock, ::id).start(
                        GoalTurnStart(
                            g,
                            GoalWakeReason.USER_OPEN,
                            TurnStartSpec("s", "next", "next-message", "snapshot", "continue"),
                            TurnBudgets(maxOutputTokens = 800),
                        ),
                    ),
                )
            next.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.FAILED, "CONTEXT_WINDOW_LIMIT"))
            assertFalse(RoomGoalBlockerResolution(s).resolve(g, "s", false))
            assertEquals("BLOCKED", s.goals.resolve(g).state)
        }

    private fun executableReport(): ExecutableToolCall =
        ExecutableToolCall(
            "call",
            "goal_update",
            "1",
            buildJsonObject {
                put("action", "complete")
                put("summary", "Checked")
            },
            ExecutionTargetType.LOCAL_ANDROID,
            Instant.ofEpochMilli(5000),
            NoCancellation,
            "s",
            "t",
        )

    @Test fun metadataReportWorksDuringJobButCompletionWaitsForCollection() =
        fixture { s, goal, start ->
            val owner = metadataOwner()

            val registry = ToolRegistry()
            val service = lifecycle(s)
            GoalLifecycleTools.register(registry, owner::metadataExecutor, service::execute)
            val executor = owner.guard(registry.executor(ToolName("goal_update"), ToolVersion(1)))
            val call = updateFromGoalRead(service, executableReport())
            val reservations = GoalUsageReservations(s)
            assertTrue(
                reservations.reserve(
                    GoalUsageReservations.Request(
                        "lease",
                        start.runId,
                        GoalUsageReservations.Kind.TIME_LEASE,
                        millis = 1_000,
                    ),
                ),
            )
            assertTrue(executor.execute(call) is ToolExecutorResult.Failed)
            val progress =
                executableReport().copy(
                    args =
                        buildJsonObject {
                            put("action", "in_progress")
                            put("summary", "Waiting for original Job")
                        },
                )
            assertTrue(executor.execute(updateFromGoalRead(service, progress)) is ToolExecutorResult.Completed)
            assertTrue(
                executor.execute(
                    updateFromGoalRead(service, progress).copy(sessionId = "foreign"),
                ) is ToolExecutorResult.Failed,
            )
            requireNotNull(owner.acquire("file-write")).close()
            reservations.checkpointLease("lease", 100, 2000, terminal = true)
            assertTrue(executor.execute(call) is ToolExecutorResult.Completed)
            report(s, "t", "complete")
            kotlinx.coroutines.runBlocking { start.coordinator.beginModelStream() }
            start.coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
            assertEquals("COMPLETED", s.goals.resolve(goal).state)
            assertTrue(owner.retainedOwners().singleOrNull() != null)
        }

    @Test fun lifecycleMetadataReadsAndReportsWithoutClosingPendingJob() =
        fixture { s, goal, start ->
            val owner = metadataOwner()
            val service = GoalLifecycleService(s, clock, ::id, { _ -> null }, { _, _, _, _ -> })
            service.bind(goal, "s")

            val registry = ToolRegistry()
            GoalLifecycleTools.register(registry, owner::metadataExecutor, service::execute)
            val read = owner.guard(registry.executor(ToolName("goal_get"), ToolVersion(1)))
            assertTrue(
                read.execute(executableReport().copy(toolName = "goal_get", args = buildJsonObject {}))
                    is ToolExecutorResult.Completed,
            )
            assertTrue(
                GoalUsageReservations(s).reserve(
                    GoalUsageReservations.Request(
                        "lease",
                        start.runId,
                        GoalUsageReservations.Kind.TIME_LEASE,
                        millis = 1_000,
                    ),
                ),
            )
            val update = owner.guard(registry.executor(ToolName("goal_update"), ToolVersion(1)))
            val call =
                executableReport().copy(
                    toolName = "goal_update",
                    args =
                        buildJsonObject {
                            put("action", "complete")
                            put("summary", "Cannot complete while Job is pending")
                        },
                )
            assertEquals(
                "Collect the pending Job before reporting completion",
                (update.execute(updateFromGoalRead(service, call)) as ToolExecutorResult.Failed).detail,
            )
            assertNull(s.goalRuns.resolve(start.runId).endedAt)
            assertTrue(owner.retainedOwners().singleOrNull() != null)
        }

    private fun metadataOwner(): ExecutionOwnership =
        ExecutionOwnership(
            object : ExecutionOwnership.Store {
                private val owner = ExecutionOwnership.Owner("job-execution", "job-generation")

                override fun owners() = setOf(owner)

                override fun update(
                    expected: Set<ExecutionOwnership.Owner>,
                    replacement: Set<ExecutionOwnership.Owner>,
                ): Boolean = error("Metadata cannot mutate the execution owner")
            },
        )

    private fun report(
        s: HelixStorage,
        turn: String,
        status: String,
    ) {
        val call = id()
        val binding = requireNotNull(s.goalTurnBindings.byTurn(turn))
        val goal = s.goalRuns.resolve(binding.runId).goalId
        val args =
            buildJsonObject {
                put("goal_id", goal)
                put("revision", requireNotNull(s.goalControls.find(goal)).revision)
                put("action", status)
                put("summary", "Checked the work")
            }.toString()
        s.toolCalls.append(call, turn, call, "goal_update", "1", args, "COMPLETED")
        val result = s.toolResults.append(id(), call, "SUCCEEDED", "Report accepted", args)
        s.toolResults.markVerified(result)
    }

    private fun fixture(block: (HelixStorage, String, StartedGoalTurn) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "model-report-${id()}"
        val content = File(context.cacheDir, name)
        val s = HelixStorage.open(context, name, content)
        try {
            s.sessions.create("s", "Fixture", null, null, 1000)
            val coordinator = FixtureGoalRunCoordinator(s, clock, ::id)
            val goal =
                coordinator.create(
                    "Explain clearly",
                    listOf("Helpful answer"),
                    GoalBudgets(maxGoalRounds = 256),
                )
            val start =
                requireNotNull(
                    coordinator.start(
                        GoalTurnStart(
                            goal,
                            GoalWakeReason.USER_OPEN,
                            TurnStartSpec("s", "t", "m", "snapshot", "input"),
                            TurnBudgets(maxOutputTokens = 800),
                        ),
                    ),
                )
            lifecycle(s).bind(goal, "s")
            block(s, goal, start)
        } finally {
            s.close()
            context.deleteDatabase(name)
            content.deleteRecursively()
        }
    }

    private fun id(): String = UUID.randomUUID().toString()
}
