package com.hilex.app.ui

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import com.hilex.app.MainActivity
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.chat.textAnswerStream
import com.hilex.app.infrastructure.agent.RoomTurnRoundStore
import com.hilex.app.openTestSessionControl
import com.hilex.app.provider.LoopbackModelServer
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.test.settleFixtureTerminal
import com.hilex.app.test.startFixtureTurn
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.model.AgentMode
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.SystemClock
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.HelixStorage
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

@Suppress("LongMethod") // One bounded interaction verifies UI, persistence, draft and no-generation together.
class MessageEditFlowDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun cancelAfterRecreationKeepsOriginalHistoryAndComposerDraftWithoutSendingOrForking() =
        runBlocking<Unit> {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val provider = createProvider(server.port)
                server.lastChatRequest.set(null)
                val session = chat.createSession("Independent edit fixture", provider, "fixture-model-a")
                val user = UUID.randomUUID().toString()
                val answer = UUID.randomUUID().toString()
                try {
                    storage.messages.append(user, session, null, "USER", "TEXT", "original input")
                    storage.messages.append(answer, session, null, "ASSISTANT", "TEXT", "retained answer")
                    storage.messages.append(UUID.randomUUID().toString(), session, null, "USER", "TEXT", "later input")
                    val before = storage.messages.allRevisions(session)
                    chat.saveComposerDraft(ChatSubmission(session, 1, "ordinary-draft", "unsent draft"))
                    chat.openSession(session)
                    chat.setMode(AgentMode.CHAT)
                    compose.waitUntil(10_000) { chat.screen.value.messages.size == 3 }
                    compose.onNodeWithTag("chat-message-toggle-$user").performScrollTo().performClick()
                    compose.onNodeWithTag("chat-edit-$user").performScrollTo().performClick()
                    awaitEditor("original input")
                    compose.onNodeWithTag("message-edit-input").performTextReplacement("discarded candidate")
                    compose.onNodeWithTag("message-edit-cancel").performClick()
                    assertEquals("original input", storage.messages.readContent(storage.messages.resolve(user)))
                    compose.onNodeWithTag("chat-edit-$user").performScrollTo().performClick()
                    awaitEditor("original input")
                    compose.onNodeWithTag("message-edit-input").assertTextContains("original input")
                    compose.onNodeWithTag("message-edit-input").performTextReplacement("edited input")
                    compose.runOnUiThread { compose.activity.recreate() }
                    compose.waitForIdle()
                    awaitEditor("edited input")
                    compose.onNodeWithTag("message-edit-input").assertTextContains("edited input")
                    compose.onNodeWithTag("message-edit-save").assertDoesNotExist()
                    compose.onNodeWithTag("message-edit-cancel").performClick()
                    compose.onNodeWithTag("message-edit-input").assertDoesNotExist()
                    assertTrue(storage.turns.listBySession(session).isEmpty())
                    assertEquals(before, storage.messages.allRevisions(session))
                    assertFalse(chat.screen.value.isFork)
                    assertNull(server.lastChatRequest.get())
                    assertEquals(session, chat.screen.value.openSessionId)
                    compose.onNodeWithTag("chat-input").assertTextContains("unsent draft")
                } finally {
                    chat.closeSession()
                    container.providerService.delete(provider)
                }
            }
        }

    @Test fun resendingEarlierEditExcludesSupersededHistoryAndClearsStaleRetry() = resendEarlier(TurnState.FAILED)

    @Test fun resendingEarlierEditKeepsUnknownEffectQueryableOnItsOriginalTurn() = resendEarlier(TurnState.INTERRUPTED)

    private fun resendEarlier(oldState: TurnState) =
        runBlocking<Unit> {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val provider = createProvider(server.port)
                val session = chat.createSession("Explicit resend", provider, "fixture-model-a")
                val captured = ConcurrentLinkedQueue<String>()
                server.scriptedChat = { body ->
                    captured.add(body)
                    val expected = NEW_QUESTION in body && supersededText.none { it in body }
                    textAnswerStream(if (expected) NEW_ANSWER else "unexpected-resend-context")
                }
                try {
                    container.sessionPermissionEdit.saveSessionConfig(
                        session,
                        SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                        System.currentTimeMillis(),
                    )
                    val (target, oldTurn) = seedHistory(storage, session, oldState)
                    val originalTurns =
                        storage.turns
                            .listBySession(session)
                            .map { it.id }
                            .toSet()
                    chat.openTestSessionControl(session, AgentMode.CHAT, TurnBudgets(maxOutputTokens = 1024))
                    val beforeAction = if (oldState == TurnState.FAILED) "chat-retry" else "recovery-query-$oldTurn"
                    compose.waitUntil(10_000) { oldTurn in chat.screen.value.recoveryPanels }
                    val timeline = compose.onNodeWithTag("chat-timeline")
                    timeline.performScrollToNode(hasTestTag(beforeAction))
                    timeline.performScrollToNode(hasTestTag("chat-message-toggle-$target"))
                    compose.onNodeWithTag("chat-message-toggle-$target").performClick()
                    compose.onNodeWithTag("chat-edit-$target").performScrollTo().performClick()
                    awaitEditor(OLD_QUESTION)
                    compose.onNodeWithTag("message-edit-input").performTextReplacement(NEW_QUESTION)
                    assertTrue(captured.isEmpty())
                    compose.onNodeWithTag("message_edit_resend").performClick()
                    compose.waitUntil(20_000) { captured.isNotEmpty() }
                    assertResendRequest(captured.first())

                    compose.waitUntil(20_000) {
                        chat.screen.value.messages
                            .any { it.content == NEW_ANSWER } && !chat.screen.value.isSending
                    }
                    assertEquals("one explicit resend makes one model request", 1, captured.size)
                    val reply =
                        chat.screen.value.messages
                            .single { it.content == NEW_ANSWER }
                    val successor = storage.turns.resolve(requireNotNull(reply.turnId))
                    assertEquals(TurnState.COMPLETED.name, successor.state)
                    assertFalse(successor.id in originalTurns)
                    assertEquals(
                        originalTurns + successor.id,
                        storage.turns
                            .listBySession(session)
                            .map { it.id }
                            .toSet(),
                    )
                    assertEquals(NEW_ANSWER, storage.messages.readContent(storage.messages.resolve(reply.id)))
                    timeline.performScrollToNode(hasTestTag("chat-message-toggle-${reply.id}"))
                    assertTrue(compose.onNode(hasText(NEW_ANSWER), useUnmergedTree = true).isDisplayed())
                    assertEquals(oldState.name, storage.turns.resolve(oldTurn).state)
                    assertEquals(session, chat.screen.value.openSessionId)
                    val visible =
                        chat.screen.value.messages
                            .map { it.content }
                    assertTrue(NEW_QUESTION in visible)
                    assertTrue(supersededText.none { it in visible })
                    if (oldState == TurnState.INTERRUPTED) {
                        timeline.performScrollToNode(hasTestTag("turn-interruption-$oldTurn"))
                        assertTrue(compose.onNodeWithTag("turn-interruption-$oldTurn").isDisplayed())
                        compose.onNodeWithTag("turn-interruption-details-$oldTurn").assertDoesNotExist()
                        timeline.performScrollToNode(hasTestTag("recovery-query-$oldTurn"))
                        assertTrue(compose.onNodeWithTag("recovery-query-$oldTurn").isDisplayed())
                        val call = storage.toolCalls.listByTurn(oldTurn).single()
                        assertEquals("NEEDS_REVIEW", call.state)
                        assertNull(storage.toolResults.byToolCall(call.id))
                    } else {
                        // Lazy rows may be off-screen: also check the projection that owns these controls.
                        assertFalse(
                            chat.screen.value.recoveryPanels[oldTurn]
                                ?.retryAllowed == true,
                        )
                        assertFalse(oldTurn in chat.screen.value.replylessNotices)
                        compose.onNodeWithTag("turn-interruption-$oldTurn").assertDoesNotExist()
                        compose.onNodeWithTag("chat-retry").assertDoesNotExist()
                    }
                } finally {
                    chat.closeSession()
                    storage.sessions.archive(session, System.currentTimeMillis())
                    container.providerService.delete(provider)
                }
            }
        }

    private suspend fun seedHistory(
        storage: HelixStorage,
        session: String,
        oldState: TurnState,
    ): Pair<String, String> {
        fun message(
            role: String,
            text: String,
            id: String = UUID.randomUUID().toString(),
            turn: String? = null,
        ) = storage.messages.append(id, session, turn, role, "TEXT", text)
        message("USER", PREFIX_QUESTION)
        message("ASSISTANT", PREFIX_ANSWER)
        val editedTurn = UUID.randomUUID().toString()
        val coordinator =
            startFixtureTurn(
                storage,
                SystemClock(),
                { UUID.randomUUID().toString() },
                TurnStartSpec(session, editedTurn, "$editedTurn-model", "fixture", OLD_QUESTION),
            )
        coordinator.beginModelStream()
        message("ASSISTANT", OLD_ANSWER, turn = editedTurn)
        coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
        val target =
            storage.messages
                .byTurn(editedTurn)
                .single { it.role == "USER" }
                .id
        val id = UUID.randomUUID().toString()
        RoomTurnRoundStore.start(
            storage,
            SystemClock(),
            { UUID.randomUUID().toString() },
            TurnStartSpec(session, id, "$id-model", "fixture", LATER_QUESTION),
        )
        message("ASSISTANT", LATER_ANSWER, turn = id)
        val turn = storage.turns.resolve(id)
        if (oldState == TurnState.INTERRUPTED) {
            storage.toolCalls.append("$id-action", id, "call-1", "mobile_click", "1", "{}", "NEEDS_REVIEW")
            storage.turns.updateState(turn, oldState, turn.stepCount, null, null)
        } else {
            storage.turns.updateState(turn, oldState, turn.stepCount, turn.startedAt, "TRANSPORT")
        }
        return target to id
    }

    private fun assertResendRequest(body: String) {
        val array = JSONObject(body).getJSONArray("messages")
        val messages = (0 until array.length()).map(array::getJSONObject)
        val markers = listOf(PREFIX_QUESTION, PREFIX_ANSWER, NEW_QUESTION)
        val actual =
            messages.flatMap { row ->
                markers.filter { it in row.optString("content") }.map { row.getString("role") to it }
            }
        assertEquals(listOf("user" to PREFIX_QUESTION, "assistant" to PREFIX_ANSWER, "user" to NEW_QUESTION), actual)
        assertTrue(NEW_QUESTION in messages.last().getString("content"))
        supersededText.forEach { assertFalse("superseded text in outgoing request: $it", it in body) }
    }

    private suspend fun createProvider(port: Int): String {
        val providers = compose.container().providerService
        val provider =
            providers.create(
                ProviderDraft(
                    null,
                    "Message edit fixture",
                    ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                    NormalizedEndpoint.parse("http://127.0.0.1:$port/v1"),
                    "fixture-model-a",
                    "{}",
                    false,
                ),
                null,
            )
        check(providers.runConnectionTest(provider) is ProbeOutcome.Ok)
        return provider
    }

    private companion object {
        const val PREFIX_QUESTION = "keep-question-41"
        const val PREFIX_ANSWER = "keep-answer-42"
        const val OLD_QUESTION = "original-question-43"
        const val OLD_ANSWER = "obsolete-answer-44"
        const val LATER_QUESTION = "later-question-45"
        const val LATER_ANSWER = "later-answer-46"
        const val NEW_QUESTION = "replacement-question-47"
        const val NEW_ANSWER = "fresh-answer-48"
        val supersededText = listOf(OLD_QUESTION, OLD_ANSWER, LATER_QUESTION, LATER_ANSWER)
    }

    private fun awaitEditor(text: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("message-edit-input") and hasText(text)).fetchSemanticsNodes().size == 1
        }
    }
}
