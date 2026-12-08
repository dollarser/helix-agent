package com.hilex.app.recovery

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.AppInitialization
import com.hilex.app.audit.runLog
import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.infrastructure.agent.RoomTurnRecoveryStore
import com.hilex.app.infrastructure.agent.createRoomTurnEngine
import com.hilex.core.agent.GoalWakeReason
import com.hilex.core.agent.RecoveryCoordinator
import com.hilex.core.model.Clock
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.GoalState
import com.hilex.core.model.ToolCallState
import com.hilex.core.model.TurnState
import com.hilex.core.model.input.InputConfiguration
import com.hilex.core.model.input.SessionInputDelivery
import com.hilex.core.model.input.SessionInputSpec
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.mapping.StoredGoal
import com.hilex.feature.conversation.application.recovery.TurnRecoveryClaim
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import com.hilex.core.model.TurnState as Phase

/**
 * Process-restart recovery fixture (verification matrix HXA-015, "进程恢复 fixture").
 *
 * Process death is simulated the way it can be in one process: the "dying" storage instance
 * commits its rows and is closed — a killed process can only leave committed state behind,
 * and closing the connection leaves exactly that on disk. Recovery then runs on a fresh
 * [HelixStorage] over the same database file, as the next process start would.
 *
 * The reducer-level wake/resume semantics are covered by `:core:agent:test`; this fixture
 * proves the persisted outcome of the coordinator's transactional pairing (doc 9.2).
 */
@RunWith(AndroidJUnit4::class)
class ProcessRecoveryTest {
    /** A fresh persisted process-death fixture per JUnit instance and invocation. */
    private val runId = UUID.randomUUID().toString()
    private val openedStorages = mutableListOf<HelixStorage>()

    @After
    fun removeFixtureState() {
        openedStorages.asReversed().forEach { runCatching { it.close() } }
        val context = ApplicationProvider.getApplicationContext<Context>()
        context
            .databaseList()
            .filter { it.startsWith("recovery-test-") && it.contains(runId) }
            .forEach(context::deleteDatabase)
        context.filesDir
            .listFiles()
            .orEmpty()
            .filter { it.name.startsWith("helix-content-recovery-") && it.name.contains(runId) }
            .forEach { it.deleteRecursively() }
    }

    @Test
    fun processDeathParksInterruptedTurnAndRunningGoal() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dying = isolatedStorage(context, "death-1")
        try {
            seedPreDeathState(dying)
        } finally {
            dying.close()
        }

        // A fresh process opens the same file and recovers.
        val storage = isolatedStorage(context, "death-1")
        val filters =
            listOf("turn-1", "turn-2", "corr-goal-1", "session-3").associateWith {
                DiagnosticFilter(owner = it, source = "recovery")
            }
        val baseline = filters.mapValues { runLog(it.value).size }
        val report = engine(storage, FixedClock(2_000L)).recoverOnStartup()

        // --- the report: exactly the leftover work, nothing else
        assertEquals(mapOf("turn-1" to listOf("call-1"), "turn-2" to emptyList()), report.interruptedTurns)
        assertEquals(
            mapOf("turn-1" to listOf("call-2"), "turn-2" to listOf("call-3")),
            report.cancelledToolCalls,
        )
        assertEquals(mapOf("turn-1" to listOf("call-1")), report.parkedToolCalls)
        assertEquals(listOf("goal-1"), report.parkedGoals)
        assertEquals(listOf("run-1"), report.closedRuns)

        assertTurnsRecovered(storage)
        assertToolCallsParkedCorrectly(storage)
        assertGoalParkedAndRunClosed(storage)
        assertRecoveryObservations(filters.mapValues { (key, filter) -> runLog(filter).drop(baseline.getValue(key)) })

