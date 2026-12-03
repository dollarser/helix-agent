package com.hilex.app.proot

import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.helix.core.model.SessionPermissionMode
import com.helix.core.model.ToolCallState
import com.helix.core.model.ToolDispatchOutcome
import com.helix.core.model.TurnState
import com.helix.runtime.proot.app.ProotRuntimeInstaller
import com.helix.runtime.proot.client.DetachedJobClient
import com.helix.runtime.proot.core.LinuxProcessStat
import com.helix.runtime.proot.ipc.ProotJobState
import com.helix.tools.framework.ExecutionOwnership
import com.hilex.app.HelixApplication
import com.hilex.app.chat.SessionFork
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Properties

class DetachedJobSessionDeletionDeviceTest {
    private val app get() = ApplicationProvider.getApplicationContext<HelixApplication>()

    @Test fun deletingCompletedTurnStopsOnlyItsSessionsDetachedProcess() {
        DetachedJobJourneyFixture(app).use { target ->
            DetachedJobJourneyFixture(app).use { peer ->
                val targetProcess = startProcess(target)
                completeTurn(target)
                val peerProcess = startProcess(peer)
                completeTurn(peer)
                val peerBinding = ProotJobBindingStore(peer.storage).resolveDetached(peer.id, peer.id)
                assertTrue(targetProcess.isAlive())
                assertTrue(peerProcess.isAlive())
                val result = target.container.privacyDeletionService.deleteSession(target.id)
                assertEquals("session:${target.id}", result.subject)
                assertNull(target.storage.sessions.find(target.id))
                assertNull(target.storage.turns.find(target.id))
                assertTrue(
                    target.storage.toolCalls
                        .listByTurn(target.id)
                        .isEmpty(),
                )
                assertTrue("Original PRoot PID ${targetProcess.pid} survived deletion", !targetProcess.isAlive())
                assertNotNull(peer.storage.sessions.find(peer.id))
                assertEquals(
                    "COMPLETED",
                    peer.storage.turns
                        .resolve(peer.id)
                        .state,
                )
                assertEquals(ProotJobState.RUNNING, DetachedJobClient(app).query(peerBinding).record?.state)
                assertTrue(peerProcess.isAlive())
            }
        }
    }

    @Test fun forkCannotObserveOrCancelItsParentsRunningJob() {
        DetachedJobJourneyFixture(app).use { f ->
            val process = startProcess(f)
            completeTurn(f)
            val branch = "fork-${f.id}"
            val message = f.storage.messages.append("msg-${f.id}", f.id, null, "USER", "TEXT", f.id)
            SessionFork(f.storage).create(f.id, message.id, branch, "Branch", System.currentTimeMillis())
            try {
                f.permission(SessionPermissionMode.FULL_ACCESS, branch)
                val now = System.currentTimeMillis()
                f.storage.turns.start(branch, branch, now)
                val args = JsonObject(mapOf("originalCallId" to JsonPrimitive(f.id)))
                assertForeignLiveControlsRejected(f, branch, args)
                val binding = ProotJobBindingStore(f.storage).resolveDetached(f.id, f.id)
                assertEquals(ProotJobState.RUNNING, DetachedJobClient(app).query(binding).record?.state)
                assertTrue(process.isAlive())
                val turn = "control-${f.id}"
                f.storage.turns.start(turn, f.id, now)
                val cancel = f.dispatch(f.id, turn, turn, DetachedJobTools.CANCEL, args)
                assertTrue(cancel.toString(), cancel is ToolDispatchOutcome.Succeeded)
                val record = f.awaitTerminal()
                assertEquals(binding.executionId, record.executionId)
                assertEquals(binding.jobId, record.jobId)
                assertEquals(ProotJobState.CANCELLED, record.state)
                assertTrue(!process.isAlive())
                val collect = DetachedJobTools.COLLECT
                assertForeignRejected(f.dispatch(branch, branch, "$branch-$collect", collect, args))
            } finally {
                f.storage.sessions.archive(branch, System.currentTimeMillis())
            }
        }
    }

    private fun assertForeignLiveControlsRejected(
        f: DetachedJobJourneyFixture,
        branch: String,
        args: JsonObject,
    ) {
        val await = JsonObject(mapOf("handles" to JsonArray(listOf(JsonPrimitive(f.id)))))
        for (tool in listOf(DetachedJobTools.STATUS, DetachedJobTools.AWAIT, DetachedJobTools.CANCEL)) {
            val input = if (tool == DetachedJobTools.AWAIT) await else args
            assertForeignRejected(f.dispatch(branch, branch, "$branch-$tool", tool, input))
        }
    }

