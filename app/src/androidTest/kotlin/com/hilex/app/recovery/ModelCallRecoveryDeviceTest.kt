package com.hilex.app.recovery

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.audit.runLog
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.infrastructure.agent.TurnRecovery
import com.hilex.core.model.SystemClock
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ModelCallRecoveryDeviceTest {
    @Test fun recoveryClosesActiveAndPreviouslyOrphanedModelCallsWithoutChangingKnownUsage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "model-call-recovery-${UUID.randomUUID()}.db"
        val content = File(context.cacheDir, name)
        val storage = HelixStorage.open(context, name, content)
        try {
            storage.sessions.create("session", "Model recovery fixture", null, null, 1)
            val old = storage.turns.start("old", "session", 1)
            storage.turns.updateState(old, TurnState.INTERRUPTED, 0, 2, null)
            storage.turns.start("active", "session", 1)
            listOf("old", "active").forEach { turn ->
                val call = storage.modelCalls.append("running-$turn", turn, "fixture", "RUNNING")
                storage.modelCalls.update(call, "RUNNING", "{}", "known-request")
                storage.modelCalls.append("completed-$turn", turn, "fixture", "COMPLETED")
            }
            val completed = storage.modelCalls.resolve("completed-active")
            val recovery = TurnRecovery(storage, SystemClock())
            val filter = DiagnosticFilter(owner = "process-recovery", event = "recovery.model_calls_interrupted")
            val baseline = runLog(filter)
            recovery.recover()
            listOf("old", "active").forEach { turn ->
                val call = storage.modelCalls.resolve("running-$turn")
                assertEquals("INTERRUPTED", call.state)
                assertEquals("{}", call.usage)
                assertEquals("known-request", call.requestId)
            }
            assertEquals(completed, storage.modelCalls.resolve("completed-active"))
            val observations = runLog(filter)
            assertEquals(baseline.size + 1, observations.size)
            val countBody = """{"count":2}"""
            assertEquals(baseline.count { it.body == countBody } + 1, observations.count { it.body == countBody })
            val settled = listOf("old", "active").associateWith(storage.modelCalls::listByTurn)
            recovery.recover()
            assertEquals(settled, settled.keys.associateWith(storage.modelCalls::listByTurn))
            assertEquals(observations, runLog(filter))
        } finally {
            storage.close()
            context.deleteDatabase(name)
            content.deleteRecursively()
        }
    }
}
