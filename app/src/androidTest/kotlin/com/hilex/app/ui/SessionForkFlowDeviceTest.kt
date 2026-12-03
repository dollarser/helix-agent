package com.hilex.app.ui

import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.printToLog
import com.helix.core.model.AgentMode
import com.helix.core.model.NormalizedEndpoint
import com.helix.core.model.ProviderProtocol
import com.helix.feature.conversation.R
import com.helix.provider.api.ProbeOutcome
import com.hilex.app.MainActivity
import com.hilex.app.provider.LoopbackModelServer
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.sendTestMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

@Suppress("LongMethod") // Full UI journeys keep their setup, interaction and payload assertions together.
class SessionForkFlowDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun messageActionBranchesAndNextModelRequestUsesOnlySelectedHistory() =
        runBlocking {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                server.forceTextResponses = true
                val service = container.providerService
                val provider =
                    service.create(
                        providerDraft(server.port),
                        null,
                    )
                check(service.runConnectionTest(provider) is ProbeOutcome.Ok)
                val source = chat.createSession("Fork fixture", provider, "fixture-model-a")
                val target = UUID.randomUUID().toString()
                try {
                    val firstId = UUID.randomUUID().toString()
                    val futureId = UUID.randomUUID().toString()
                    storage.messages.append(firstId, source, null, "USER", "TEXT", "KEEP-ORANGE-42")
                    storage.messages.append(target, source, null, "ASSISTANT", "TEXT", "Selected answer")
                    storage.messages.append(futureId, source, null, "USER", "TEXT", "EXCLUDE-FUTURE-99")
                    chat.openSession(source)
                    chat.setMode(AgentMode.CHAT)
                    compose.waitUntil(10_000) { chat.screen.value.messages.size == 3 }
                    compose
                        .onNodeWithTag(
                            "chat-timeline",
                        ).performScrollToNode(hasTestTag("chat-message-toggle-$target"))
                    compose.onNodeWithTag("chat-message-toggle-$target").performClick()
                    compose.onNodeWithTag("chat-fork-$target").performClick()
                    compose.onNodeWithTag("session-fork-confirm").performClick()
                    compose.waitUntil(10_000) { chat.screen.value.openSessionId != source && chat.screen.value.isFork }
                    val branch = requireNotNull(chat.screen.value.openSessionId)
                    compose.onNodeWithTag("chat-conversation-details").performClick()
                    compose.onNodeWithTag("session-fork-notice").assertExists()
                    compose.onNodeWithTag("chat-conversation-details-close").performClick()
                    assertTrue(storage.turns.listBySession(branch).isEmpty())
                    // Keep source/history assertions independent of a persisted one-token AVD default.
                    chat.setTurnBudgets(com.helix.core.agent.TurnBudgetBounds.DEFAULT)
                    chat.sendTestMessage("Continue the alternate approach")
                    awaitBranchAnswer(branch)
                    assertRequest(server.lastChatRequest.get().orEmpty())
                    assertEquals(3, storage.messages.listBySession(source).size)
                    compose.waitUntil(10_000) { chat.screen.value.messages.size >= 4 }
                    val entries =
                        com.helix.feature.conversation.presentation
                            .conversationEntries(chat.screen.value)
                    assertEquals(
                        "KEEP-ORANGE-42",
                        entries
                            .first()
                            .messages
                            .first()
                            .content,
                    )
                } finally {
                    chat.closeSession()
                    service.delete(provider)
                }
            }
        }

    @Test fun overlappingConfirmationsCreateBothBranchesAndOnlyNavigateFromTheCurrentSource() {
        compose.resetDeterministicUiState()
        val container = compose.container()
        val chat = container.chatService
        val storage = container.storage
        val marker = UUID.randomUUID().toString()

        fun source(label: String): Pair<String, String> {
            val session = UUID.randomUUID().toString()
            val message = UUID.randomUUID().toString()
            storage.sessions.create(session, "$marker $label", null, null, 1)
            storage.messages.append(message, session, null, "ASSISTANT", "TEXT", label)
            return session to message
        }
        val (firstSession, firstMessage) = source("first")
        val (secondSession, secondMessage) = source("second")
        try {
            // Both confirmations reach the production service before either fork transaction can commit.
            storage.withTransaction {
                chat.openSession(firstSession)
                chat.forkFromMessage(firstMessage)
                chat.openSession(secondSession)
                chat.forkFromMessage(secondMessage)
            }

            fun branches() =
                storage.sessions.list().filter {
                    it.title.startsWith(marker) && it.id != firstSession && it.id != secondSession
                }
            compose.waitUntil(10_000) { branches().size == 2 && chat.screen.value.isFork }
            val copies =
                branches().associate { branch ->
                    val answer = storage.messages.listBySession(branch.id).single { it.kind == "TEXT" }
                    storage.messages.readContent(answer) to branch.id
                }
            assertEquals(setOf("first", "second"), copies.keys)
            assertEquals(copies.getValue("second"), chat.screen.value.openSessionId)
        } finally {
            chat.closeSession()
            val fixtures = storage.sessions.list().filter { it.title.startsWith(marker) }
            fixtures.forEach { storage.deleteSessionPermanently(it.id) }
        }
    }

    @Test fun rejectedHistoryAndFailedWriteOfferDifferentRecoveryFromTheSource() {
        compose.resetDeterministicUiState()
        val storage = compose.container().storage
        val chat = compose.container().chatService
        val source = UUID.randomUUID().toString()
        val good = UUID.randomUUID().toString()
        val bad = UUID.randomUUID().toString()
        storage.sessions.create(source, source, null, null, 1)
        storage.messages.append(good, source, null, "ASSISTANT", "TEXT", "Complete answer")
        storage.messages.append(bad, source, null, "ASSISTANT", "TOOL_CALLS", "[]")

        fun assertFailure(
            messageId: String,
            label: Int,
        ) {
            chat.forkFromMessage(messageId)
            val expected = compose.activity.getString(label)
            compose.waitUntil(10_000) { chat.screen.value.blockedReason == expected }
            compose.onNodeWithTag("chat-blocked-reason").assertTextContains(expected)
            assertEquals(source, chat.screen.value.openSessionId)
            assertEquals(
                listOf(source),
                storage.sessions
                    .list()
                    .filter { it.title.startsWith(source) }
                    .map { it.id },
            )
        }
        try {
            chat.openSession(source)
            compose.waitUntil(10_000) { chat.screen.value.openSessionId == source }
            assertFailure(bad, R.string.session_fork_incomplete)
            SQLiteDatabase
                .openDatabase(
                    compose.activity.getDatabasePath("helix.db").path,
                    null,
                    SQLiteDatabase.OPEN_READWRITE,
                ).use { db ->
                    db.execSQL(
                        "CREATE TRIGGER fork_fixture_failure BEFORE INSERT ON sessions " +
                            "WHEN NEW.title LIKE '$source%' BEGIN SELECT RAISE(ABORT, 'fixture write failure'); END",
                    )
                    try {
                        assertFailure(good, R.string.session_fork_failed)
                    } finally {
                        db.execSQL("DROP TRIGGER fork_fixture_failure")
                    }
                }
            chat.forkFromMessage(good)
            compose.waitUntil(10_000) { chat.screen.value.isFork && chat.screen.value.openSessionId != source }
            assertEquals(listOf(good, bad), storage.messages.listBySession(source).map { it.id })
        } finally {
            chat.closeSession()
            storage.sessions
                .list()
                .filter {
                    it.title.startsWith(
                        source,
                    )
                }.forEach { storage.deleteSessionPermanently(it.id) }
        }
    }

    private fun assertRequest(request: String) {
        assertTrue(request.contains("KEEP-ORANGE-42"))
        assertTrue(request.contains("Selected answer"))
        assertFalse(request.contains("EXCLUDE-FUTURE-99"))
        assertFalse(request.contains("sourceSessionId"))
    }

    private fun awaitBranchAnswer(branch: String) {
        val storage = compose.container().storage
        try {
            compose.waitUntil(20_000) {
                storage.turns
                    .listBySession(branch)
                    .lastOrNull()
                    ?.state == "COMPLETED"
            }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError(
                "Fork states=${storage.turns.listBySession(branch).map { it.state to it.errorCode }}, " +
                    "output=${storage.sessionRunControls.forSession(branch)?.budgets?.maxOutputTokens}",
                failure,
            )
        }
    }

    private fun providerDraft(port: Int) =
        ProviderDraft(
            null,
            "Fork fixture",
            ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
            NormalizedEndpoint.parse("http://127.0.0.1:$port/v1"),
            "fixture-model-a",
            "{}",
            false,
        )

    @Test fun corruptHistoryShowsFailureAndEarlierMessageCanStillFork() =
        runBlocking {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            val source = UUID.randomUUID().toString()
            val first = UUID.randomUUID().toString()
            val last = UUID.randomUUID().toString()
            val followup = UUID.randomUUID().toString()
            storage.sessions.create(source, "Recovery fork fixture", null, null, 1)
            storage.messages.append(first, source, null, "ASSISTANT", "TEXT", "safe prefix")
            storage.messages.append(followup, source, null, "USER", "TEXT", "Continue")
            storage.messages.append(UUID.randomUUID().toString(), source, null, "ASSISTANT", "TOOL_CALLS", "invalid")
            storage.messages.append(last, source, null, "ASSISTANT", "TEXT", "after corrupt protocol")
            chat.openSession(source)
            compose.waitUntil(10_000) {
                chat.screen.value.openSessionId == source &&
                    chat.screen.value.messages
                        .map { it.id } == listOf(first, followup, last)
            }
            try {
                compose.waitUntil(
                    10_000,
                ) { compose.onAllNodesWithTag("chat-timeline").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("chat-timeline").performScrollToNode(hasTestTag("chat-message-toggle-$last"))
                compose.onNodeWithTag("chat-message-toggle-$last").performClick()
            } catch (error: AssertionError) {
                compose.onAllNodes(isRoot(), useUnmergedTree = true).printToLog("ForkBaseline")
                throw error
            }
            compose.onNodeWithTag("chat-fork-$last").performClick()
            compose.onNodeWithTag("session-fork-confirm").performClick()
            compose.waitUntil(10_000) { chat.screen.value.blockedReason != null }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("chat-blocked-reason").fetchSemanticsNodes().size == 1
            }
            assertEquals(source, chat.screen.value.openSessionId)
            compose.onNodeWithTag("chat-blocked-reason").assertExists()
            compose.onNodeWithTag("chat-timeline").performScrollToNode(hasTestTag("chat-message-toggle-$first"))
            compose.onNodeWithTag("chat-message-toggle-$first").performClick()
            compose.onNodeWithTag("chat-fork-$first").performClick()
            compose.onNodeWithTag("session-fork-confirm").performClick()
            compose.waitUntil(10_000) { chat.screen.value.openSessionId != source && chat.screen.value.isFork }
            assertEquals(
                "safe prefix",
                chat.screen.value.messages
                    .single()
                    .content,
            )
            chat.closeSession()
        }
}
