package com.hilex.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import com.hilex.app.MainActivity
import com.hilex.app.R
import com.hilex.app.projects.createProjectFixture
import com.hilex.app.projects.createProjectSessionFixture
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.workspace.FileScopePath
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class ProjectConversationListDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun projectAndChatSearchRestoreTheirSourceAndMovingKeepsTheDirectory() {
        compose.resetDeterministicUiState()
        val db = compose.container().storage
        val name = "History-${UUID.randomUUID()}"
        val project = db.createProjectFixture(name)
        val empty = db.createProjectFixture("$name-empty")
        val session = createProjectSessionFixture(db, project, null, null)
        val directory = db.sessions.resolve(session).directoryRef
        try {
            compose.navigateTo(CONVERSATION_HISTORY_ROUTE)
            compose.clickHistoryItem("history-project-$project")
            compose.clickHistoryItem("chat-session-$session")
            awaitTag("chat-header")
            back()
            compose.clickHistoryItem("chat-session-menu-$session")
            compose.onNodeWithTag("history-move-$session").performClick()
            verifyBusyMoveRejected(db, session, project)
            compose.onNodeWithTag("history-move-none").performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { db.projects.forSession(session) == null }
            compose.clickHistoryItem("history-project-$project")
            compose.clickHistoryItem("chat-session-menu-$session")
            compose.onNodeWithTag("history-move-$session").performClick()
            compose.onNodeWithTag("history-move-to-$project").performScrollTo().performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { db.projects.forSession(session)?.id == project }
            assertEquals(directory, db.sessions.resolve(session).directoryRef)
            compose.clickHistoryItem("history-project-$empty")
            compose.searchHistory(name)
            compose.clickHistoryItem("chat-session-hit-$session")
            awaitTag("chat-header")
            back()
            compose.clickHistoryItem("history-project-hit-$project")
            compose.clickHistoryItem("chat-session-$session")
            awaitTag("chat-header")
            back()
            showItem("chat-session-$session")
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                val search =
                    compose
                        .container()
                        .chatService.sessionSearch.value
                search.query == name && search.hits.any { it.sessionId == session }
            }
            showItem("chat-session-hit-$session")
            compose.clickHistoryItem("history-project-hit-$project")
            assertItemAbsent("chat-session-$session")
            showItem("history-project-hit-$empty")
        } finally {
            listOf(project, empty).forEach { db.projects.delete(it, requireNotNull(db.projects.find(it)).revision) }
            db.sessions.archive(session, System.currentTimeMillis())
        }
    }

    @Test
    fun rootProjectActionsCancelCreationOrOpenAnExplicitProjectDraft() {
        compose.resetDeterministicUiState()
        val c = compose.container()
        val db = c.storage
        val project = db.createProjectFixture("Explicit-${UUID.randomUUID()}")
        val record = requireNotNull(db.projects.find(project))
        try {
            compose.navigateTo(CONVERSATION_HISTORY_ROUTE)
            compose.clickHistoryItem("history-create-project")
            awaitTag("project-name")
            val cancel = compose.activity.getString(com.hilex.ui.shared.R.string.common_cancel)
            compose.onNodeWithText(cancel).performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                compose.onAllNodesWithTag("project-name").fetchSemanticsNodes().isEmpty()
            }
            compose.clickHistoryItem("history-project-new-$project")
            awaitTag("chat-header")
            assertEquals(project, c.chatService.screen.value.projectId)
            assertEquals(
                FileScopePath(record.workspaceId, record.relativePath).toModelReference(),
                c.chatService.screen.value.directoryRef,
            )
        } finally {
            db.projects.delete(project, record.revision)
        }
    }

    @Test
    fun projectRowPlusCreatesASessionInThatProjectFromRootAndSearch() {
        compose.resetDeterministicUiState()
        val c = compose.container()
        val name = "Row-${UUID.randomUUID()}"
        val project = c.storage.createProjectFixture(name)
        val record = requireNotNull(c.storage.projects.find(project))
        val created = mutableListOf<String>()
        try {
            compose.navigateTo(CONVERSATION_HISTORY_ROUTE)
            repeat(2) { index ->
                if (index == 1) compose.searchHistory(name)
                compose.clickHistoryItem("history-project-new-$project")
                awaitTag("chat-header")
                val id = requireNotNull(c.chatService.screen.value.openSessionId)
                assertEquals(id, runBlocking { c.chatService.materializeDraftSession(id) })
                created += id
                assertEquals(
                    project,
                    c.storage.projects
                        .forSession(id)
                        ?.id,
                )
                assertEquals(
                    FileScopePath(record.workspaceId, record.relativePath).toModelReference(),
                    c.storage.sessions
                        .resolve(id)
                        .directoryRef,
                )
                compose.navigateTo(CONVERSATION_HISTORY_ROUTE)
                assertItemAbsent("chat-session-$id")
                compose.clickHistoryItem("history-project-$project")
                showItem("chat-session-$id")
                compose.clickHistoryItem("history-project-$project")
            }
            assertEquals(2, created.distinct().size)
        } finally {
            created.forEach { c.storage.sessions.archive(it, System.currentTimeMillis()) }
            c.storage.projects.delete(project, record.revision)
        }
    }

    @Test
    fun rootShowsUngroupedAndEachProjectExpandsIndependently() {
        compose.resetDeterministicUiState()
        val db = compose.container().storage
        val first = db.createProjectFixture("First-${UUID.randomUUID()}")
        val second = db.createProjectFixture("Second-${UUID.randomUUID()}")
        val a = createProjectSessionFixture(db, first, null, null)
        val b = createProjectSessionFixture(db, second, null, null)
        val plain = UUID.randomUUID().toString()
        db.sessions.create(plain, "Ungrouped", null, null, System.currentTimeMillis())
        try {
            compose.navigateTo(CONVERSATION_HISTORY_ROUTE)
            showItem("chat-session-$plain")
            assertItemAbsent("chat-session-$a")
            assertItemAbsent("chat-session-$b")
            compose.clickHistoryItem("history-project-$first")
            showItem("chat-session-$a")
            assertItemAbsent("chat-session-$b")
            compose.clickHistoryItem("history-project-$second")
            showItem("chat-session-$a")
            showItem("chat-session-$b")
            compose.clickHistoryItem("history-project-settings-$second")
            awaitTag("project-name")
            val name = requireNotNull(db.projects.find(second)).name
            compose.onNodeWithTag("project-name").assertTextContains(name).performTextReplacement("Not saved")
            val changeDirectory = compose.activity.getString(R.string.workspace_change_directory)
            compose.onNodeWithText(changeDirectory).performScrollTo().assertIsDisplayed()
            val cancel = compose.activity.getString(com.hilex.ui.shared.R.string.common_cancel)
            compose.onNodeWithText(cancel).performClick()
            awaitTag("chat-session-list")
            assertEquals(name, requireNotNull(db.projects.find(second)).name)
            showItem("chat-session-$a")
            showItem("chat-session-$b")
            compose.clickHistoryItem("history-project-$first")
            assertItemAbsent("chat-session-$a")
            showItem("chat-session-$b")
            showItem("chat-session-$plain")
        } finally {
            listOf(first, second).forEach { db.projects.delete(it, requireNotNull(db.projects.find(it)).revision) }
            listOf(a, b, plain).forEach { db.sessions.archive(it, System.currentTimeMillis()) }
        }
    }

    @Test
    fun renamedMemberRemainsInItsFolderAcrossSessionArchiveAndRestore() {
        compose.resetDeterministicUiState()
        val db = compose.container().storage
        val project = db.createProjectFixture("Archive-${UUID.randomUUID()}")
        val member = createProjectSessionFixture(db, project, null, null)
        val title = "Renamed-$member"
        try {
            compose.navigateTo(CONVERSATION_HISTORY_ROUTE)
            compose.clickHistoryItem("history-project-$project")
            compose.clickHistoryItem("chat-session-menu-$member")
            val rename = compose.activity.getString(com.hilex.feature.conversation.R.string.chat_rename)
            compose.onNodeWithText(rename).performClick()
            compose.onNodeWithTag("session-title").performTextReplacement(title)
            compose.onNodeWithTag("session-rename-save").performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { db.sessions.resolve(member).title == title }
            compose.clickHistoryItem("chat-session-menu-$member")
            compose.onNodeWithTag("chat-archive").performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { db.sessions.resolve(member).archivedAt != null }
            assertEquals(project, db.projects.forSession(member)?.id)
            assertItemAbsent("chat-session-$member")
            compose.clickHistoryItem("chat-archive-list-toggle")
            compose.clickHistoryItem("chat-session-menu-$member")
            compose.onNodeWithTag("chat-restore").performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { db.sessions.resolve(member).archivedAt == null }
            compose.clickHistoryItem("chat-archive-list-toggle")
            showItem("chat-session-$member")
            compose.onNodeWithText(title).assertIsDisplayed()
            assertEquals(project, db.projects.forSession(member)?.id)
        } finally {
            db.projects.delete(project, requireNotNull(db.projects.find(project)).revision)
            db.deleteSessionPermanently(member)
        }
    }

    private fun showItem(tag: String) {
        compose.onNodeWithTag("chat-session-list").performScrollToNode(hasTestTag(tag))
        compose.onNodeWithTag(tag).assertIsDisplayed()
    }

    private fun assertItemAbsent(tag: String) {
        // An off-screen lazy item is also absent from the current semantics tree. Search the entire list.
        val error =
            assertThrows(AssertionError::class.java) {
                compose.onNodeWithTag("chat-session-list").performScrollToNode(hasTestTag(tag))
            }
        assertTrue(error.message, error.message.orEmpty().contains("No node found that matches"))
    }

    private fun verifyBusyMoveRejected(
        db: HelixStorage,
        session: String,
        project: String,
    ) {
        val turn = db.turns.start("history-${UUID.randomUUID()}", session, System.currentTimeMillis())
        try {
            compose.onNodeWithTag("history-move-none").performClick()
            val message = compose.activity.getString(R.string.project_busy)
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(project, db.projects.forSession(session)?.id)
        } finally {
            val cancelling = db.turns.updateState(turn, TurnState.CANCELLING, 0, null, null)
            db.turns.updateState(cancelling, TurnState.CANCELLED, 0, System.currentTimeMillis(), null)
        }
    }

    private fun back() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun awaitTag(tag: String) {
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tag).assertIsDisplayed()
    }
}
