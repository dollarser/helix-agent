package com.hilex.app.ui

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.hilex.app.MainActivity
import com.hilex.app.R
import com.hilex.app.provider.LoopbackModelServer
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.sendTestMessage
import com.hilex.core.model.AgentMode
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.TurnBudgets
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import com.hilex.feature.conversation.R as ConversationR
import com.hilex.ui.shared.R as SharedR

class ChatStopProgressDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun stopButtonClosesTheHeldStreamAndShowsDurableStoppedState() = exercise(retry = false)

    @Test fun failedStreamWaitsForExplicitRetryAndCreatesOnlyOneNewTurn() = exercise(retry = true)

    @Test fun failedTerminalGoalDoesNotOfferAnUnavailableRetry() = exercise(retry = true, goalRetry = true)

    private fun exercise(
        retry: Boolean,
        goalRetry: Boolean = false,
    ) = runBlocking {
        compose.resetDeterministicUiState()
        prepareChatLayoutLanguage(compose)
        val container = compose.container()
        val chat = container.chatService
        val storage = container.storage
        val previous = chat.runControl.value
        LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
            server.start()
            val provider = createProvider(server.port)
            val session = chat.createSession("UI stop progress fixture", provider, "fixture-model-a")
            val goal =
                chat.createGoal(
                    "UI stop progress",
                    listOf("Verified output"),
                    GoalBudgets(maxGoalRounds = 256),
                )
            try {
                chat.openSession(session)
                compose.waitUntil(10_000) { chat.screen.value.openSessionId == session }
                chat.setMode(if (retry && !goalRetry) AgentMode.CHAT else AgentMode.GOAL)
                chat.setTurnBudgets(TurnBudgets(maxOutputTokens = 128))
                awaitConfiguration(session, if (retry && !goalRetry) AgentMode.CHAT else AgentMode.GOAL)
                compose.navigateTo("sessions")
                compose.waitUntil(10_000) { chat.screen.value.openSessionId == session }
                verifyEmptyConversation(!(retry && !goalRetry), session)
                server.holdChatStreams.set(true)
                if (retry && !goalRetry) {
                    chat.sendTestMessage("Reply briefly.")
                } else {
                    chat.continueGoal(goal, "Reply briefly.")
                }
                compose.waitUntil(10_000) { server.heldStreams.get() == 1 }
                compose.onNodeWithTag("chat-message-user").assertIsDisplayed()
                assertTrue(
                    chat.screen.value.messages
                        .any { it.role == "user" },
                )
                assertLiveProgress(requireNotNull(chat.screen.value.activeTurn).id)
                compose.onNodeWithTag("chat-empty-hint").assertDoesNotExist()
                captureChatLayout(compose.activity, "running")
                when {
                    goalRetry -> verifyUnavailableGoalRetry(server, session)
                    retry -> verifyExplicitRetry(server, session)
                    else -> verifyStop(server, goal, session)
                }
            } finally {
                chat.stop()
                compose.waitUntil(10_000) { !chat.screen.value.isSending }
                chat.closeSession()
                chat.setMode(previous.mode)
                chat.setTurnBudgets(previous.budgets)
                container.privacyDeletionService.deleteGoal(goal)
                storage.sessions.archive(session, System.currentTimeMillis())
                container.providerService.delete(provider)
                prepareChatLayoutLanguage(compose, restore = true)
            }
        }
    }

    private fun assertLiveProgress(turnId: String) {
        compose.onNodeWithTag("live-process-$turnId").assertIsDisplayed()
        compose.onNodeWithTag("chat-turn-progress").assertDoesNotExist()
    }

    private fun awaitConfiguration(
        session: String,
        mode: AgentMode,
    ) {
        val container = compose.container()
        compose.waitUntil(10_000) {
            container.storage.sessionRunControls.forSession(session)?.let {
                it.mode == mode && it.budgets == TurnBudgets(maxOutputTokens = 128)
            } == true && container.chatService.runControl.value.mode == mode
        }
    }

    private fun verifyEmptyConversation(
        goalMode: Boolean,
        session: String,
    ) {
        val resource =
            if (goalMode) {
                ConversationR.string.chat_empty_goal
            } else {
                ConversationR.string.chat_empty_conversation
            }
        verifyCompactChatSettings(compose)
        captureChatLayout(compose.activity, if (goalMode) "empty-goal" else "empty-chat")
        compose
            .onNodeWithTag(
                "chat-empty-hint",
            ).assertTextEquals(compose.activity.getString(resource))
            .assertIsDisplayed()
        compose
            .onNodeWithTag("chat-send")
            .assertContentDescriptionEquals(compose.activity.getString(SharedR.string.common_send))
            .assertIsNotEnabled()
        assertTrue(
            compose
                .container()
                .storage.turns
                .listBySession(session)
                .isEmpty(),
        )
    }

    private fun verifyStop(
        server: LoopbackModelServer,
        goal: String,
        session: String,
    ) {
        val storage = compose.container().storage
        val chat = compose.container().chatService
        compose.onNodeWithTag("chat-stop").assertIsDisplayed().performClick()
        compose.waitUntil(10_000) {
            server.heldStreamDisconnected.get() && storage.goals.resolve(goal).state == "PAUSED" &&
                chat.screen.value.activeTurn
                    ?.state
                    ?.name == "CANCELLED"
        }
        compose
            .onNodeWithTag("chat-turn-progress")
            .assertTextEquals(compose.activity.getString(ConversationR.string.chat_cancelled))
            .assertIsDisplayed()
        compose.onNodeWithTag("chat-stop").assertDoesNotExist()
        compose.onNodeWithTag("chat-send").assertIsDisplayed()
        assertEquals(1, server.heldStreams.get())
        assertStoppedSettlement(goal, session)
        compose.onNodeWithText("停止事实摘要").assertDoesNotExist()
        compose.onNodeWithText("Stop facts").assertDoesNotExist()
        captureChatLayout(compose.activity, "stopped")
        server.holdChatStreams.set(false)
        // The fixture returns plain text, not the Goal completion report required by
        // continuous Goal mode. Verify a fresh conversation turn without resuming the paused Goal.
        chat.setMode(AgentMode.CHAT)
        awaitConfiguration(session, AgentMode.CHAT)
        chat.sendTestMessage("Continue with a brief reply.")
        compose.waitUntil(10_000) {
            storage.turns.listBySession(session).size == 2 &&
                chat.screen.value.activeTurn
                    ?.state
                    ?.name == "COMPLETED"
        }
        assertEquals(listOf("CANCELLED", "COMPLETED"), storage.turns.listBySession(session).map { it.state })
        assertEquals("PAUSED", storage.goals.resolve(goal).state)
    }

    private fun verifyExplicitRetry(
        server: LoopbackModelServer,
        session: String,
    ) {
        val storage = compose.container().storage
        val chat = compose.container().chatService
        requireNotNull(server.heldSocket.get()).close()
        compose.waitUntil(10_000) {
            chat.screen.value.activeTurn
                ?.state
                ?.name == "FAILED"
        }
        // The durable terminal precedes projection refresh and the timeline's follow-to-end effect.
        // Observe the real visible retry control before checking it; do not force-scroll it into view.
        compose.waitUntil(10_000) { compose.onNodeWithTag("chat-retry").isDisplayed() }
        compose.onNodeWithTag("chat-turn-error").assertIsDisplayed()
        compose.onNodeWithTag("chat-retry").assertIsDisplayed()
        captureChatLayout(compose.activity, "failed-chat")
        assertEquals(1, storage.turns.listBySession(session).size)
        server.holdChatStreams.set(false)
        compose.onNodeWithTag("chat-retry").performClick()
        compose.waitUntil(10_000) {
            storage.turns.listBySession(session).size == 2 && chat.screen.value.activeTurn
                ?.state
                ?.name == "COMPLETED"
        }
        val turns = storage.turns.listBySession(session)
        assertEquals(listOf("FAILED", "COMPLETED"), turns.map { it.state })
        assertTrue(
            storage.messages.listBySession(session).any { it.turnId == turns.last().id && it.role == "ASSISTANT" },
        )
        // Completion is published before the durable recovery-panel projection reaches Compose.
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("chat-retry").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("chat-retry").assertDoesNotExist()
        compose.onNodeWithTag("chat-send").assertIsDisplayed()
    }

    private fun verifyUnavailableGoalRetry(
        server: LoopbackModelServer,
        session: String,
    ) {
        val chat = compose.container().chatService
        requireNotNull(server.heldSocket.get()).close()
        compose.waitUntil(10_000) {
            chat.screen.value.activeTurn
                ?.state
                ?.name == "FAILED"
        }
        compose.onNodeWithTag("chat-turn-error").assertIsDisplayed()
        compose.onNodeWithTag("chat-retry").assertDoesNotExist()
        chat.setMode(AgentMode.CHAT)
        compose.waitUntil(10_000) { chat.runControl.value.mode == AgentMode.CHAT && chat.screen.value.hasGoals }
        compose.onNodeWithTag("chat-conversation-details").performClick()
        compose.onNodeWithTag("goal-manage").assertIsDisplayed()
        captureChatLayout(compose.activity, "failed-goal")
        assertEquals(
            1,
            compose
                .container()
                .storage.turns
                .listBySession(session)
                .size,
        )
    }

    private fun assertStoppedSettlement(
        goal: String,
        session: String,
    ) {
        val storage = compose.container().storage
        assertEquals(
            "CANCELLED",
            storage.turns
                .listBySession(session)
                .single()
                .state,
        )
        val run = storage.goalRuns.listByGoal(goal).single()
        assertEquals("PAUSED", storage.goals.resolve(goal).state)
        assertEquals("USER_PAUSED", run.outcome)
        assertTrue(run.endedAt != null)
        assertTrue(storage.goalUsageReservations.pendingForRun(run.id).isEmpty())
    }

    private suspend fun createProvider(port: Int): String {
        val service = compose.container().providerService
        val id =
            service.create(
                ProviderDraft(
                    null,
                    "UI stop progress fixture",
                    ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                    NormalizedEndpoint.parse("http://127.0.0.1:$port/v1"),
                    "fixture-model-a",
                    "{}",
                    false,
                ),
                null,
            )
        try {
            check(service.runConnectionTest(id) is ProbeOutcome.Ok)
        } catch (failure: Throwable) {
            service.delete(id)
            throw failure
        }
        return id
    }
}
