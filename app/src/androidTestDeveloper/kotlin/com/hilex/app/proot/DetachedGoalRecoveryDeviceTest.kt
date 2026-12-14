package com.hilex.app.proot

import android.os.Process
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.provider.ScriptedTaskModelServer
import com.hilex.app.ui.resetDeterministicUiState
import com.hilex.core.model.AgentMode
import com.hilex.core.model.GoalBudgets
import com.hilex.runtime.proot.client.DetachedJobClient
import com.hilex.runtime.proot.ipc.DetachedJobBinding
import com.hilex.runtime.proot.ipc.ProotJobState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Properties

/** Host runner executes setup (real process death) then verify in a newly created process. */
class DetachedGoalRecoveryDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val marker get() = File(app.noBackupFilesDir, "detached-goal-recovery.properties")

    @Test fun originalJobSurvivesHostDeathWithoutReplayOrDoubleCharge() =
        runBlocking {
            val phase = InstrumentationRegistry.getArguments().getString("recoveryPhase")
            assumeTrue("Requires the owned two-phase recovery runner", phase != null)
            kotlinx.coroutines.withTimeout(30_000) { app.runtimeRecoveryReady.await() }
            when (phase) {
                "setup", "setup-running" -> setup(phase == "setup-running")
                "prepare-running" -> prepareOrdinaryGoal()
                "verify", "verify-running" -> verify(phase == "verify-running")
                else -> error("Unknown recovery phase: $phase")
            }
        }

    private suspend fun setup(running: Boolean) {
        compose.resetDeterministicUiState()
        ScriptedTaskModelServer().use { server ->
            server.start()
            val f = DetachedGoalFixture(app, server)
            f.prepare()
            compose.waitUntil(10_000) { f.container.chatService.screen.value.openSessionId == f.session }
            f.submit(
                collectInModel = false,
                script = "sleep ${if (running) 12 else 1}; printf goal-result >> result.txt",
            )
            compose.waitUntil(30_000) {
                f.storage.turns
                    .resolve(f.turn)
                    .state == "COMPLETED"
            }
            if (!running) f.originalResult()
            val job = DetachedJobDashboard.read(f.storage).single { it.sessionId == f.session }
            val binding = ProotJobBindingStore(f.storage).resolveDetached(f.session, job.callId)
            val record = requireNotNull(DetachedJobClient(app).query(binding).record)
            if (running) assertEquals(ProotJobState.RUNNING, record.state)
            val facts =
                Properties().apply {
                    setProperty("session", f.session)
                    setProperty("goal", f.goal)
                    setProperty("turn", f.turn)
                    setProperty("call", job.callId)
                    setProperty("job", binding.jobId)
                    setProperty("lease", "proot-lease-${binding.executionId}")
                    setProperty("output", f.output.relativeTo(app.filesDir).path)
                    setProperty("commit", record.terminalCommit.orEmpty())
                }
            marker.outputStream().use {
                facts.store(it, "Synthetic recovery fixture")
                it.fd.sync()
            }
            File(app.noBackupFilesDir, "recovery-device-pid").outputStream().use {
                it.write(Process.myPid().toString().toByteArray())
                it.fd.sync()
            }
            if (running) assertFalse(f.output.exists()) else assertEquals("goal-result", f.output.readText())
            Process.killProcess(Process.myPid())
            error("Setup must terminate the original process")
        }
    }

    private suspend fun prepareOrdinaryGoal() {
        compose.resetDeterministicUiState()
        ScriptedTaskModelServer().use { server ->
            server.start()
            val f = DetachedGoalFixture(app, server)
            f.prepare()
            val chat = f.container.chatService
            compose.waitUntil(10_000) { chat.screen.value.openSessionId == f.session }
            val goal = chat.createGoal("Produce the original Job result", emptyList(), GoalBudgets(maxGoalRounds = 256))
            chat.setMode(AgentMode.GOAL)
            compose.waitUntil(10_000) { chat.runControl.value.mode == AgentMode.GOAL }
            assertTrue(chat.goalSummaries().single { it.id == goal }.canContinue)
            assertTrue(
                f.storage.turns
                    .listBySession(f.session)
                    .isEmpty(),
            )
            assertTrue(
                f.storage.goalRuns
                    .listByGoal(goal)
                    .isEmpty(),
            )
            val facts =
                Properties().apply {
                    setProperty("port", server.port.toString())
                    setProperty("session", f.session)
                    setProperty("goal", goal)
                    setProperty(
                        "output",
                        f.output.canonicalFile
                            .relativeTo(app.filesDir.canonicalFile)
                            .path,
                    )
                }
            marker.outputStream().use {
                facts.store(it, "Ordinary Goal process fixture")
                it.fd.sync()
            }
        }
    }

    private fun bindHostObservation(facts: Properties) {
        val args = InstrumentationRegistry.getArguments()
        val originalPid = requireNotNull(args.getString("originalMainPid")).toInt()
        val runtimePid = requireNotNull(args.getString("survivingRuntimePid")).toInt()
        require(originalPid > 0 && runtimePid > 0 && originalPid != runtimePid)
        assertNotEquals(originalPid, Process.myPid())
        val storage = app.appContainer.storage
        val session = facts.getProperty("session")
        val turn = storage.turns.listBySession(session).single()
        assertEquals("COMPLETED", turn.state)
        val run = storage.goalRuns.listByGoal(facts.getProperty("goal")).single()
        assertEquals(run.id, requireNotNull(storage.goalTurnBindings.byTurn(turn.id)).runId)
        val calls = storage.toolCalls.listByTurn(turn.id)
        assertEquals(
            listOf("tools_search", LinuxRunTool.NAME, "goal_get", "goal_update").sorted(),
            calls.map { it.name }.sorted(),
        )
        val call = calls.single { it.name == LinuxRunTool.NAME }
        val binding = ProotJobBindingStore(storage).resolveDetached(session, call.callId)
        assertEquals(turn.id, binding.turnId)
        assertEquals(requireNotNull(args.getString("originalJobId")), binding.jobId)
        val commit = requireNotNull(args.getString("terminalCommit")).also { require(it.isNotBlank()) }
        facts.setProperty("commit", commit)
        facts.setProperty("turn", turn.id)
        facts.setProperty("call", call.callId)
        facts.setProperty("lease", "proot-lease-${binding.executionId}")
        facts.setProperty("job", binding.jobId)
    }

    private suspend fun verify(ordinary: Boolean) {
        val facts = Properties().apply { marker.inputStream().use { load(it) } }
        if (ordinary) {
            bindHostObservation(facts)
        } else {
            val oldPid = File(app.noBackupFilesDir, "recovery-device-pid").readText().toInt()
            assertNotEquals(oldPid, Process.myPid())
        }
        val container = app.appContainer
        val storage = container.storage
        val session = facts.getProperty("session")
        val goal = facts.getProperty("goal")
        val run = storage.goalRuns.listByGoal(goal).single()
        val lease = requireNotNull(storage.goalUsageReservations.byId(facts.getProperty("lease")))
        assertEquals(run.id, lease.runId)
        assertNotNull(run.endedAt)
        assertEquals("INTERRUPTED", lease.state)
        val parkedGoal = storage.goals.resolve(goal)
        assertEquals("PAUSED", parkedGoal.state)
        assertNotNull(ExecutionOwnershipStore(File(app.filesDir, "execution-admission/owner")).read())
        val binding = ProotJobBindingStore(storage).resolveDetached(session, facts.getProperty("call"))
        verifyOriginalResult(facts, binding)
        val job = DetachedJobDashboard.read(storage).single { it.callId == binding.toolCallId }
        assertTrue(job.settlementPending)
        repeat(2) { collect(job) }
        assertEquals(parkedGoal.totalTokens, storage.goals.resolve(goal).totalTokens)
        assertEquals(parkedGoal.runTimeMillis, storage.goals.resolve(goal).runTimeMillis)
        assertEquals(run, storage.goalRuns.resolve(run.id))
        assertEquals(lease, storage.goalUsageReservations.byId(lease.id))
        assertEquals(1, storage.turns.listBySession(session).size)
        assertEquals(4, storage.toolCalls.listByTurn(facts.getProperty("turn")).size)
        val output = File(app.filesDir, facts.getProperty("output"))
        assertEquals("goal-result", output.readText())
        assertFalse(DetachedJobDashboard.read(storage).single { it.callId == job.callId }.settlementPending)
        storage.sessions
            .resolve(session)
            .providerId
            ?.let { container.providerService.delete(it) }
        storage.sessions.archive(session, System.currentTimeMillis())
        output.delete()
        marker.delete()
    }

    private fun collect(job: BackgroundJobUi) {
        val dashboard = app.appContainer.taskDashboard
        dashboard.performBackgroundJobAction(job, BackgroundJobAction.COLLECT)
        compose.waitUntil(30_000) {
            val action = dashboard.jobActionState.value
            action?.callId == job.callId && !action.busy
        }
        assertEquals(BackgroundJobActionOutcome.SETTLED, dashboard.jobActionState.value?.outcome)
    }

    private fun verifyOriginalResult(
        facts: Properties,
        binding: DetachedJobBinding,
    ) {
        val client = DetachedJobClient(app)
        compose.waitUntil(30_000) {
            client
                .query(binding)
                .record
                ?.state
                ?.isTerminal == true
        }
        val record = requireNotNull(client.query(binding).record)
        assertEquals(facts.getProperty("job"), record.jobId)
        assertEquals(binding.executionId, record.executionId)
        assertEquals(ProotJobState.SUCCEEDED, record.state)
        val priorCommit = facts.getProperty("commit")
        if (priorCommit.isNotEmpty()) assertEquals(priorCommit, record.terminalCommit)
    }
}
