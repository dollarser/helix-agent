package com.helix.app.ui

import android.content.Intent
import android.content.IntentFilter
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.app.MainActivity
import com.helix.app.projects.createProjectFixture
import com.helix.app.projects.createProjectSessionFixture
import com.helix.core.workspace.FileScopePath
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** Real application services/Room and production UI; no provider or external account is used. */
class ProjectLifecycleUiDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun openingMemberChatReturnsThroughProjectDetailsManagementAndHistory() {
        compose.resetDeterministicUiState()
        val container = compose.container()
        val db = container.storage
        val project = db.createProjectFixture("Navigation-${java.util.UUID.randomUUID()}")
        val member = createProjectSessionFixture(db, project, null, null)
        try {
            compose.navigateTo(PROJECT_MANAGEMENT_ROUTE)
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                compose.onAllNodesWithTag("project-$project").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("project-$project").performClick()
            val open = compose.activity.getString(com.helix.app.R.string.project_open_session)
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                compose.onAllNodesWithText(open).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(open).performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                compose.onAllNodesWithTag("chat-input").fetchSemanticsNodes().isNotEmpty() &&
                    container.chatService.screen.value.openSessionId == member
            }
            listOf("screen-project-detail", "screen-projects", "history-manage-projects").forEach { tag ->
                Espresso.pressBack()
                compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                    compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag(tag).assertIsDisplayed()
            }
        } finally {
            db.projects.delete(project, requireNotNull(db.projects.find(project)).revision)
            db.sessions.archive(member, System.currentTimeMillis())
        }
    }

    @Test
    fun authorizedNameOnlyCreateOpensProjectDraftWithoutPickerOrNewGrant() =
        runBlocking<Unit> {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val service = requireNotNull(container.projects)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            ProjectParentFixture().use { parent ->
                if (InstrumentationRegistry.getArguments().getString("projectRootAccess") == "granted") {
                    check(!parent.needsGrant())
                } else {
                    org.junit.Assume.assumeFalse(parent.needsGrant())
                }
                val name = parent.freshName("NameOnly")
                val registry = container.featureFiles.grantStore

                fun permissions() =
                    compose.activity.contentResolver.persistedUriPermissions
                        .map { Triple(it.uri, it.isReadPermission, it.isWritePermission) }
                        .toSet()
                val permissionsBefore = permissions()
                val registeredBefore = registry.list().toSet()
                val picker = instrumentation.addMonitor(IntentFilter(Intent.ACTION_OPEN_DOCUMENT_TREE), null, true)
                try {
                    compose.navigateTo(PROJECT_MANAGEMENT_ROUTE)
                    compose.onNodeWithTag("project-create").performClick()
                    compose.onNodeWithTag("project-name").performTextReplacement(name)
                    Espresso.closeSoftKeyboard()
                    compose.onNodeWithTag("project-save").assertIsEnabled().performClick()
                    compose.waitUntil(15_000) {
                        assertEquals("Unexpected system folder picker", 0, picker.hits)
                        compose.onNodeWithTag("session-directory-confirm").assertDoesNotExist()
                        compose.onAllNodesWithTag("chat-input").fetchSemanticsNodes().isNotEmpty() &&
                            container.chatService.screen.value.projectId != null
                    }
                    compose.onNodeWithTag("chat-input").assertIsDisplayed()
                    val record =
                        container.storage.projects
                            .named(name)
                            .single()
                    val screen = container.chatService.screen.value
                    assertEquals(record.id, screen.projectId)
                    assertEquals(true, screen.isDraft)
                    assertNull(container.storage.sessions.find(requireNotNull(screen.openSessionId)))
                    assertEquals(
                        FileScopePath(record.workspaceId, record.relativePath).toModelReference(),
                        screen.directoryRef,
                    )
                    assertEquals(true, parent.exists(name))
                    assertEquals(0, picker.hits)
                    assertEquals(permissionsBefore, permissions())
                    assertEquals(registeredBefore, registry.list().toSet())
                    Espresso.pressBack()
                    compose.onNodeWithTag("screen-projects").assertIsDisplayed()
                } finally {
                    instrumentation.removeMonitor(picker)
                    container.storage.projects
                        .named(name)
                        .forEach { service.delete(it) }
                }
            }
        }

    @Test
    fun explicitHelixTreeCreatesInProjectsWithoutMaximumAccess() =
        runBlocking<Unit> {
            val phase =
                androidx.test.platform.app.InstrumentationRegistry
                    .getArguments()
                    .getString("projectRootAccess")
            org.junit.Assume.assumeTrue(phase == "denied")
            compose.resetDeterministicUiState()
            val container = compose.container()
            val service = requireNotNull(container.projects)
            ProjectParentFixture().use { parent ->
                check(parent.needsGrant())
                val name = parent.freshName("TreeOnly")
                try {
                    compose.navigateTo(PROJECT_MANAGEMENT_ROUTE)
                    compose.onNodeWithTag("project-create").performClick()
                    compose.onNodeWithTag("project-name").performTextReplacement(name)
                    Espresso.closeSoftKeyboard()
                    parent.submit(compose, cancelBeforeChoosing = false)
                    compose.waitUntil(15_000) {
                        container.storage.projects
                            .named(name)
                            .isNotEmpty() &&
                            compose.onAllNodesWithTag("chat-input").fetchSemanticsNodes().isNotEmpty()
                    }
                    val created =
                        container.storage.projects
                            .named(name)
                            .single()
                    assertEquals(created.id, container.chatService.screen.value.projectId)
                    assertEquals(true, parent.exists(name))
                    assertEquals(
                        false,
                        com.helix.app.files
                            .SharedStorageAccess(compose.activity)
                            .isWritable(),
                    )
                } finally {
                    container.storage.projects
                        .named(name)
                        .forEach { service.delete(it) }
                }
            }
        }

    @Test
    fun grantingMaximumAccessReturnsToTheOriginalCreateExactlyOnce() =
        runBlocking<Unit> {
            org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT == 36)
            org.junit.Assume.assumeTrue(
                androidx.test.platform.app.InstrumentationRegistry
                    .getArguments()
                    .getString("projectRootAccess") ==
                    "allow-return",
            )
            compose.resetDeterministicUiState()
            val c = compose.container()
            val service = requireNotNull(c.projects)
            ProjectParentFixture().use { parent ->
                val name = parent.freshName("AllowReturn")
                try {
                    compose.navigateTo(PROJECT_MANAGEMENT_ROUTE)
                    compose.onNodeWithTag("project-create").performClick()
                    compose.onNodeWithTag("project-name").performTextReplacement(name)
                    Espresso.closeSoftKeyboard()
                    parent.allowInSystemSettingsAndReturn(compose)
                    compose.waitUntil(15_000) {
                        c.chatService.screen.value.isDraft && c.chatService.screen.value.projectId != null &&
                            compose.onAllNodesWithTag("chat-input").fetchSemanticsNodes().isNotEmpty()
                    }
                    val created =
                        c.storage.projects
                            .named(name)
                            .single()
                    assertEquals(created.id, c.chatService.screen.value.projectId)
                    assertEquals(true, parent.exists(name))
                    assertEquals(false, parent.needsGrant())
                    compose.activityRule.scenario.recreate()
                    compose.waitUntil(
                        10_000,
                    ) { compose.onAllNodesWithTag("chat-input").fetchSemanticsNodes().isNotEmpty() }
                    assertEquals(
                        listOf(created.id),
                        c.storage.projects
                            .named(name)
                            .map { it.id },
                    )
                    assertEquals(created.id, c.chatService.screen.value.projectId)
                } finally {
                    c.storage.projects
                        .named(name)
                        .forEach { service.delete(it) }
                }
            }
        }

    @Test
    @Suppress("LongMethod") // Keep the complete UI journey and its original-session checks in one cleanup scope.
    fun createRenameAndDeletePreserveMemberSessionAndDirectory(): Unit =
        runBlocking {
            compose.resetDeterministicUiState()
            val c = compose.container()
            val chat = c.chatService
            val service = requireNotNull(c.projects)
            val initialDraft = chat.screen.value.openSessionId
            val count =
                c.storage.sessions
                    .list()
                    .size
            val parent = ProjectParentFixture()
            val name = parent.freshName("UI")
            var session: String? = null
            var project: String? = null
            try {
                compose.navigateTo(PROJECT_MANAGEMENT_ROUTE)
                compose.onNodeWithTag("project-create").assertIsDisplayed().performClick()
                compose.onNodeWithTag("project-name").performTextReplacement(name)
                Espresso.closeSoftKeyboard()
                val missing = parent.needsGrant()
                parent.assertExpectedAccess(missing)
                if (missing) {
                    parent.cancelSelection(compose)
                    compose.onNodeWithTag("project-name").assertTextContains(name)
                    compose.onNodeWithTag("project-save").assertIsEnabled()
                    assertEquals(false, parent.exists(name))
                    assertEquals(
                        emptyList<String>(),
                        c.storage.projects
                            .named(name)
                            .map { it.id },
                    )
                }
                parent.submit(compose)
                compose.waitUntil(15_000) {
                    c.storage.projects
                        .named(name)
                        .isNotEmpty()
                }
                val record =
                    c.storage.projects
                        .named(name)
                        .single()
                val id = record.id
                project = id
                val directoryRef = FileScopePath(record.workspaceId, record.relativePath).toModelReference()

                fun assertProjectDraft(previous: String?): String {
                    compose.waitUntil(10_000) {
                        val screen = chat.screen.value
                        screen.isDraft && screen.projectId == id && screen.openSessionId != previous &&
                            compose.onAllNodesWithTag("chat-input").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("chat-input").assertIsDisplayed()
                    val draftId = requireNotNull(chat.screen.value.openSessionId)
                    assertEquals(directoryRef, chat.screen.value.directoryRef)
                    assertNull(c.storage.sessions.find(draftId))
                    assertEquals(
                        count,
                        c.storage.sessions
                            .list()
                            .size,
                    )
                    return draftId
                }
                val createdDraft = assertProjectDraft(initialDraft)
                parent.verifyNestedPreferenceOnReopen(name)
                assertEquals(true, parent.exists(name))

                fun openDetail() {
                    compose.navigateTo(PROJECT_MANAGEMENT_ROUTE)
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag("project-$id").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("project-$id").performClick()
                    compose.onNodeWithTag("screen-project-detail").assertIsDisplayed()
                }
                if (missing) {
                    openDetail()
                    parent.releaseOwnedModes()
                    parent.cancelSelection(compose, "screen-project-detail") {
                        compose
                            .onNodeWithText(compose.activity.getString(com.helix.app.R.string.project_new_session))
                            .performClick()
                    }
                    assertEquals(createdDraft, chat.screen.value.openSessionId)
                }
                compose.navigateTo(PROJECT_MANAGEMENT_ROUTE)
                compose.onNodeWithTag("project-create").performClick()
                compose.onNodeWithTag("project-name").performTextReplacement(name)
                Espresso.closeSoftKeyboard()
                if (missing) {
                    check(parent.needsGrant())
                    parent.cancelSelection(compose)
                    compose.onNodeWithTag("project-name").assertTextContains(name)
                }
                parent.submit(compose)
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("project-use-existing").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("project-use-existing").performClick()
                compose.onNodeWithTag("screen-project-detail").assertIsDisplayed()
                assertEquals(true, parent.exists(name))
                assertEquals(
                    listOf(id),
                    service.projects
                        .first()
                        .filter { it.name == name }
                        .map { it.id },
                )
                compose
                    .onNodeWithText(compose.activity.getString(com.helix.app.R.string.project_new_session))
                    .performClick()
                assertProjectDraft(createdDraft)
                Espresso.pressBack()
                compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                    compose.onAllNodesWithTag("screen-project-detail").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("screen-project-detail").assertIsDisplayed()
                val member =
                    com.helix.app.projects
                        .createProjectSessionFixture(c.storage, id, null, null)
                session = member
                val directory =
                    c.storage.sessions
                        .resolve(member)
                        .directoryRef
                listOf(1 to "screen-files", 2 to "screen-tasks", 3 to "screen-artifacts").forEach { (tab, tag) ->
                    compose.onNodeWithTag("project-tab-$tab").performClick()
                    compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithTag(tag).assertIsDisplayed()
                }
                compose.onNodeWithTag("project-tab-0").performClick()
                compose.onNodeWithTag("project-archive").performClick()
                compose.waitUntil(10_000) {
                    c.storage.projects
                        .find(id)
                        ?.archivedAt != null
                }
                assertNotNull(c.storage.sessions.find(member))
                Espresso.pressBack()
                val archivedLabel = compose.activity.getString(com.helix.app.R.string.project_archived)
                compose.onNodeWithText(archivedLabel).performClick()
                compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                    compose.onAllNodesWithTag("project-$id").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("project-$id").performClick()
                compose.onNodeWithTag("project-archive").performClick()
                compose.waitUntil(10_000) {
                    c.storage.projects
                        .find(id)
                        ?.archivedAt == null
                }
                compose.onNodeWithTag("project-edit").performClick()
                compose.onNodeWithTag("project-name").performScrollTo().performTextReplacement("$name-renamed")
                Espresso.closeSoftKeyboard()
                compose.onNodeWithTag("project-save").performClick()
                compose.waitUntil(10_000) {
                    c.storage.projects
                        .find(id)
                        ?.name == "$name-renamed"
                }
                assertEquals(
                    directory,
                    c.storage.sessions
                        .resolve(member)
                        .directoryRef,
                )
                compose.onNodeWithTag("project-delete").performClick()
                compose.onNodeWithTag("project-delete-confirm").assertIsDisplayed().performClick()
                compose.waitUntil(10_000) { c.storage.projects.find(id) == null }
                assertNotNull(c.storage.sessions.find(member))
                assertEquals(
                    directory,
                    c.storage.sessions
                        .resolve(member)
                        .directoryRef,
                )
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("screen-projects").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("screen-projects").assertIsDisplayed()
                Espresso.pressBack()
                compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                    compose.onAllNodesWithTag("history-manage-projects").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("history-manage-projects").assertIsDisplayed()
            } finally {
                project?.let {
                    c.storage.projects
                        .find(it)
                        ?.let { record -> service.delete(record) }
                }
                session?.let { c.storage.sessions.archive(it, System.currentTimeMillis()) }
                parent.close()
            }
        }
}
