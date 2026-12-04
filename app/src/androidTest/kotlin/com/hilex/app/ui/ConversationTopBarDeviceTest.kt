package com.hilex.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.hilex.app.MainActivity
import com.hilex.app.R
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ConversationTopBarDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun conversationOwnsTheTopAndNavigationRemainsReachable() {
        compose.resetDeterministicUiState()
        val chat = compose.container().chatService
        compose.onNodeWithTag("shell-top-bar").assertDoesNotExist()
        compose.onNodeWithTag("chat-header").assertIsDisplayed()
        compose.onNodeWithTag("shell-top-bar").assertDoesNotExist()
        val page = compose.onNodeWithTag("screen-sessions").getUnclippedBoundsInRoot()
        val header = compose.onNodeWithTag("chat-header").getUnclippedBoundsInRoot()
        assertEquals("No extra title or controls above the conversation header", page.top, header.top)
        captureChatLayout(compose.activity, "refactor-conversation")
        compose.onNodeWithTag("chat-conversation-details").performClick()
        compose.onNodeWithTag("chat-conversation-details-sheet").assertIsDisplayed()
        compose.waitForIdle()
        captureChatLayout(compose.activity, "refactor-session-sheet")
        compose.onNodeWithTag("chat-conversation-details-close").performClick()
        compose.onNodeWithTag("chat-composer-options").performClick()
        compose.onNodeWithTag("chat-composer-options-sheet").assertIsDisplayed()
        compose.waitForIdle()
        captureChatLayout(compose.activity, "refactor-composer-sheet")
        compose.onNodeWithTag("chat-composer-options-close").performClick()
        compose.onNodeWithTag("open-navigation").assertIsDisplayed()
        compose.navigateTo("settings")
        compose.onNodeWithTag("shell-top-bar").assertIsDisplayed()
        compose.navigateTo("sessions")
        compose.onNodeWithTag("chat-header").assertIsDisplayed()
        compose.onNodeWithTag("chat-back").assertDoesNotExist()
        compose.navigateTo(CONVERSATION_HISTORY_ROUTE)
        compose.onNodeWithTag("chat-session-list").assertIsDisplayed()
        compose.onNodeWithTag("navigate-back").assertIsDisplayed()
        compose.onNodeWithTag("open-navigation").assertDoesNotExist()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            compose.onAllNodesWithTag("chat-header").fetchSemanticsNodes().isNotEmpty()
        }
        val beforeNew = chat.screen.value.openSessionId
        compose.onNodeWithTag("chat-new-session").performClick()
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            chat.screen.value.isDraft && chat.screen.value.openSessionId != beforeNew
        }
        compose.onNodeWithTag("chat-conversation-details").performClick()
        assertEquals(1, compose.onAllNodesWithTag("chat-new-session").fetchSemanticsNodes().size)
        compose.onNodeWithTag("chat-conversation-details-close").performClick()
        compose.onNodeWithTag("chat-header").assertIsDisplayed()
        chat.closeSession()
    }

    @Test fun conversationMenuOpensBoundDirectory(): Unit =
        runBlocking {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { chat.screen.value.isDraft }
            compose.onNodeWithTag("chat-conversation-details").performClick()
            compose.onNodeWithTag("chat-working-directory-open").assertDoesNotExist()
            compose.onNodeWithTag("chat-conversation-details-close").performClick()
            assertTrue(chat.saveDraftForGoal("Workspace menu fixture"))
            val reference = requireNotNull(chat.screen.value.directoryRef)
            val path =
                com.hilex.core.workspace.FileScopePath
                    .fromModelReference(reference)
            val marker = "workspace-marker.txt"
            val created = container.fileManager.createFile(path.scopeId, path.relativePath, marker)
            assertTrue(created.toString(), created is com.hilex.app.files.FileManagerService.FileOpResult.Ok)
            val label =
                container.fileManager
                    .sources()
                    .first { it.scopeId == path.scopeId }
                    .displayName
            compose.onNodeWithTag("chat-conversation-details").performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                compose
                    .onAllNodes(hasTestTag("chat-working-directory-open") and hasText(label))
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            compose.onNodeWithTag("chat-working-directory-open").performScrollTo().performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                compose.onAllNodesWithTag("files-entry-$marker").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("files-entry-$marker").assertIsDisplayed()
        }

    @Test fun destinationHeadersAndRealExtensionsAreReachable() {
        compose.resetDeterministicUiState()
        val chatBounds = compose.onNodeWithTag("chat-header").getUnclippedBoundsInRoot()
        val height = chatBounds.bottom - chatBounds.top
        listOf("files", "browser", "models", "extensions", "settings").forEach { route ->
            compose.navigateTo(route)
            compose.onNodeWithTag("open-navigation").assertIsDisplayed()
            val bounds = compose.onNodeWithTag("shell-top-bar").getUnclippedBoundsInRoot()
            assertEquals(height, bounds.bottom - bounds.top)
        }
        listOf("setup", "setup/readiness", "settings/system-permissions", "settings/audit").forEach { route ->
            compose.navigateTo(route)
            compose.onNodeWithTag("navigate-back").assertIsDisplayed()
            compose.onNodeWithTag("open-navigation").assertDoesNotExist()
            val bounds = compose.onNodeWithTag("shell-top-bar").getUnclippedBoundsInRoot()
            assertEquals(height, bounds.bottom - bounds.top)
        }
        compose.navigateTo("extensions")
        compose.onNodeWithTag("extensions-tab-manage").performScrollTo().performClick()
        compose.onNodeWithTag("extensions-add").performScrollTo().performClick()
        compose.onNodeWithTag("plugins-authoring").performScrollTo().performClick()
        compose.onNodeWithTag("skill-creator-open").performScrollTo().performClick()
        compose.onNodeWithTag("skill-creator-name").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("skill-creator-open").performScrollTo().performClick()
        compose.onNodeWithTag("plugins-skill-import").performScrollTo().performClick()
        compose.onNodeWithTag("skill-installer-path").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("connector-paste").performScrollTo().performClick()
        compose.onNodeWithTag("connector-json").performScrollTo().assertIsDisplayed()
        compose.navigateTo("sessions")
        compose.container().chatService.closeSession()
    }

    @Test fun archivedSessionIsRetainedInItsOwnList(): Unit =
        runBlocking {
            compose.resetDeterministicUiState()
            val chat = compose.container().chatService
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { chat.screen.value.isDraft }
            val id = requireNotNull(chat.screen.value.openSessionId)
            assertTrue(chat.saveDraftForGoal("Archive label fixture"))
            val originalTitle =
                compose
                    .container()
                    .storage.sessions
                    .resolve(id)
                    .title
            chat.closeSession()
            chat.archiveSession(id)
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { chat.sessions.value.any { it.id == id && it.isArchived } }
            compose.navigateTo(CONVERSATION_HISTORY_ROUTE)
            compose.onNodeWithTag("chat-session-$id").assertDoesNotExist()
            compose.onNodeWithTag("chat-archive-list-toggle").performClick()
            assertTrue(
                compose
                    .container()
                    .storage.sessions
                    .resolve(id)
                    .archivedAt != null,
            )
            compose.onNodeWithTag("chat-session-menu-$id").performScrollTo().performClick()
            compose.onNodeWithTag("chat-restore").performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { chat.sessions.value.any { it.id == id && !it.isArchived } }
            compose.onNodeWithTag("chat-session-$id").assertDoesNotExist()
            compose.onNodeWithTag("chat-archive-list-toggle").performClick()
            compose.onNodeWithTag("chat-session-$id").performScrollTo().assertIsDisplayed()
            assertEquals(
                originalTitle,
                compose
                    .container()
                    .storage.sessions
                    .resolve(id)
                    .title,
            )
            chat.archiveSession(id)
        }

    @Test fun draftTitleCanBeEditedWithoutSavingAnEmptySession() =
        runBlocking {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { chat.screen.value.isDraft }
            val id = requireNotNull(chat.screen.value.openSessionId)
            compose.onNodeWithTag("chat-conversation-details").performClick()
            compose.onNodeWithTag("session-rename-open").performClick()
            compose.onNodeWithTag("session-title").performTextReplacement("My chosen title")
            compose.onNodeWithTag("session-rename-save").performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { chat.screen.value.sessionTitle == "My chosen title" }
            assertTrue(storage.sessions.list().none { it.id == id })
            try {
                assertTrue(chat.saveDraftForGoal("First message should not replace my title"))
                assertEquals("My chosen title", storage.sessions.resolve(id).title)
                chat.closeSession()
                chat.openSession(id)
                compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { chat.screen.value.sessionTitle == "My chosen title" }
            } finally {
                chat.closeSession()
                if (storage.sessions.find(id)?.archivedAt == null) {
                    storage.sessions.archive(id, System.currentTimeMillis())
                }
            }
        }
}
