package com.hilex.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.hilex.app.MainActivity
import com.hilex.app.provider.LoopbackModelServer
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.sendTestMessage
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.ReasoningEffort
import com.hilex.feature.conversation.presentation.SessionModelSelectionResult
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SessionModelDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    @Suppress("LongMethod")
    fun selectionPersistsAndNextRequestUsesTheModelWhileActiveSelectionIsRejected() =
        runBlocking {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            val service = container.providerService
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val provider =
                    service.create(
                        ProviderDraft(
                            null,
                            "Models fixture",
                            ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                            NormalizedEndpoint.parse("http://127.0.0.1:${server.port}/v1"),
                            "fixture-model-a",
                            "{}",
                            false,
                        ),
                        null,
                    )
                val alternate =
                    service.create(
                        ProviderDraft(
                            null,
                            "Second provider",
                            ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                            NormalizedEndpoint.parse("http://127.0.0.1:${server.port}/v1"),
                            "fixture-model-a",
                            "{}",
                            false,
                        ),
                        null,
                    )
                var session: String? = null
                try {
                    check(service.runConnectionTest(provider) is ProbeOutcome.Ok)
                    check(service.runConnectionTest(alternate) is ProbeOutcome.Ok)
                    service.saveSelectedModels(provider, listOf("fixture-model-a", "fixture-model-b"))
                    service.saveSelectedModels(alternate, listOf("fixture-model-a", "fixture-model-c"))
                    val previousSession = chat.screen.value.openSessionId
                    compose.onNodeWithTag("chat-new-session").performClick()
                    compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                        chat.screen.value.isDraft && chat.screen.value.openSessionId != previousSession
                    }
                    val selected =
                        chat.requestSessionModelSelection(chat.screen.value.openSessionId, provider, "fixture-model-b")
                    assertEquals(SessionModelSelectionResult.APPLIED, selected.await())
                    compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                        chat.screen.value.selectedModel
                            ?.model == "fixture-model-b"
                    }
                    assertTrue(storage.sessions.list().none { it.id == chat.screen.value.openSessionId })
                    chat.sendTestMessage("First model choice")
                    compose.waitUntil(20_000) {
                        chat.screen.value.activeTurn
                            ?.state
                            ?.isTerminal == true
                    }
                    session = requireNotNull(chat.screen.value.openSessionId)
                    val id = session
                    val history = storage.messages.listBySession(id)
                    assertTrue(
                        server.lastChatRequest
                            .get()
                            .orEmpty()
                            .contains("\"model\":\"fixture-model-b\""),
                    )
                    chat.setReasoning(ReasoningEffort.MEDIUM)
                    compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                        chat.screen.value.modelSelectionSnapshot
                            ?.reasoning == ReasoningEffort.MEDIUM &&
                            !chat.screen.value.isSending
                    }
                    val source = service.rows.value.single { it.id == alternate }
                    assertTrue(source.visibleInModelPicker && "fixture-model-c" in source.conversationModels)
                    assertTrue(source.modelSelectable("fixture-model-c"))
                    val candidate = "chat-model-$alternate-fixture-model-c"
                    compose.onNodeWithTag("chat-model-menu").assertIsEnabled().performClick()
                    compose.onNodeWithTag("chat-model-list").performScrollToNode(hasTestTag(candidate))
                    compose
                        .onNodeWithTag(candidate)
                        .assertIsDisplayed()
                        .assertIsEnabled()
                        .performClick()
                    compose.runOnIdle {
                        assertEquals(
                            "fixture-model-b",
                            chat.screen.value.selectedModel
                                ?.model,
                        )
                    }
                    compose.onNodeWithTag("chat-model-picker-save").performClick()
                    compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                        chat.screen.value.selectedModel
                            ?.model == "fixture-model-c"
                    }
                    compose.onNodeWithTag("chat-model-picker-save").assertDoesNotExist()
                    assertEquals(ReasoningEffort.OFF, chat.runControl.value.reasoning)
                    assertEquals(alternate, storage.sessions.resolve(id).providerId)
                    assertEquals(history, storage.messages.listBySession(id))
                    chat.closeSession()
                    chat.openSession(id)
                    compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                        chat.screen.value.selectedModel
                            ?.model == "fixture-model-c"
                    }
                    compose.onNodeWithTag("chat-model-menu").assertIsDisplayed()
                    server.holdChatStreams.set(true)
                    chat.sendTestMessage("Hold selected model")
                    compose.waitUntil(20_000) { server.heldStreams.get() == 1 }
                    compose.onNodeWithTag("chat-model-menu").assertIsNotEnabled()
                    val busy = chat.requestSessionModelSelection(id, provider, "fixture-model-a").await()
                    assertEquals(SessionModelSelectionResult.BUSY, busy)
                    val stale =
                        chat
                            .requestSessionModelSelection(
                                "another-session",
                                provider,
                                "fixture-model-a",
                            ).await()
                    assertEquals(SessionModelSelectionResult.SESSION_CHANGED, stale)
                    compose.waitForIdle()
                    val activeSession = storage.sessions.resolve(id)
                    assertEquals(alternate, activeSession.providerId)
                    assertEquals("fixture-model-c", activeSession.modelId)
                    assertTrue(
                        server.lastChatRequest
                            .get()
                            .orEmpty()
                            .contains("\"model\":\"fixture-model-c\""),
                    )
                    var rejected = false
                    try {
                        storage.sessions.selectModel(id, provider, "fixture-model-a")
                    } catch (
                        _: IllegalArgumentException,
                    ) {
                        rejected =
                            true
                    }
                    assertTrue("Storage also refuses a live target change", rejected)
                } finally {
                    chat.stop()
                    compose.waitUntil(10_000) { !chat.screen.value.isSending }
                    chat.closeSession()
                    session?.let { storage.sessions.archive(it, System.currentTimeMillis()) }
                    service.delete(provider)
                    service.delete(alternate)
                }
            }
        }
}
