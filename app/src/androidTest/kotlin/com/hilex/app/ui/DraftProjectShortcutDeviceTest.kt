package com.hilex.app.ui

import androidx.compose.ui.test.assertIsDisplayed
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
import com.hilex.core.workspace.FileScopePath
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
                val shortcut = compose.onNodeWithTag(SHORTCUT)
                val chooseLeft = shortcut.fetchSemanticsNode().positionInRoot.x
                shortcut.performClick()
                compose.onNodeWithTag("conversation-project-none").assertIsSelected()
                compose.onNodeWithTag("conversation-project-$project").performScrollTo().performClick()
                compose.waitUntil(WAIT) { chat.screen.value.projectId == project }
                shortcut.assertTextContains(name)
                assertEquals(chooseLeft, shortcut.fetchSemanticsNode().positionInRoot.x, 1f)
                compose.onNodeWithTag("chat-input").performTextReplacement("Keep this question")
                Espresso.closeSoftKeyboard()
                assertEquals(session, chat.materializeDraftSession(session))
                chat.stageAttachment("content://${TransferTestDocumentsProvider.authority()}/document/honest", session)
                compose.waitUntil(WAIT) { chat.screen.value.pendingAttachments.size == 1 }
                val attachment =
                    chat.screen.value.pendingAttachments
                        .single()
                        .id

                compose.onNodeWithTag(SHORTCUT).performScrollTo().performClick()
                compose.onNodeWithTag("conversation-project-none").performClick()
                compose.waitUntil(WAIT) { chat.screen.value.projectId == null }
                assertComposerPreserved(session, attachment)

                compose.onNodeWithTag(SHORTCUT).performScrollTo().performClick()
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
    @Suppress("LongMethod") // One accepted first send establishes the project for the subsequent drafts.
    fun firstAcceptedMessageHidesShortcutAndNewDraftCanClearItsInheritedProject() =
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
                val project = container.storage.createProjectFixture("Inherited-${UUID.randomUUID()}")
                var ownedSession: String? = null
                try {
                    assertTrue(providers.runConnectionTest(provider) is ProbeOutcome.Ok)
                    val session = chat.createSession("First send", provider, model)
                    ownedSession = session
                    chat.openSession(session)
                    compose.waitUntil(WAIT) { chat.screen.value.openSessionId == session }
                    awaitShortcut()
                    compose.onNodeWithTag(SHORTCUT).performScrollTo().performClick()
                    compose.onNodeWithTag("conversation-project-$project").performScrollTo().performClick()
                    compose.waitUntil(WAIT) { chat.screen.value.projectId == project }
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
                    assertInheritedDraftCanClearProject(project, session)
                } finally {
                    ownedSession?.let { id ->
                        chat.closeSession()
                        container.storage.deleteSessionPermanently(id)
                    }
                    container.storage.projects.find(project)?.let {
                        container.storage.projects.delete(project, it.revision)
                    }
                    providers.delete(provider)
                }
            }
        }

    private fun assertInheritedDraftCanClearProject(
        project: String,
        source: String,
    ) {
        val container = compose.container()
        val record = requireNotNull(container.storage.projects.find(project))
        val chat = container.chatService

        fun openInheritedDraft(previous: String): String {
            compose.navigateTo(CONVERSATION_HISTORY_ROUTE)
            compose.clickHistoryItem("history-new-chat")
            compose.waitUntil(WAIT) {
                val screen = chat.screen.value
                screen.isDraft && screen.openSessionId != previous && screen.projectId == project
            }
            compose.onNodeWithTag(SHORTCUT).assertTextContains(record.name)
            assertEquals(
                FileScopePath(record.workspaceId, record.relativePath).toModelReference(),
                chat.screen.value.directoryRef,
            )
            return requireNotNull(chat.screen.value.openSessionId)
        }
        val draft = openInheritedDraft(source)
        compose.onNodeWithTag("chat-input").performTextReplacement("Keep my question")
        Espresso.closeSoftKeyboard()
        val clear = compose.onNodeWithTag("chat-draft-project-clear").performScrollTo().assertIsDisplayed()
        val clearBounds = clear.fetchSemanticsNode().boundsInRoot
        val nameBounds =
            compose
                .onNodeWithTag(SHORTCUT)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue("Clear must follow the project name", nameBounds.right <= clearBounds.left)
        clear.performClick()
        compose.waitUntil(WAIT) { chat.screen.value.projectId == null && chat.screen.value.directoryRef == null }
        assertEquals(draft, chat.screen.value.openSessionId)
        assertTrue(chat.screen.value.isDraft)
        assertNull(container.storage.sessions.find(draft))
        compose.onNodeWithTag("chat-input").assertTextContains("Keep my question")
        compose.onNodeWithTag("chat-draft-project-clear").assertDoesNotExist()
        assertEquals(
            project,
            container.storage.projects
                .forSession(source)
                ?.id,
        )
        openInheritedDraft(draft)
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