    private fun assertForeignRejected(outcome: ToolDispatchOutcome) {
        assertTrue(outcome.toString(), outcome is ToolDispatchOutcome.ExecutionFailed)
        val failure = outcome as ToolDispatchOutcome.ExecutionFailed
        assertTrue(failure.detail, failure.detail.startsWith("JOB_HANDLE_INVALID:"))
        assertTrue(failure.sideEffectFree)
    }

    @Test fun activeTurnBlocksDeletionBeforeItsProcessIsStopped() {
        DetachedJobJourneyFixture(app).use { target ->
            val process = startProcess(target)
            val error =
                assertThrows(
                    IllegalStateException::class.java,
                ) { target.container.privacyDeletionService.deleteSession(target.id) }
            assertEquals("SESSION_ACTIVE_STOP_REQUIRED", error.message)
            assertNotNull(target.storage.sessions.find(target.id))
            assertTrue(process.isAlive())
            val binding = ProotJobBindingStore(target.storage).resolveDetached(target.id, target.id)
            assertEquals(ProotJobState.RUNNING, DetachedJobClient(app).query(binding).record?.state)
        }
    }

    @Test fun busyCleanupRetainsSessionAndOriginalJobForRetry() {
        DetachedJobJourneyFixture(app).use { target ->
            val process = startProcess(target)
            completeTurn(target)
            val binding = ProotJobBindingStore(target.storage).resolveDetached(target.id, target.id)
            val ownership = requireNotNull(target.container.executionOwnership)
            val owner = ExecutionOwnership.Owner(binding.executionId, binding.jobId)
            requireNotNull(ownership.acquireReconciliation(owner)).use {
                assertThrows(
                    IllegalStateException::class.java,
                ) { target.container.privacyDeletionService.deleteSession(target.id) }
                assertNotNull(target.storage.sessions.find(target.id))
                assertEquals(binding, ProotJobBindingStore(target.storage).resolveDetached(target.id, target.id))
                assertTrue(process.isAlive())
            }
            target.container.privacyDeletionService.deleteSession(target.id)
            assertNull(target.storage.sessions.find(target.id))
            assertTrue(!process.isAlive())
        }
    }

    private fun startProcess(f: DetachedJobJourneyFixture): LinuxProcessStat {
        f.start("exec sleep 120")
        assertTrue(
            f.storage.goalControls
                .bySession(f.id)
                .isEmpty(),
        )
        val binding = ProotJobBindingStore(f.storage).resolveDetached(f.id, f.id)
        val marker = File(ProotRuntimeInstaller.runtimeRoot(app), "jobs/${binding.jobId}/proc.txt")
        val until = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < until) {
            readProcess(marker)?.let { return it }
            SystemClock.sleep(50)
        }
        error("Job ${binding.jobId} never published a live PID and start time")
    }

    private fun readProcess(marker: File): LinuxProcessStat? {
        if (!marker.isFile) return null
        val facts = Properties().apply { marker.inputStream().use { load(it) } }
        return facts.getProperty("pid")?.toIntOrNull()?.let { pid ->
            LinuxProcessStat
                .parse(File("/proc/$pid/stat").readText())
                .takeIf { it.startTicks == facts.getProperty("startTicks")?.toLongOrNull() }
        }
    }

    private fun LinuxProcessStat.isAlive(): Boolean {
        val stat = File("/proc/$pid/stat")
        return stat.exists() && LinuxProcessStat.parse(stat.readText()).startTicks == startTicks
    }

    private fun completeTurn(f: DetachedJobJourneyFixture) {
        f.storage.toolCalls.updateState(
            f.storage.toolCalls
                .listByTurn(f.id)
                .single(),
            ToolCallState.COMPLETED,
        )
        var turn = f.storage.turns.resolve(f.id)
        for (state in listOf(TurnState.BUILDING_CONTEXT, TurnState.WAITING_MODEL, TurnState.RECEIVING_MODEL)) {
            turn = f.storage.turns.updateState(turn, state, 0, null, null)
        }
        f.storage.turns.updateState(turn, TurnState.COMPLETED, 0, System.currentTimeMillis(), null)
    }
}
