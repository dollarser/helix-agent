package com.hilex.app.chat

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.helix.core.model.AgentMode
import com.hilex.app.MainActivity
import com.hilex.app.ui.ASYNC_UI_TIMEOUT_MILLIS
import com.hilex.app.ui.container
import com.hilex.app.ui.resetDeterministicUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test

class SessionRunControlDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun asynchronousOpenCannotOverwriteANewerCommittedMode() =
        runBlocking {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val session = requireNotNull(chat.screen.value.openSessionId)
            assertEquals(session, chat.materializeDraftSession(session))
            try {
                repeat(250) { iteration ->
                    val expected = if (iteration % 2 == 0) AgentMode.ACT else AgentMode.PLAN
                    chat.openSession(session)
                    org.junit.Assert.assertTrue(chat.setModeFromComposer(session, expected))
                    withTimeout(5_000) { chat.runControl.first { it.mode == expected } }
                    delay(50) // Let the independently launched open/load coroutine finish its publication.
                    assertEquals(
                        "Open publication replaced committed mode at $iteration",
                        expected,
                        chat.runControl.value.mode,
                    )
                }
            } finally {
                chat.closeSession()
                container.storage.deleteSessionPermanently(session)
            }
        }

    @Test
    fun sessionRunControlIsolatedAndDefaultsOnlySeedNewSessions() =
        runBlocking {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val defaults = container.runControlStore
            val original = defaults.current

            try {
                defaults.setMode(AgentMode.CHAT)

                val first = requireNotNull(chat.screen.value.openSessionId)
                org.junit.Assert.assertFalse(chat.setModeFromComposer("not-the-open-session", AgentMode.GOAL))
                org.junit.Assert.assertTrue(chat.setModeFromComposer(first, AgentMode.PLAN))
                compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { chat.runControl.value.mode == AgentMode.PLAN }
                assertEquals(first, chat.materializeDraftSession(first))

                chat.newUnassignedDraft()
                compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                    chat.screen.value.isDraft && chat.screen.value.openSessionId != first
                }
                val second = requireNotNull(chat.screen.value.openSessionId)
                assertEquals(AgentMode.ACT, chat.runControl.value.mode)
                chat.setMode(AgentMode.ACT)
                assertEquals(second, chat.materializeDraftSession(second))

                chat.openSession(first)
                compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                    chat.screen.value.openSessionId == first && chat.runControl.value.mode == AgentMode.PLAN
                }

                chat.openSession(second)
                compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                    chat.screen.value.openSessionId == second && chat.runControl.value.mode == AgentMode.ACT
                }

                defaults.setMode(AgentMode.GOAL)
                chat.openSession(first)
                compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                    chat.screen.value.openSessionId == first && chat.runControl.value.mode == AgentMode.PLAN
                }

                chat.newUnassignedDraft()
                compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                    chat.screen.value.isDraft && chat.screen.value.openSessionId != first &&
                        chat.screen.value.openSessionId != second
                }
                assertNotEquals(first, chat.screen.value.openSessionId)
                assertEquals(AgentMode.ACT, chat.runControl.value.mode)
            } finally {
                defaults.setMode(original.mode)
                defaults.setReasoning(original.reasoning)
                defaults.setChatToolsEnabled(original.chatToolsEnabled)
                defaults.setBudgets(original.budgets)
                defaults.setGoalBudgets(original.goalBudgets)
            }
        }
}
