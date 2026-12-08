package com.hilex.app.test

import android.os.SystemClock
import com.hilex.app.diagnostics.DiagnosticArchives
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.infrastructure.agent.TurnRuntimeRecordCodec
import com.hilex.core.model.AgentMode
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.TurnEntity
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Process recovery may inspect once in Plan mode; it must never replay the original turn. */
internal fun assertReadOnlyRecoverySuccessors(
    storage: HelixStorage,
    parent: TurnEntity,
) {
    val successors = storage.turns.listBySession(parent.sessionId).filter { it.id != parent.id }
    assertTrue("At most one recovery inspection is admitted", successors.size <= 1)
    successors.forEach { child ->
        assertEquals("auto-recovery:${parent.id}", child.clientRequestId)
        assertEquals(parent.id, child.recoveryFromTurnId)
        val snapshot = TurnRuntimeRecordCodec.decode(storage.turnRuntimeRecords.resolve(child.id))
        assertEquals(AgentMode.PLAN, snapshot.control.mode)
    }
}

/** The archive observation is published after the Room transaction, not atomically with the turn. */
internal fun assertInterruptedTurnLog(
    turnId: String,
    uncertainCalls: List<String>,
) {
    val filter = DiagnosticFilter(event = "recovery.turn_interrupted", turnId = turnId)
    val deadline = SystemClock.elapsedRealtime() + 15_000
    val reports = mutableListOf<JSONObject>()
    while (reports.isEmpty()) {
        val gaps =
            DiagnosticArchives.export(filter) { line ->
                reports.add(JSONObject(JSONObject(line).getString("body")))
            }
        assertTrue("Unreadable recovery log range for $turnId: $gaps", gaps.isEmpty())
        if (reports.isEmpty()) {
            assertTrue("No interruption observation for $turnId", SystemClock.elapsedRealtime() < deadline)
            SystemClock.sleep(50)
        }
    }
    val report = reports.single()
    assertEquals(turnId, report.getString("turn"))
    val calls = report.getJSONArray("uncertainToolCalls")
    assertEquals(uncertainCalls, (0 until calls.length()).map(calls::getString))
}
