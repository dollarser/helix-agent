package com.hilex.app.ui

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.content.FileProvider
import androidx.test.espresso.Espresso
import com.hilex.app.MainActivity
import com.hilex.app.projects.createProjectFixture
import com.hilex.core.workspace.FileScopePath
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import com.hilex.ui.shared.R as SharedR

/** Real UI and Room, synthetic local files only; no model requests or device authorization changes. */
class ProjectDraftDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    @Suppress("LongMethod") // One owned conversation crosses picker, cache, membership and recreation.
    fun pickerPreservesInputAndAttachmentAcrossCancelSelectionCreationAndRecreation() =
        runBlocking<Unit> {
            compose.resetDeterministicUiState()
            val c = compose.container()
            val chat = c.chatService
            val projects = requireNotNull(c.projects)
            val project = c.storage.createProjectFixture("Choose-${UUID.randomUUID()}")
            val parent = ProjectParentFixture()
            val owned = mutableListOf(project)
            val file = compose.activity.filesDir.resolve("workspaces/app/work/project-draft-${UUID.randomUUID()}.txt")
            file.parentFile?.mkdirs()
            file.writeText("owned attachment")
            var id: String? = null
            try {
                compose.runOnIdle { id = chat.newUnassignedDraft() }
                compose.waitUntil(10_000) { chat.screen.value.openSessionId == id }
                val session = requireNotNull(id)
                compose.onNodeWithTag("chat-input").performTextReplacement("Keep this unsent question")
                Espresso.closeSoftKeyboard()
                val authority = "${compose.activity.packageName}.fileprovider"
                val uri = FileProvider.getUriForFile(compose.activity, authority, file)
                chat.stageAttachment(uri.toString(), session)
                compose.waitUntil(10_000) {
                    chat.screen.value.pendingAttachments
                        .isNotEmpty()
                }
                openProjectSettings()
                compose.onNodeWithTag("conversation-project-create").performClick()
                compose.onNodeWithTag("conversation-project-none").assertDoesNotExist()
                compose.onNodeWithTag("project-name").performTextReplacement("Cancelled project")
                Espresso.closeSoftKeyboard()
                androidx.test.platform.app.InstrumentationRegistry
                    .getInstrumentation()
                    .sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("project-name").fetchSemanticsNodes().isEmpty()
                }
                compose.onNodeWithTag("conversation-project-none").assertIsSelected()
                compose.onNodeWithText(compose.activity.getString(SharedR.string.common_cancel)).performClick()
                returnToConversation()
                compose.onNodeWithTag("chat-input").assertTextContains("Keep this unsent question")
                assertEquals(session, chat.screen.value.openSessionId)
                assertNull(c.storage.projects.forSession(session))
                openProjectSettings()
                compose.onNodeWithTag("conversation-project-$project").performClick()
                compose.waitUntil(10_000) { chat.screen.value.projectId == project }
                returnToConversation()
                val projectDirectory = chat.screen.value.directoryRef
                compose.onNodeWithTag("chat-conversation-details").performClick()
                compose.onNodeWithTag("session-settings-open").performClick()
                compose.onNodeWithTag("session-settings-directory").performScrollTo().performClick()
                compose.onNodeWithTag("session-directory-change").performClick()
                compose.onNodeWithTag("session-directory-cancel").performClick()
                assertEquals(projectDirectory, chat.screen.value.directoryRef)
                compose.onNodeWithTag("session-settings-directory").performScrollTo().performClick()
                compose.onNodeWithTag("session-directory-change").performClick()
                compose.onNodeWithTag("session-directory-private").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("session-directory-private").fetchSemanticsNodes().isEmpty()
                }
                assertEquals(project, chat.screen.value.projectId)
                val privateDirectory = chat.screen.value.directoryRef
                compose.onNodeWithTag("session-settings-directory").performScrollTo().performClick()
                compose.onNodeWithTag("session-directory-change").performClick()
                compose.onNodeWithTag("session-directory-project").performScrollTo().performClick()
                compose.waitUntil(10_000) {
                    chat.screen.value.directoryRef == projectDirectory &&
                        compose.onAllNodesWithTag("session-directory-project").fetchSemanticsNodes().isEmpty()
                }
                assertEquals(project, chat.screen.value.projectId)
                compose.onNodeWithTag("session-settings-directory").performScrollTo().performClick()
                compose.onNodeWithTag("session-directory-change").performClick()
                compose.onNodeWithTag("session-directory-private").performScrollTo().performClick()
                compose.waitUntil(10_000) {
                    chat.screen.value.directoryRef == privateDirectory &&
                        compose.onAllNodesWithTag("session-directory-private").fetchSemanticsNodes().isEmpty()
                }
                returnToConversation()
                val directory = chat.screen.value.directoryRef
                val attachment =
                    chat.screen.value.pendingAttachments
                        .single()
                        .id
                assertEquals(session, chat.screen.value.openSessionId)
                assertTrue(chat.selectConversationProject(session, project))
                assertEquals(directory, chat.screen.value.directoryRef)
                assertEquals(
                    attachment,
                    chat.screen.value.pendingAttachments
                        .single()
                        .id,
                )
                compose.onNodeWithTag("chat-input").assertTextContains("Keep this unsent question")
                openProjectSettings()
                compose.onNodeWithTag("conversation-project-create").performClick()
                val name = parent.freshName("Inline")
                compose.onNodeWithTag("project-name").performTextReplacement(name)
                Espresso.closeSoftKeyboard()
                parent.submit(compose)
                compose.waitUntil(10_000) {
                    chat.screen.value.projectId != project && chat.screen.value.projectId != null
                }
                val created = requireNotNull(chat.screen.value.projectId)
                owned += created
                val record = requireNotNull(c.storage.projects.find(created))
                val createdDirectory = FileScopePath(record.workspaceId, record.relativePath).toModelReference()
                assertEquals(session, chat.screen.value.openSessionId)
                assertEquals(createdDirectory, chat.screen.value.directoryRef)
                assertEquals(
                    attachment,
                    chat.screen.value.pendingAttachments
                        .single()
                        .id,
                )
                returnToConversation()
                assertEquals(
                    name,
                    c.storage.projects
                        .find(created)
                        ?.name,
                )
                compose.waitUntil(10_000) {
                    c.storage.composerDrafts
                        .get(session)
                        ?.text == "Keep this unsent question"
                }
                compose.activityRule.scenario.recreate()
                compose.waitUntil(10_000) { chat.screen.value.openSessionId == session }
                compose.onNodeWithTag("chat-input").assertTextContains("Keep this unsent question")
                assertEquals(
                    created,
                    c.storage.projects
                        .forSession(session)
                        ?.id,
                )
                assertEquals(
                    createdDirectory,
                    c.storage.sessions
                        .resolve(session)
                        .directoryRef,
                )
                assertEquals(createdDirectory, chat.screen.value.directoryRef)
                assertEquals(
                    attachment,
                    chat.screen.value.pendingAttachments
                        .single()
                        .id,
                )
                assertTrue(
                    c.storage.turns
                        .listBySession(session)
                        .isEmpty(),
                )
            } finally {
                chat.closeSession()
                id?.let { c.storage.deleteSessionPermanently(it) }
                owned.forEach {
                    c.storage.projects
                        .find(it)
                        ?.let { row -> projects.delete(row) }
                }
                file.delete()
                parent.close()
            }
        }

    private fun confirmProjectDecision(tag: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tag).performClick()
    }

    private fun openNamedProjectForm(name: String) {
        openProjectSettings()
        compose.onNodeWithTag("conversation-project-create").performClick()
        compose.onNodeWithTag("project-name").performTextReplacement(name)
        Espresso.closeSoftKeyboard()
    }

    @Test fun creatingFromAnExistingConversationKeepsItsSessionAndWorkingDirectory() =
        runBlocking<Unit> {
            compose.resetDeterministicUiState()
            val c = compose.container()
            val chat = c.chatService
            val session = UUID.randomUUID().toString()
            val parent = ProjectParentFixture()
            val name = parent.freshName("Existing")
            val row = c.storage.sessions.create(session, "Existing chat", null, null, System.currentTimeMillis())
            val directory = requireNotNull(row.directoryRef)
            var project: String? = null
            try {
                c.storage.messages.append("message-$session", session, null, "USER", "TEXT", "Earlier question")
                compose.runOnIdle { chat.openSession(session) }
                compose.waitUntil(10_000) { chat.screen.value.openSessionId == session && !chat.screen.value.isDraft }
                openNamedProjectForm(name)
                parent.seedFolder(name)
                parent.submit(compose)
                confirmProjectDecision("project-confirm-folder")
                assertTrue(parent.hasMarker(name))
                compose.waitUntil(10_000) {
                    c.storage.projects
                        .forSession(session)
                        ?.name == name
                }
                project = requireNotNull(c.storage.projects.forSession(session)).id
                compose.waitUntil(10_000) { chat.screen.value.projectId == project }
                returnToConversation()
                assertTrue(chat.selectConversationProject(session, null))
                openNamedProjectForm(name)
                compose.onNodeWithTag("project-save").performClick()
                confirmProjectDecision("project-use-existing")
                compose.waitUntil(10_000) {
                    c.storage.projects
                        .forSession(session)
                        ?.id == project
                }
                returnToConversation()
                assertTrue(parent.exists(name))
                assertEquals(session, chat.screen.value.openSessionId)
                assertEquals(directory, chat.screen.value.directoryRef)
                assertEquals(
                    directory,
                    c.storage.sessions
                        .resolve(session)
                        .directoryRef,
                )
            } finally {
                chat.closeSession()
                c.storage.deleteSessionPermanently(session)
                project?.let { c.storage.projects.find(it) }?.let { requireNotNull(c.projects).delete(it) }
                parent.close()
            }
        }

    @Test
    @Suppress("LongMethod") // Draft creation and failed materialization share one owned project fixture.
    fun projectEntriesKeepContextAndRejectUnavailableDirectory() =
        runBlocking<Unit> {
            compose.resetDeterministicUiState()
            compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            val c = compose.container()
            val chat = c.chatService
            val projects = requireNotNull(c.projects)
            val project = c.storage.createProjectFixture("Context-${UUID.randomUUID()}")
            val record = requireNotNull(c.storage.projects.find(project))
            val reference = FileScopePath(record.workspaceId, record.relativePath).toModelReference()
            val ids = mutableListOf<String>()
            try {
                val expected = chat.screen.value.openSessionId
                val first = requireNotNull(chat.newProjectDraft(project, expected))
                ids += first
                compose.waitUntil(10_000) { chat.screen.value.openSessionId == first && chat.screen.value.isDraft }
                assertNull(c.storage.sessions.find(first))
                assertEquals(project, chat.screen.value.projectId)
                assertEquals(reference, chat.screen.value.directoryRef)
                // Repeating an old action cannot replace the new draft.
                assertNull(chat.newProjectDraft(project, expected))
                chat.closeSession()
                compose.waitUntil(10_000) { chat.screen.value.openSessionId == null }
                assertNull(c.storage.sessions.find(first))
                val fileName = "project-file-${UUID.randomUUID()}.txt"
                val file = compose.activity.filesDir.resolve("workspaces/app/work/$fileName")
                file.parentFile?.mkdirs()
                file.writeText("project input")
                try {
                    val authority = "${compose.activity.packageName}.fileprovider"
                    val uri = FileProvider.getUriForFile(compose.activity, authority, file)
                    var opened: String? = null
                    val projectDraft = requireNotNull(chat.newProjectDraft(project, null))
                    ids += projectDraft
                    val handoff = FileConversationHandoff(chat) { opened = it }
                    assertTrue(handoff.attach(uri.toString(), projectDraft, false))
                    assertEquals(projectDraft, opened)
                    val second = requireNotNull(opened)
                    ids += second
                    compose.waitUntil(10_000) {
                        chat.screen.value.pendingAttachments
                            .isNotEmpty()
                    }
                    assertEquals(project, chat.screen.value.projectId)
                    assertEquals(reference, chat.screen.value.directoryRef)
                    assertEquals(1, chat.screen.value.pendingAttachments.size)
                    assertEquals(
                        second,
                        c.storage.sessions
                            .resolve(second)
                            .id,
                    )
                    val empty = requireNotNull(chat.newProjectDraft(project, second))
                    ids += empty
                    c.storage.workspaces.markUnavailable(record.workspaceId)
                    assertNull(chat.materializeDraftSession(empty))
                    assertTrue(chat.screen.value.isDraft)
                    assertEquals(reference, chat.screen.value.directoryRef)
                    assertNull(c.storage.sessions.find(empty))
                    assertTrue(runCatching { chat.newProjectDraft(project, empty) }.isFailure)
                    assertEquals(empty, chat.screen.value.openSessionId)
                } finally {
                    file.delete()
                }
            } finally {
                chat.closeSession()
                ids.forEach {
                    c.storage.sessions
                        .find(it)
                        ?.let { _ -> c.storage.deleteSessionPermanently(it) }
                }
                c.storage.projects
                    .find(project)
                    ?.let { projects.delete(it) }
            }
        }

    private fun openProjectSettings() {
        compose.onNodeWithTag("conversation-project").assertDoesNotExist()
        compose.onNodeWithTag("chat-conversation-details").performClick()
        compose.onNodeWithTag("session-settings-open").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("conversation-project").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("conversation-project").performScrollTo().performClick()
    }

    private fun returnToConversation() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(
            10_000,
        ) { compose.onAllNodesWithTag("screen-session-settings").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("conversation-project").assertDoesNotExist()
        compose.onNodeWithTag("conversation-directory").assertDoesNotExist()
    }
}