        // --- idempotent: the next start finds nothing left to recover and writes nothing.
        val before = filters.mapValues { runLog(it.value) }
        val again = engine(storage, FixedClock(2_000L)).recoverOnStartup()
        assertTrue(again.interruptedTurns.isEmpty())
        assertTrue(again.cancelledToolCalls.isEmpty())
        assertTrue(again.parkedToolCalls.isEmpty())
        assertTrue(again.parkedGoals.isEmpty())
        assertTrue(again.closedRuns.isEmpty())
        assertToolCallsParkedCorrectly(storage)
        assertEquals(before, filters.mapValues { runLog(it.value) })
    }

    @Test
    fun unreadableStatesPreserveOriginalEvidenceAcrossRestartsWhileAnotherSessionRecovers() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val suffix = "unknown"
        val dying = isolatedStorage(context, suffix)
        try {
            for (id in listOf("bad-turn", "bad-call", "bad-terminal", "good")) {
                dying.sessions.create("s-$id", id, null, null, 1L)
                dying.advanceTurnTo(id, "s-$id", 2L, Phase.RUNNING_TOOL, 1)
                dying.seedCall("tc-$id", id, "call-$id", "bash", "{}", ToolCallState.RUNNING)
            }
        } finally {
            dying.close()
        }
        context.openOrCreateDatabase("recovery-test-$suffix-$runId.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("UPDATE turns SET state = 'invalid-turn' WHERE id = 'bad-turn'")
            db.execSQL("UPDATE turns SET state = 'INTERRUPTED', endedAt = 3 WHERE id = 'bad-terminal'")
            db.execSQL("UPDATE tool_calls SET state = 'invalid-call' WHERE id IN ('tc-bad-call', 'tc-bad-terminal')")
        }
        repeat(2) { attempt ->
            val storage = isolatedStorage(context, suffix)
            try {
                val report = engine(storage, FixedClock(3L)).recoverOnStartup()
                assertEquals(setOf("bad-call", "bad-turn", "bad-terminal"), report.unreadableTurns)
                val applied = if (attempt == 0) mapOf("good" to listOf("call-good")) else emptyMap()
                assertEquals(applied, report.interruptedTurns)
                assertEquals("invalid-turn", storage.turns.resolve("bad-turn").state)
                assertEquals("RUNNING", storage.toolCalls.resolve("tc-bad-turn").state)
                assertEquals("RUNNING_TOOL", storage.turns.resolve("bad-call").state)
                assertEquals("invalid-call", storage.toolCalls.resolve("tc-bad-call").state)
                assertEquals("INTERRUPTED", storage.toolCalls.resolve("tc-good").state)
                val inspections = RoomTurnRecoveryStore(storage, Any()) { _, _, _ -> error("unexpected inspection") }
                for (id in report.unreadableTurns) {
                    assertEquals(TurnRecoveryClaim.Unavailable, inspections.claim(id, 4L))
                    assertNull(storage.toolResults.byToolCall("tc-$id"))
                    assertTrue(runLog(DiagnosticFilter(owner = id, event = "recovery.turn_unreadable")).isNotEmpty())
                }
            } finally {
                storage.close()
            }
        }
    }

    @Test
    fun submissionsArrivingOnBothSidesOfTheScanUseThePublishedContainer() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = isolatedStorage(context, "admission")
        for (id in listOf("old", "before", "after")) storage.sessions.create(id, id, null, null, 1L)

        fun queue(id: String) =
            SessionInputSpec(
                "input-$id",
                id,
                SessionInputDelivery.QUEUE,
                null,
                0,
                "same input",
                emptyList(),
                InputConfiguration("provider", "model", "ACT", "configuration-v1"),
                2L,
            )
        storage.turns.start("old-turn", "old", 2L)
        storage.sessionInputs.accept(queue("old"))
        val before = CountDownLatch(1)
        val after = CountDownLatch(1)
        val scanned = CountDownLatch(1)
        val startup =
            AppInitialization(
                factory = { storage },
                onReady = {
                    check(before.await(5, TimeUnit.SECONDS))
                    engine(it, FixedClock(3L)).recoverOnStartup()
                    scanned.countDown()
                    check(after.await(5, TimeUnit.SECONDS))
                },
            )
        val pool = Executors.newFixedThreadPool(2)
        try {
            val submissions =
                listOf("before" to before, "after" to after).map { (id, arriving) ->
                    pool.submit {
                        if (id == "after") check(scanned.await(5, TimeUnit.SECONDS))
                        assertNull(startup.readyOrNull())
                        arriving.countDown()
                        val ready = startup.await()
                        ready.turns.start("turn-$id", id, 2L, "request-$id")
                        ready.sessionInputs.accept(queue(id))
                    }
                }
            submissions.forEach { it.get(10, TimeUnit.SECONDS) }
            assertEquals("INTERRUPTED", storage.turns.resolve("old-turn").state)
            assertEquals(
                "NEEDS_ATTENTION",
                storage.sessionInputs
                    .get("input-old")
                    ?.state
                    ?.name,
            )
            for (id in listOf("before", "after")) {
                val turn = storage.turns.listBySession(id).single()
                assertEquals("request-$id", turn.clientRequestId)
                assertEquals("CREATED", turn.state)
                assertEquals(
                    "PENDING",
                    storage.sessionInputs
                        .get("input-$id")
                        ?.state
                        ?.name,
                )
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun wakeGateFollowsRecoveryAndTheDeadRunIsNeverReplayed() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dying = isolatedStorage(context, "death-2")
        try {
            dying.sessions.create("session-1", "Goal only", null, null, 1_000L)
            dying.goals.save(goal("goal-1", GoalState.RUNNING.name, currentWakeMillis = 1_300L))
            dying.goalRuns.open("run-1", "goal-1", GoalWakeReason.USER_OPEN.name, 1_300L)
        } finally {
            dying.close()
        }

        val storage = isolatedStorage(context, "death-2")
        // While the goal is still RUNNING, a wake (e.g. a queued notification) is dropped.
        assertFalse(RecoveryCoordinator.wakeAllowed(GoalState.RUNNING))

        val report = engine(storage, FixedClock(2_000L)).recoverOnStartup()
        assertEquals(listOf("goal-1"), report.parkedGoals)
        assertEquals(listOf("run-1"), report.closedRuns)

        // After the park the same wake source is legitimate again (ADR-0004: NOTIFICATION_ACTION
        // wakes pass the state gate).
        assertEquals(GoalState.PAUSED.name, storage.goals.resolve("goal-1").state)
        assertTrue(RecoveryCoordinator.wakeAllowed(GoalState.valueOf(storage.goals.resolve("goal-1").state)))

        // An explicit continue starts a fresh run; the dead run stays closed — it is never
        // re-opened or replayed (the domain-side Continued -> StartRun gate is covered in
        // :core:agent:test).
        storage.goalRuns.open("run-2", "goal-1", GoalWakeReason.NOTIFICATION_ACTION.name, 3_000L)
        assertEquals(2, storage.goalRuns.listByGoal("goal-1").size)
        assertEquals("NOTIFICATION_ACTION", storage.goalRuns.resolve("run-2").wakeReason)
        val deadRun = storage.goalRuns.resolve("run-1")
        assertEquals("INTERRUPTED", deadRun.outcome)
        assertEquals(2_000L, deadRun.endedAt)
    }

    @Test
    fun clockRewindBeforeStartTimesIsClampedNotReversed() {
        // A backward wall-clock step between the dead process and this start (manual time
        // change, NTP correction) puts `now` before the persisted startedAt: recovery must
        // still succeed, with endedAt clamped to startedAt (no reversed timeline, no negative
        // wake duration).
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dying = isolatedStorage(context, "rewind-1")
        try {
            dying.sessions.create("session-1", "Rewind", null, null, 1_000L)
            dying.advanceTurnTo("turn-1", "session-1", 1_100L, Phase.RUNNING_TOOL, 1)
            dying.seedCall("tc-1", "turn-1", "call-1", "bash", """{"script":"ls"}""", ToolCallState.RUNNING)
            dying.goals.save(goal("goal-1", GoalState.RUNNING.name, currentWakeMillis = 200L))
            dying.goalRuns.open("run-1", "goal-1", GoalWakeReason.USER_OPEN.name, 1_300L)
        } finally {
            dying.close()
        }

        val storage = isolatedStorage(context, "rewind-1")
        val report = engine(storage, FixedClock(500L)).recoverOnStartup()
        assertEquals(mapOf("turn-1" to listOf("call-1")), report.interruptedTurns)
        assertEquals(listOf("goal-1"), report.parkedGoals)
        assertEquals(listOf("run-1"), report.closedRuns)

        val recovered = storage.turns.resolve("turn-1")
        assertEquals(Phase.INTERRUPTED.name, recovered.state)
        assertEquals(1_100L, recovered.endedAt)
        val run = storage.goalRuns.resolve("run-1")
        assertEquals("INTERRUPTED", run.outcome)
        assertEquals(1_300L, run.endedAt)
        assertEquals(0L, run.wakeDurationMillis)
        // The goal parked with the wake dropped (same as any process death).
        assertEquals(GoalState.PAUSED.name, storage.goals.resolve("goal-1").state)
        assertEquals(0L, storage.goals.resolve("goal-1").currentWakeMillis)
    }

    @Test
    fun modelCallSettlementSurvivesClockRewindAndRepeatedStartup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dying = isolatedStorage(context, "model-rewind")
        val original =
            try {
                dying.sessions.create("session-1", "Rewind", null, null, 1_000L)
                val turn = dying.turns.start("turn-1", "session-1", 1_100L)
                val building = dying.turns.updateState(turn, Phase.BUILDING_CONTEXT, 0, null, null)
                dying.turns.updateState(building, Phase.WAITING_MODEL, 0, null, null)
                dying.modelCalls.append("model-1", turn.id, "{}", "RUNNING")
            } finally {
                dying.close()
            }

        val expected = original.copy(state = "INTERRUPTED", settledAt = original.createdAt)
        for (now in listOf(original.createdAt - 500, original.createdAt + 500)) {
            val storage = isolatedStorage(context, "model-rewind")
            try {
                engine(storage, FixedClock(now)).recoverOnStartup()
                assertEquals(Phase.INTERRUPTED.name, storage.turns.resolve(original.turnId).state)
                assertEquals(listOf(expected), storage.modelCalls.listByTurn(original.turnId))
            } finally {
                storage.close()
            }
        }
    }

    @Test
    fun recoveredTurnWithoutSideEffectResumesDirectlyWithoutReplay() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dying = isolatedStorage(context, "death-3")
        try {
            dying.sessions.create("session-1", "Waiting approval", null, null, 1_000L)
            dying.advanceTurnTo("turn-1", "session-1", 1_100L, Phase.RUNNING_TOOL, 1)
            dying.seedCall(
                "tc-1",
                "turn-1",
                "call-3",
                "write",
                """{"path":"/tmp/x"}""",
                ToolCallState.AWAITING_APPROVAL,
            )
        } finally {
            dying.close()
        }

        val storage = isolatedStorage(context, "death-3")
        val report = engine(storage, FixedClock(2_000L)).recoverOnStartup()
        assertEquals(mapOf("turn-1" to emptyList<String>()), report.interruptedTurns)
        assertTrue(report.parkedToolCalls.isEmpty())
        // Approval was never granted/executed, so recovery deterministically cancels it before execution.
        assertEquals(
            ToolCallState.CANCELLED.name,
            storage.toolCalls.byTurnAndCallId("turn-1", "call-3")?.state,
        )
        assertEquals("CANCELLED", storage.toolResults.byToolCall("tc-1")?.status)

        // INTERRUPTED is execution-terminal. Continuation must create a successor Turn.
        assertEquals(TurnState.INTERRUPTED.name, storage.turns.resolve("turn-1").state)
    }

    // ------------------------------------------------------------------ helpers

    private fun assertTurnsRecovered(storage: HelixStorage) {
        val t1 = storage.turns.resolve("turn-1")
        assertEquals(Phase.INTERRUPTED.name, t1.state)
        assertEquals(2_000L, t1.endedAt)
        assertNull(t1.errorCode)
        val t2 = storage.turns.resolve("turn-2")
        assertEquals(Phase.INTERRUPTED.name, t2.state)
        assertEquals(2_000L, t2.endedAt)
        // The terminal turn is untouched.
        val t3 = storage.turns.resolve("turn-3")
        assertEquals(Phase.COMPLETED.name, t3.state)
        assertEquals(1_500L, t3.endedAt)
    }

    private fun assertToolCallsParkedCorrectly(storage: HelixStorage) {
        // Only execution-started work is parked. PENDING and AWAITING_APPROVAL both sit before
        // the execution-start boundary (HXA-220), so both are cancelled with a deterministic
        // result; completed calls keep their durable facts.
        assertEquals(
            ToolCallState.INTERRUPTED.name,
            storage.toolCalls.byTurnAndCallId("turn-1", "call-1")?.state,
        )
        assertNull(storage.toolResults.byToolCall("tc-1"))
        assertEquals(
            ToolCallState.CANCELLED.name,
            storage.toolCalls.byTurnAndCallId("turn-1", "call-2")?.state,
        )
        assertEquals("CANCELLED", storage.toolResults.byToolCall("tc-2")?.status)
        assertEquals(
            ToolCallState.CANCELLED.name,
            storage.toolCalls.byTurnAndCallId("turn-2", "call-3")?.state,
        )
        assertEquals("CANCELLED", storage.toolResults.byToolCall("tc-3")?.status)
        assertEquals(
            ToolCallState.COMPLETED.name,
            storage.toolCalls.byTurnAndCallId("turn-3", "call-4")?.state,
        )
    }

    private fun assertGoalParkedAndRunClosed(storage: HelixStorage) {
        // RUNNING parks in PAUSED with the checkpoint kept; PAUSED stays.
        val g1 = storage.goals.resolve("goal-1")
        assertEquals(GoalState.PAUSED.name, g1.state)
        assertEquals(9_999L, g1.nextCheckpoint)
        assertEquals(0L, g1.currentWakeMillis)
        assertEquals(GoalState.PAUSED.name, storage.goals.resolve("goal-2").state)

        // The open run is closed as INTERRUPTED with the usage it had persisted.
        val run1 = storage.goalRuns.resolve("run-1")
        assertEquals("INTERRUPTED", run1.outcome)
        assertEquals(2_000L, run1.endedAt)
        // No durable usage checkpoint was committed before death; elapsed offline wall time
        // must not be invented as execution usage.
        assertEquals(0L, run1.wakeDurationMillis)
        assertEquals(0, run1.modelCalls)
        assertEquals(0, run1.toolCalls)
        assertEquals(0L, run1.tokens)
    }

    private fun assertRecoveryObservations(records: Map<String, List<com.hilex.app.audit.RunLogEvidence>>) {
        val s1Audit = records.getValue("turn-1")
        assertEquals(3, s1Audit.size)
        val turnEvent = s1Audit.single { it.event == "recovery.turn_interrupted" }
        assertTrue(turnEvent.body.contains("\"turn\":\"turn-1\""))
        assertTrue(turnEvent.body.contains("\"uncertainToolCalls\":[\"call-1\"]"))
        val cancelledEvent = s1Audit.single { it.event == "recovery.tool_calls_cancelled_before_start" }
        assertTrue(cancelledEvent.body.contains("\"call-2\""))
        val parkedEvent = s1Audit.single { it.event == "recovery.tool_calls_parked" }
        assertTrue(parkedEvent.body.contains("\"call-1\""))
        val s2Audit = records.getValue("turn-2")
        assertEquals(2, s2Audit.size)
        val turn2Event = s2Audit.single { it.event == "recovery.turn_interrupted" }
        assertTrue(turn2Event.body.contains("\"uncertainToolCalls\":[]"))
        val cancelled2Event = s2Audit.single { it.event == "recovery.tool_calls_cancelled_before_start" }
        assertTrue(cancelled2Event.body.contains("\"call-3\""))
        val g1Audit = records.getValue("corr-goal-1")
        assertEquals(2, g1Audit.size)
        assertTrue(g1Audit.any { it.event == "recovery.goal_parked" })
        val runClosed = g1Audit.single { it.event == "recovery.run_closed" }
        assertTrue(runClosed.body.contains("\"outcome\":\"INTERRUPTED\""))
        assertEquals(0, records.getValue("session-3").size)
    }

    @Test
    fun closedRunObservationRoundTripsThePersistedRunId() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = isolatedStorage(context, "escaped-run")
        val goal = goal("goal-$runId", GoalState.RUNNING.name)
        val escapedId = "run-\"\\\n\t雪"
        storage.goals.save(goal)
        storage.goalRuns.open(escapedId, goal.id, GoalWakeReason.USER_OPEN.name, 1_000L)

        val report = engine(storage, FixedClock(2_000L)).recoverOnStartup()
        assertEquals(listOf(escapedId), report.closedRuns)
        assertEquals("INTERRUPTED", storage.goalRuns.resolve(escapedId).outcome)
        val filter = DiagnosticFilter(owner = goal.correlationId, event = "recovery.run_closed")
        val body = Json.parseToJsonElement(runLog(filter).single().body)
        assertEquals(
            buildJsonObject {
                put("goal", goal.id)
                put("run", escapedId)
                put("outcome", "INTERRUPTED")
            },
            body,
        )
    }

    private fun seedPreDeathState(storage: HelixStorage) {
        storage.sessions.create("session-1", "Running tool", null, null, 900L)
        storage.sessions.create("session-2", "Waiting approval", null, null, 950L)
        storage.sessions.create("session-3", "Done", null, null, 990L)

        storage.advanceTurnTo("turn-1", "session-1", 1_000L, Phase.RUNNING_TOOL, 2)
        storage.seedCall("tc-1", "turn-1", "call-1", "bash", """{"script":"sleep 5"}""", ToolCallState.RUNNING)
        storage.seedCall("tc-2", "turn-1", "call-2", "write", """{"path":"/tmp/a"}""", ToolCallState.PENDING)

        storage.advanceTurnTo("turn-2", "session-2", 1_100L, Phase.RUNNING_TOOL, 1)
        storage.seedCall("tc-3", "turn-2", "call-3", "write", """{"path":"/tmp/b"}""", ToolCallState.AWAITING_APPROVAL)

        storage.advanceTurnTo("turn-3", "session-3", 1_200L, Phase.COMPLETED, 3, 1_500L)
        storage.seedCall("tc-4", "turn-3", "call-4", "read", """{"path":"/tmp/c"}""", ToolCallState.COMPLETED)
        // A terminal turn's COMPLETED call only counts as settled once it carries a VERIFIED
        // result; without one `unsettledUnderTerminalTurns` (correctly) re-opens it as
        // NEEDS_REVIEW. Seed the fully settled shape so this fixture isolates recovery of the
        // still-active turns.
        storage.toolResults.append("result-4", "tc-4", "SUCCEEDED", "read-ok", null)
        storage.toolResults.markVerified(storage.toolResults.resolve("result-4"))

        storage.goals.save(goal("goal-1", GoalState.RUNNING.name, nextCheckpoint = 9_999L, currentWakeMillis = 1_300L))
        storage.goalRuns.open("run-1", "goal-1", GoalWakeReason.USER_OPEN.name, 1_300L)
        storage.goals.save(goal("goal-2", GoalState.PAUSED.name))
    }

    @Test
    fun durableUsageCheckpointSurvivesRestartAndRecoveryDoesNotMintBudget() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dying = isolatedStorage(context, "usage-checkpoint")
        dying.goals.save(goal("goal-usage", GoalState.RUNNING.name))
        dying.goalRuns.open("run-usage", "goal-usage", GoalWakeReason.USER_OPEN.name, 1_000L)
        val ledger = GoalDurableUsageLedger(dying)
        ledger.checkpoint(
            "goal-usage",
            "run-usage",
            GoalDurableUsageLedger.Boundary.MODEL,
            GoalDurableUsageLedger.Delta(modelCalls = 1, tokens = 80, durationMillis = 4_000),
            5_000L,
        )
        ledger.checkpoint(
            "goal-usage",
            "run-usage",
            GoalDurableUsageLedger.Boundary.TOOL,
            GoalDurableUsageLedger.Delta(toolCalls = 1, durationMillis = 1_000),
            6_000L,
        )
        DiagnosticArchives.clear(DiagnosticFilter(owner = dying.goals.resolve("goal-usage").correlationId))
        dying.close()

        val recovered = isolatedStorage(context, "usage-checkpoint")
        engine(recovered, FixedClock(7_000L)).recoverOnStartup()
        val goal = recovered.goals.resolve("goal-usage")
        assertEquals(1, goal.modelCalls)
        assertEquals(1, goal.toolCalls)
        assertEquals(80L, goal.totalTokens)
        assertEquals(5_000L, goal.runTimeMillis)
        assertEquals(0L, goal.currentWakeMillis)
        val run = recovered.goalRuns.resolve("run-usage")
        assertEquals(1, run.modelCalls)
        assertEquals(1, run.toolCalls)
        assertEquals(80L, run.tokens)
        assertEquals(5_000L, run.wakeDurationMillis)
        assertEquals("INTERRUPTED", run.outcome)
    }

    @Test
    fun usageCheckpointDoesNotReintroduceRemovedResourceLimits() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = isolatedStorage(context, "usage-budget")
        storage.goals.save(
            goal("goal-budget", GoalState.RUNNING.name).copy(
                budgets = goal("unused", GoalState.RUNNING.name).budgets.copy(maxGoalRounds = 1),
            ),
        )
        storage.goalRuns.open("run-budget", "goal-budget", GoalWakeReason.USER_OPEN.name, 1_000L)
        GoalDurableUsageLedger(storage).checkpoint(
            "goal-budget",
            "run-budget",
            GoalDurableUsageLedger.Boundary.MODEL,
            GoalDurableUsageLedger.Delta(modelCalls = 1, tokens = 10, durationMillis = 100),
            1_100L,
        )
        val goal = storage.goals.resolve("goal-budget")
        // ADR-GOAL-001 (2026-10-07): resource totals are accounting; Goal rounds limit continuation.
        assertEquals(GoalState.RUNNING.name, goal.state)
        assertNull(goal.finishReason)
        val run = storage.goalRuns.resolve("run-budget")
        assertEquals(1, run.modelCalls)
        assertEquals(10L, run.tokens)
        assertEquals(100L, run.wakeDurationMillis)
        assertNull(run.outcome)
        assertNull(run.endedAt)
        assertEquals(listOf(run), storage.goalRuns.listOpenByGoal(goal.id))
    }

    @Test
    fun usageBeyondRemovedLimitSurvivesReopenAndRecoveryOnlyClosesOnce() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = isolatedStorage(context, "exhausted-reopen")
        val seeded = goal("exhausted", GoalState.RUNNING.name)
        storage.goals.save(seeded.copy(budgets = seeded.budgets.copy(maxGoalRounds = 1)))
        storage.goalRuns.open("exhausted-run", seeded.id, GoalWakeReason.USER_OPEN.name, 1_000L)
        GoalDurableUsageLedger(storage).checkpoint(
            seeded.id,
            "exhausted-run",
            GoalDurableUsageLedger.Boundary.MODEL,
            GoalDurableUsageLedger.Delta(modelCalls = 1, tokens = 7, durationMillis = 100),
            500L, // Wall-clock rollback does not erase usage or reverse the run timestamps.
        )
        storage.close()
        val reopened = isolatedStorage(context, "exhausted-reopen")
        val before = reopened.goalRuns.resolve("exhausted-run")
        assertNull(before.outcome)
        val first = engine(reopened, FixedClock(999_999L)).recoverOnStartup()
        assertEquals(listOf("exhausted-run"), first.closedRuns)
        val recovered = reopened.goalRuns.resolve("exhausted-run")
        val auditCount = runLog(DiagnosticFilter(owner = seeded.correlationId, source = "recovery")).size
        repeat(2) {
            val report = engine(reopened, FixedClock(999_999L)).recoverOnStartup()
            assertTrue(report.closedRuns.isEmpty())
            assertTrue(report.parkedGoals.isEmpty())
        }
        assertEquals(recovered, reopened.goalRuns.resolve("exhausted-run"))
        assertEquals("INTERRUPTED", recovered.outcome)
        assertEquals(999_999L, recovered.endedAt)
        assertEquals(100L, recovered.wakeDurationMillis)
        assertEquals(7L, recovered.tokens)
        assertEquals(before.modelCalls, recovered.modelCalls)
        assertEquals(auditCount, runLog(DiagnosticFilter(owner = seeded.correlationId, source = "recovery")).size)
        assertEquals(GoalState.PAUSED.name, reopened.goals.resolve(seeded.id).state)
    }

    @Test
    fun removedDurationLimitsDoNotStopGoalButUsageIsPersisted() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = isolatedStorage(context, "duration-priority")
        val seeded = goal("duration", GoalState.RUNNING.name)
        storage.goals.save(
            seeded.copy(budgets = seeded.budgets.copy(maxGoalRounds = 1)),
        )
        storage.goalRuns.open("duration-run", seeded.id, GoalWakeReason.USER_OPEN.name, 1_000L)
        GoalDurableUsageLedger(storage).checkpoint(
            seeded.id,
            "duration-run",
            GoalDurableUsageLedger.Boundary.HEARTBEAT,
            GoalDurableUsageLedger.Delta(durationMillis = 100),
            1_100L,
        )
        assertNull(storage.goalRuns.resolve("duration-run").outcome)
        assertNull(storage.goals.resolve(seeded.id).finishReason)
        assertEquals(GoalState.RUNNING.name, storage.goals.resolve(seeded.id).state)
        assertEquals(100L, storage.goals.resolve(seeded.id).runTimeMillis)
        assertEquals(100L, storage.goalRuns.resolve("duration-run").wakeDurationMillis)
    }

    @Test
    fun checkpointRejectsOversizedIntervalsAndClosedRuns() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = isolatedStorage(context, "usage-guards")
        storage.goals.save(goal("goal-guards", GoalState.RUNNING.name))
        val run = storage.goalRuns.open("run-guards", "goal-guards", GoalWakeReason.USER_OPEN.name, 1_000L)
        val ledger = GoalDurableUsageLedger(storage)
        assertThrows(IllegalArgumentException::class.java) {
            ledger.checkpoint(
                "goal-guards",
                "run-guards",
                GoalDurableUsageLedger.Boundary.HEARTBEAT,
                GoalDurableUsageLedger.Delta(durationMillis = GoalDurableUsageLedger.MAX_UNACCOUNTED_MILLIS + 1),
                2_000L,
            )
        }
        storage.goalRuns.finish(run, "INTERRUPTED", 2_000L, 0, 0, 0, 0)
        assertThrows(IllegalArgumentException::class.java) {
            ledger.checkpoint(
                "goal-guards",
                "run-guards",
                GoalDurableUsageLedger.Boundary.HEARTBEAT,
                GoalDurableUsageLedger.Delta(durationMillis = 1),
                2_001L,
            )
        }
    }

    /** Builds recovery fixtures through the same legal Turn edges production must use. */
    private fun HelixStorage.advanceTurnTo(
        turnId: String,
        sessionId: String,
        startedAt: Long,
        target: Phase,
        stepCount: Int,
        endedAt: Long? = null,
    ) {
        var turn = turns.start(turnId, sessionId, startedAt)
        val path =
            when (target) {
                Phase.RUNNING_TOOL -> {
                    listOf(Phase.BUILDING_CONTEXT, Phase.WAITING_MODEL, Phase.RECEIVING_MODEL, Phase.RUNNING_TOOL)
                }

                Phase.COMPLETED -> {
                    listOf(Phase.BUILDING_CONTEXT, Phase.WAITING_MODEL, Phase.RECEIVING_MODEL, Phase.COMPLETED)
                }

                else -> {
                    error("unsupported recovery fixture target: $target")
                }
            }
        path.forEach { state ->
            val terminalAt = if (state == target) endedAt else null
            val step = if (state == Phase.BUILDING_CONTEXT || state == Phase.WAITING_MODEL) 0 else stepCount
            turn = turns.updateState(turn, state, step, terminalAt, null)
        }
    }

    private fun goal(
        id: String,
        state: String,
        nextCheckpoint: Long? = null,
        currentWakeMillis: Long = 0L,
    ) = StoredGoal(
        id = id,
        objective = "Persisted goal $id",
        criteria = emptyList(),
        budgets =
            GoalBudgets(maxGoalRounds = 256),
        state = state,
        planId = null,
        planHash = null,
        nextCheckpoint = nextCheckpoint,
        correlationId = "corr-$id",
        runCount = 1,
        modelCalls = 0,
        toolCalls = 0,
        totalTokens = 0L,
        runTimeMillis = 0L,
        currentWakeMillis = currentWakeMillis,
        lastWakeReason = GoalWakeReason.USER_OPEN.name,
        error = null,
        finishReason = null,
    )

    private fun HelixStorage.seedCall(
        id: String,
        turnId: String,
        callId: String,
        name: String,
        argsJson: String,
        state: ToolCallState,
    ) {
        toolCalls.append(id, turnId, callId, name, "1", argsJson, state.name)
    }

    private fun engine(
        storage: HelixStorage,
        clock: Clock,
    ) = createRoomTurnEngine(
        storage,
        clock,
        { UUID.randomUUID().toString() },
    )

    private fun isolatedStorage(
        context: Context,
        suffix: String,
    ): HelixStorage =
        HelixStorage
            .open(
                context,
                "recovery-test-$suffix-$runId.db",
                File(context.filesDir, "helix-content-recovery-$suffix-$runId"),
            ).also(openedStorages::add)
}

private class FixedClock(
    private val millis: Long,
) : Clock {
    override fun now(): Instant = Instant.ofEpochMilli(millis)
}
