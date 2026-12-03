package com.hilex.app.ui

import androidx.compose.ui.test.assertIsDisplayed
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
import com.helix.core.model.TurnState
import com.helix.core.storage.HelixStorage
import com.helix.core.workspace.FileScopePath
import com.hilex.app.MainActivity
import com.hilex.app.R
import com.hilex.app.projects.createProjectFixture
import com.hilex.app.projects.createProjectSessionFixture
import org.junit.Assert.assertEquals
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
            clickItem("history-project-$project")
            clickItem("chat-session-$session")
            awaitTag("chat-header")
            back()
            clickItem("chat-session-menu-$session")
            compose.onNodeWithTag("history-move-$session").performClick()
            verifyBusyMoveRejected(db, session, project)
            compose.onNodeWithTag("history-move-none").performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { db.projects.forSession(session) == null }
            back()
            clickItem("chat-session-menu-$session")
            compose.onNodeWithTag("history-move-$session").performClick()
            compose.onNodeWithTag("history-move-to-$project").performScrollTo().performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { db.projects.forSession(session)?.id == project }
            assertEquals(directory, db.sessions.resolve(session).directoryRef)
            clickItem("history-project-$empty")
            search(name)
            clickItem("chat-session-hit-$session")
            awaitTag("chat-header")
            back()
            clickItem("history-project-hit-$project")
            clickItem("chat-session-$session")
            awaitTag("chat-header")
            back()
            back()
            clickItem("history-project-hit-$empty")
            awaitTag("history-new-in-group")
        } finally {
            listOf(project, empty).forEach { db.projects.delete(it, requireNotNull(db.projects.find(it)).revision) }
            db.sessions.archive(session, System.currentTimeMillis())
        }
    }

    @Test
    fun creatingInEachGroupUsesItsExplicitContext() {
        compose.resetDeterministicUiState()
        val c = compose.container()
        val db = c.storage
        val project = db.createProjectFixture("Explicit-${UUID.randomUUID()}")
        val record = requireNotNull(db.projects.find(project))
        try {
            compose.navigateTo(CONVERSATION_HISTORY_ROUTE)
            clickItem("history-create")
            compose.onNodeWithTag("history-create-project").performClick()
            awaitTag("project-name")
            val cancel = compose.activity.getString(com.helix.ui.shared.R.string.common_cancel)
            compose.onNodeWithText(cancel).performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                compose.onAllNodesWithTag("project-name").fetchSemanticsNodes().isEmpty()
            }
            clickItem("history-project-$project")
            clickItem("history-new-in-group")
            awaitTag("chat-header")
            assertEquals(project, c.chatService.screen.value.projectId)
            assertEquals(
                FileScopePath(record.workspaceId, record.relativePath).toModelReference(),
                c.chatService.screen.value.directoryRef,
            )
            back()
            back()
            clickItem("history-create")
            compose.onNodeWithTag("history-new-in-group").performClick()
            awaitTag("chat-header")
            assertEquals(null, c.chatService.screen.value.projectId)
        } finally {
            db.projects.delete(project, record.revision)
        }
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

    private fun search(text: String) {
        compose.onNodeWithTag("chat-session-list").performScrollToNode(hasTestTag("chat-session-search-field"))
        compose.onNodeWithTag("chat-session-search-field").performTextReplacement(text)
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            !compose
                .container()
                .chatService.sessionSearch.value.loading
        }
    }

    private fun clickItem(tag: String) {
        awaitTag("chat-session-list")
        compose.onNodeWithTag("chat-session-list").performScrollToNode(hasTestTag(tag))
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    private fun awaitTag(tag: String) {
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tag).assertIsDisplayed()
    }
}
