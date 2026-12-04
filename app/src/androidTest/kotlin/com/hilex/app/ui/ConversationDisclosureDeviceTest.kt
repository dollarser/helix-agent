package com.hilex.app.ui

import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.MainActivity
import com.hilex.app.chat.textAnswerStream
import com.hilex.app.chat.toolCallStream
import com.hilex.app.openTestSessionControl
import com.hilex.app.provider.LoopbackModelServer
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.test.discoverFixtureTool
import com.hilex.core.model.AgentMode
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Production shell, conversation submission and Dispatcher output; no fabricated chat/artifact rows. */
class ConversationDisclosureDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    @Suppress("LongMethod") // One owned conversation covers quiet states and the actual tool-output handoff.
    fun secondaryInformationStaysInItsSingleOnDemandLocation() =
        runBlocking<Unit> {
            val c = compose.container()

            val originalSession = c.chatService.screen.value.openSessionId
            check(
                c.storage.turns
                    .listActive()
                    .isEmpty(),
            )
            compose.resetDeterministicUiState()
            assertQuiet()
            compose.onNodeWithTag("chat-context-window").assertIsDisplayed()
            assertEquals(0L, c.chatService.screen.value.contextUsage.usedTokens)
            screenshot("new-draft")
            val chat = c.chatService
            val owned = mutableListOf<String>()
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val provider =
                    c.providerService.create(
                        ProviderDraft(
                            null,
                            "Disclosure fixture",
                            ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                            NormalizedEndpoint.parse("http://127.0.0.1:${server.port}/v1"),
                            "fixture-model-a",
                            "{}",
                            false,
                        ),
                        null,
                    )
                try {
                    check(c.providerService.runConnectionTest(provider) is ProbeOutcome.Ok)
                    check(c.providerService.runCapabilityTest(provider) is ProbeOutcome.Ok)
                    val session = chat.createSession("Conversation disclosure", provider, "fixture-model-a")
                    owned += session
                    chat.openTestSessionControl(session, AgentMode.ACT, chat.runControl.value.budgets)
                    server.scriptedChat = { textAnswerStream("已收到这段会话。") }
                    compose.waitUntil(10_000) {
                        compose.onAllNodes(hasTestTag("chat-input") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("chat-input").performTextReplacement("记录一段普通会话")
                    compose.onNodeWithTag("chat-send").performClick()
                    awaitCompleted(session, 1)
                    assertQuiet()
                    screenshot("existing-no-outputs")
                    compose.onNodeWithTag("chat-conversation-details").performClick()
                    compose.onNodeWithTag("session-settings-open").assertIsDisplayed()
                    compose.onNodeWithTag("chat-artifacts-open").assertIsDisplayed().performClick()
                    compose.onNodeWithTag("chat-conversation-details-sheet").assertDoesNotExist()
                    compose.waitUntil(
                        10_000,
                    ) { compose.onAllNodesWithTag("chat-artifacts-empty").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithTag("chat-artifacts-empty").assertIsDisplayed()
                    compose.onNodeWithTag("chat-artifacts-close").performClick()
                    compose.onNodeWithTag("conversation-project").assertDoesNotExist()
                    compose.onNodeWithTag("conversation-directory").assertDoesNotExist()
                    compose.onNodeWithTag("chat-composer-options").performClick()
                    compose.onNodeWithTag("conversation-project").assertDoesNotExist()
                    compose.onNodeWithTag("chat-artifacts-open").assertDoesNotExist()
                    compose.onNodeWithTag("chat-composer-options-close").performClick()
                    val requests = AtomicInteger()
                    val releaseAnswer = CountDownLatch(1)
                    server.scriptedChat = {
                        if (requests.incrementAndGet() == 1) {
                            toolCallStream(
                                "disclosure-write",
                                Json.encodeToString("write"),
                                """{"path":"disclosure-result.txt","content":"A real Dispatcher output"}""",
                                preface = "正在写入测试文件。",
                            )
                        } else {
                            check(releaseAnswer.await(20, TimeUnit.SECONDS))
                            textAnswerStream("文件已生成。")
                        }
                    }
                    c.sessionPermissionEdit.saveSessionConfig(
                        session,
                        SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                        System.currentTimeMillis(),
                    )
                    chat.setChatToolsEnabled(true)
                    compose.waitUntil(10_000) { chat.runControl.value.chatToolsEnabled }
                    discoverFixtureTool(c.toolPipeline, session, "write")
                    compose.onNodeWithTag("chat-input").performTextReplacement("生成本次测试文件")
                    compose.onNodeWithTag("chat-send").performClick()
                    try {
                        compose.waitUntil(10_000) { requests.get() == 2 }
                        val screen = chat.screen.value
                        val turn = requireNotNull(screen.activeTurn)
                        val text = "正在写入测试文件。"
                        val presentations = screen.messages.filter { it.content == text }.map { it.presentation }
                        val streamingRows = compose.onAllNodesWithTag("chat-message-body-streaming", true)
                        val streamCount = streamingRows.fetchSemanticsNodes().size
                        val phase = "Live disclosure turn=${turn.state}"
                        println("$phase presentations=$presentations streamingRows=$streamCount")
                        val live = compose.onNodeWithTag("live-process-${turn.id}")
                        val originals = compose.onAllNodesWithText(text, useUnmergedTree = true)
                        live.assertIsDisplayed()
                        compose.onNodeWithTag("chat-turn-progress").assertDoesNotExist()
                        originals.assertCountEquals(0)
                        screenshot("live-process-waiting-answer")
                        live.performClick()
                        originals.assertCountEquals(1)
                        originals[0].assertIsDisplayed()
                        screenshot("live-process-expanded")
                        live.performClick()
                        originals.assertCountEquals(0)
                    } finally {
                        releaseAnswer.countDown()
                    }
                    awaitCompleted(session, 2)
                    val turn =
                        c.storage.turns
                            .listBySession(session)
                            .last()
                    assertTrue(
                        c.storage.toolCalls
                            .listByTurn(turn.id)
                            .any { it.name == "write" && it.state == "COMPLETED" },
                    )
                    compose.waitUntil(10_000) {
                        chat.screen.value.turns.any {
                            it.id == turn.id &&
                                it.state == com.hilex.core.model.TurnState.COMPLETED
                        } &&
                            chat.screen.value.messages
                                .any { it.content == "文件已生成。" }
                    }
                    val preface =
                        chat.screen.value.messages
                            .single { it.content == "正在写入测试文件。" }
                    assertEquals(
                        com.hilex.feature.conversation.presentation.MessagePresentation.COMPLETED_PROGRESS,
                        preface.presentation,
                    )
                    val tag = "process-toggle-${preface.id}"
                    compose.onNodeWithTag("chat-timeline").performScrollToNode(hasTestTag(tag))
                    val toggle = compose.onNodeWithTag(tag)
                    toggle.assertIsDisplayed()
                    compose.onNodeWithText("文件已生成。").assertIsDisplayed()
                    compose.onNodeWithTag("chat-message-body-${preface.id}", true).assertDoesNotExist()
                    screenshot("completed-process-collapsed")
                    toggle.performClick()
                    compose.onNodeWithText(preface.content).assertIsDisplayed()
                    screenshot("completed-process-expanded")
                    toggle.performClick()
                    compose.onNodeWithTag("chat-message-body-${preface.id}", true).assertDoesNotExist()
                    val outputs = c.conversationDetails.conversationArtifacts(session)
                    assertEquals(1, outputs.size)
                    assertQuiet()
                    screenshot("existing-with-output")
                    compose.onNodeWithTag("chat-conversation-details").performClick()
                    compose.waitUntil(
                        10_000,
                    ) { compose.onAllNodesWithTag("chat-artifacts-open").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithTag("chat-artifacts-open").performClick()
                    compose.waitUntil(10_000) {
                        compose
                            .onAllNodesWithTag(
                                "artifact-file-row-${outputs.single().id}",
                            ).fetchSemanticsNodes()
                            .isNotEmpty()
                    }
                    compose.onNodeWithTag("artifact-file-row-${outputs.single().id}").performClick()
                    compose.waitUntil(
                        10_000,
                    ) { compose.onAllNodesWithTag("artifact-file-preview").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithTag("artifact-file-preview").assertIsDisplayed()
                    compose.onNodeWithText("A real Dispatcher output", substring = true).assertIsDisplayed()
                    screenshot("output-on-demand")
                    compose.onNodeWithTag("chat-artifacts-close").performClick()
                    assertQuiet()
                } finally {
                    chat.stop()
                    compose.waitUntil(10_000) { !chat.screen.value.isSending }
                    chat.closeSession()
                    owned.forEach { c.storage.deleteSessionPermanently(it) }
                    c.providerService.delete(provider)
                    originalSession?.takeIf { c.storage.sessions.find(it) != null }?.let(chat::openSession)
                }
            }
        }

    private fun assertQuiet() {
        compose
            .onAllNodes(
                SemanticsMatcher("No per-turn artifact shortcut") {
                    it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("turn-artifacts-") == true
                },
            ).assertCountEquals(0)
        listOf("conversation-project", "conversation-directory", "chat-artifacts-open", "chat-document-sources")
            .forEach { compose.onNodeWithTag(it).assertDoesNotExist() }
        compose.onNodeWithTag("chat-header").assertIsDisplayed()
        compose.onNodeWithTag("chat-input").assertIsDisplayed()
        compose.onNodeWithTag("chat-context-window").assertIsDisplayed()
    }

    private fun awaitCompleted(
        session: String,
        count: Int,
    ) {
        val storage = compose.container().storage
        compose.waitUntil(20_000) {
            val turns = storage.turns.listBySession(session)
            turns.size == count && turns.last().state == "COMPLETED"
        }
    }

    private fun screenshot(name: String) {
        val app = compose.activity.application
        val out = File(app.filesDir, "chat-disclosure-evidence").apply { mkdirs() }
        val image = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        File(out, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }
}
