package com.hilex.app.eval

import com.hilex.core.agent.GoalBudgetDefaults
import com.hilex.core.model.AgentMode
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.model.TurnBudgets
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.repository.SessionRunControlRecord
import com.hilex.feature.conversation.application.ChatService
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** Seed only the owned synthetic session; this model fixture does not test composer command scheduling. */
internal suspend fun configureOwnedModelSession(
    storage: HelixStorage,
    chat: ChatService,
    session: String,
    mode: AgentMode,
    budgets: TurnBudgets = TurnBudgets(4096),
    timing: (String, Long) -> Unit = { _, _ -> },
) {
    val seedStarted = android.os.SystemClock.elapsedRealtime()
    val record = SessionRunControlRecord(mode, true, budgets, ReasoningEffort.OFF, GoalBudgetDefaults.VALUE)
    storage.sessionRunControls.setForSession(session, record, System.currentTimeMillis())
    timing("run_control_persist_ms", android.os.SystemClock.elapsedRealtime() - seedStarted)
    val switchStarted = android.os.SystemClock.elapsedRealtime()
    chat.openSession(session)
    withTimeout(10_000) {
        while (true) {
            val screenReady = chat.screen.value.openSessionId == session && !chat.screen.value.preparingDraft
            val controlReady = chat.runControl.value.mode == mode && chat.runControl.value.budgets == record.budgets
            if (screenReady && controlReady) break
            delay(20)
        }
    }
    check(storage.sessionRunControls.forSession(session) == record)
    timing("session_switch_ready_ms", android.os.SystemClock.elapsedRealtime() - switchStarted)
}
