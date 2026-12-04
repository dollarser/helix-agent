package com.hilex.app.ui

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.espresso.Espresso
import com.hilex.app.MainActivity
import com.hilex.app.projects.createProjectFixture
import com.hilex.app.provider.LoopbackModelServer
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.test.TransferTestDocumentsProvider
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class DraftProjectShortcutDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun choosingClearingAndCreatingKeepTheSameComposer() =
        runBlocking<Unit> {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            val name = "Shortcut-${UUID.randomUUID()}"
            val project = storage.createProjectFixture(name)
            val session = requireNotNull(chat.newUnassignedDraft())
            val parent = ProjectParentFixture()
            val createdName = parent.freshName("Shortcut")
            try {
                compose.waitUntil(WAIT) { chat.screen.value.openSessionId == session }
                awaitShortcut()
                compose.onNodeWithTag(SHORTCUT).performClick()
                compose.onNodeWithTag("conversation-project-none").assertIsSelected()
                compose.onNodeWithTag("conversation-project-$project").performScrollTo().performClick()
                compose.waitUntil(WAIT) { chat.screen.value.projectId == project }
                compose.onNodeWithTag(SHORTCUT).assertTextContains(name)
                compose.onNodeWithTag("chat-input").performTextReplacement("Keep this question")
                Espresso.closeSoftKeyboard()
                assertEquals(session, chat.materializeDraftSession(session))
                chat.stageAttachment("content://${TransferTestDocumentsProvider.authority()}/document/honest", session)
                compose.waitUntil(WAIT) { chat.screen.value.pendingAttachments.size == 1 }
                val attachment =
                    chat.screen.value.pendingAttachments
                        .single()
                        .id

                compose.onNodeWithTag(SHORTCUT).performClick()
                compose.onNodeWithTag("conversation-project-none").performClick()
                compose.waitUntil(WAIT) { chat.screen.value.projectId == null }
                assertComposerPreserved(session, attachment)

                compose.onNodeWithTag(SHORTCUT).performClick()
                compose.onNodeWithTag("conversation-project-create").performClick()
                compose.onNodeWithTag("project-name").performTextReplacement(createdName)
                Espresso.closeSoftKeyboard()
                parent.submit(compose, cancelBeforeChoosing = false)
                compose.waitUntil(WAIT) { storage.projects.forSession(session)?.name == createdName }
                compose.onNodeWithTag(SHORTCUT).assertTextContains(createdName)
                assertComposerPreserved(session, attachment)
                compose.onNodeWithTag("conversation-directory").assertDoesNotExist()
            } finally {
                val created = storage.projects.forSession(session)?.takeIf { it.name == createdName }
                chat.closeSession()
                storage.deleteSessionPermanently(session)
                val projects = requireNotNull(container.projects)
                created?.let { projects.delete(it) }
                storage.projects.find(project)?.let { projects.delete(it) }
                parent.close()
            }
        }

    @Test
    fun firstAcceptedMessageHidesShortcut() =
        runBlocking<Unit> {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                server.forceTextResponses = true
                val providers = container.providerService
                val model = "fixture-model-a"
                val provider =
                    providers.create(
                        ProviderDraft(
                            null,
                            "Shortcut fixture",
                            ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                            NormalizedEndpoint.parse("http://127.0.0.1:${server.port}/v1"),
                            model,
                            "{}",
                            false,
                        ),
                        null,
                    )
                var ownedSession: String? = null
                try {
                    assertTrue(providers.runConnectionTest(provider) is ProbeOutcome.Ok)
                    val session = chat.createSession("First send", provider, model)
                    ownedSession = session
                    chat.openSession(session)
                    compose.waitUntil(WAIT) { chat.screen.value.openSessionId == session }
                    awaitShortcut()
                    compose.onNodeWithTag("chat-input").performTextReplacement("First message")
                    Espresso.closeSoftKeyboard()
                    compose.onNodeWithTag("chat-send").performClick()
                    compose.waitUntil(WAIT) {
                        container.storage.messages
                            .listBySession(session)
                            .any { it.role == "USER" } &&
                            !chat.screen.value.isNewConversation && !chat.screen.value.isSending
                    }
                    compose.onNodeWithTag(SHORTCUT).assertDoesNotExist()
                    compose.onNodeWithTag("conversation-directory").assertDoesNotExist()
                    assertEquals(session, chat.screen.value.openSessionId)
                    // A revision can hide all visible history without making this a fresh conversation.
                    container.storage.messages.supersedeFrom(session, 0, UUID.randomUUID().toString())
                    chat.refreshScreen()
                    compose.waitUntil(WAIT) {
                        chat.screen.value.messages
                            .isEmpty()
                    }
                    assertTrue(!chat.screen.value.isNewConversation)
                    compose.onNodeWithTag(SHORTCUT).assertDoesNotExist()
                } finally {
                    ownedSession?.let { id ->
                        chat.closeSession()
                        container.storage.deleteSessionPermanently(id)
                    }
                    providers.delete(provider)
                }
            }
        }

    private fun assertComposerPreserved(
        session: String,
        attachment: String,
    ) {
        val screen =
            compose
                .container()
                .chatService.screen.value
        compose.onNodeWithTag("chat-input").assertTextContains("Keep this question")
        assertEquals(session, screen.openSessionId)
        assertEquals(attachment, screen.pendingAttachments.single().id)
    }

    private fun awaitShortcut() {
        compose.waitUntil(WAIT) {
            compose.onAllNodes(hasTestTag(SHORTCUT) and isEnabled()).fetchSemanticsNodes().size == 1
        }
    }

    private companion object {
        const val SHORTCUT = "chat-draft-project"
        const val WAIT = 20_000L
    }
}
