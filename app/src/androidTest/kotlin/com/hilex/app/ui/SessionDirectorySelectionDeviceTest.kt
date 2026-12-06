package com.hilex.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import com.hilex.app.HelixApplication
import com.hilex.app.files.FileManagerService
import com.hilex.app.files.FileSource
import com.hilex.app.files.FileSourceKind
import com.hilex.app.projects.ui.ProjectCreateDialog
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.nio.file.Files
import com.hilex.ui.shared.R as SharedR

class SessionDirectorySelectionDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun projectCreationSuggestsTheSelectedFolderButKeepsATypedNameOnReselection() =
        fixture { files ->
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            val projects = requireNotNull(app.appContainer.projects)
            val parentDirectory =
                com.hilex.app.projects
                    .ProjectParentDirectory(app, app.appContainer)
            compose.setContent {
                MaterialTheme {
                    ProjectCreateDialog(
                        projects,
                        files,
                        parentDirectory,
                        {},
                        com.hilex.app.R.string.nav_projects,
                        { error("Unexpected match") },
                        { error("Unexpected save") },
                    )
                }
            }
            compose.onNodeWithTag("project-save").assertIsNotEnabled()
            compose.onNodeWithTag("project-instructions").assertDoesNotExist()
            compose.onNodeWithText(app.getString(com.hilex.app.R.string.project_description)).assertDoesNotExist()
            compose.onNodeWithTag("project-choose-folder").performClick()
            val source = "session-directory-source-fixture"
            compose.waitUntil(10_000) { compose.onAllNodesWithTag(source).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(source).performScrollTo().performClick()
            chooseFolder("current")
            compose.onNodeWithTag("project-name").assertTextContains("current")
            compose.onNodeWithTag("project-save").assertIsEnabled()
            compose.onNodeWithTag("project-name").performTextReplacement("My project")
            Espresso.closeSoftKeyboard()
            compose.onNodeWithTag("project-choose-folder").performClick()
            chooseFolder("child")
            compose.onNodeWithTag("project-name").assertTextContains("My project")
            compose.onNodeWithTag("project-use-default").performScrollTo().performClick()
            compose.onNodeWithTag("project-use-default").assertDoesNotExist()
            compose.onNodeWithTag("project-name").assertTextContains("My project")
        }

    private fun chooseFolder(name: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(name).performScrollTo().performClick()
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithTag("session-directory-confirm").assertIsEnabled() }.isSuccess
        }
        compose.onNodeWithTag("session-directory-confirm").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("session-directory-confirm").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test fun currentDirectoryAndBrowsingSurviveRecreationUntilExplicitConfirmation() =
        fixture { files ->
            val selected = mutableListOf<String?>()
            val restoration = StateRestorationTester(compose)
            restoration.setContent {
                MaterialTheme {
                    SessionDirectoryDialog(files, {}, initialReference = "scope:fixture:current") {
                        selected += it
                        true
                    }
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("child").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(emptyList<String?>(), selected)
            compose.onNodeWithText("child").performClick()
            restoration.emulateSavedInstanceStateRestore()
            compose.waitUntil(10_000) {
                runCatching { compose.onNodeWithTag("session-directory-confirm").assertIsEnabled() }.isSuccess
            }
            compose.onNodeWithTag("session-directory-confirm").performClick()
            compose.waitUntil(10_000) { selected.size == 1 }
            assertEquals(listOf("scope:fixture:current/child"), selected)
        }

    @Test fun duplicateRootsCanBeFilteredAndConfirmedByExactScope() =
        fixture { files ->
            val selected = mutableListOf<String?>()
            compose.setContent {
                MaterialTheme {
                    SessionDirectoryDialog(files, {}) {
                        selected += it
                        true
                    }
                }
            }
            val first = compose.onNodeWithTag("session-directory-source-fixture")
            val second = compose.onNodeWithTag("session-directory-source-other")
            val search = compose.onNodeWithTag("session-directory-search")
            compose.waitUntil(10_000) { compose.onAllNodesWithText("External folder").fetchSemanticsNodes().size == 2 }
            search.performScrollTo().performTextReplacement("EXTERNAL FOLDER")
            first.assertTextContains("(1) ·", substring = true)
            second.assertTextContains("(2) ·", substring = true)
            search.performTextReplacement("missing-source")
            first.assertDoesNotExist()
            second.assertDoesNotExist()
            compose.onNodeWithText(filesEmptyMessage()).assertExists()
            compose.onNodeWithTag("workspace-storage-permission").assertIsEnabled()
            search.performTextReplacement("UNAVAILABLE")
            compose.onNodeWithTag("session-directory-source-offline").assertIsNotEnabled()
            search.performTextReplacement("OTHER")
            first.assertDoesNotExist()
            second.assertDoesNotExist()
            search.performTextReplacement("External folder")
            Espresso.closeSoftKeyboard()
            compose.onNodeWithText("(2) ·", substring = true).performScrollTo().performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("current").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(emptyList<String?>(), selected)
            compose.onNodeWithTag("session-directory-confirm").performClick()
            compose.waitUntil(10_000) { selected.isNotEmpty() }
            assertEquals(listOf("scope:other:."), selected)
        }

    private fun filesEmptyMessage(): String =
        ApplicationProvider.getApplicationContext<android.content.Context>().getString(
            com.hilex.app.R.string.files_workspaces_empty,
        )

    @Test fun projectAndIndependentChoicesRemainDistinctAndCancelDoesNotApply() =
        fixture { files ->
            val selected = mutableListOf<String?>()
            var dismissed = false
            compose.setContent {
                MaterialTheme {
                    SessionDirectoryDialog(files, { dismissed = true }, projectDirectory = "scope:fixture:project") {
                        selected += it
                        true
                    }
                }
            }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("session-directory-source-other").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("session-directory-source-other").performScrollTo().performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("current").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("session-directory-cancel").performClick()
            assertEquals(true, dismissed)
            assertEquals(emptyList<String?>(), selected)
            compose.onNodeWithTag("session-directory-project").performClick()
            compose.waitUntil(10_000) { selected.size == 1 }
            compose.onNodeWithTag("session-directory-private").performClick()
            compose.waitUntil(10_000) { selected.size == 2 }
            assertEquals(listOf("scope:fixture:project", null), selected)
        }

    @Test fun standaloneSelectionDoesNotOfferAProjectShortcut() =
        fixture { files ->
            compose.setContent {
                MaterialTheme { SessionDirectoryDialog(files, {}) { error("Cancel must not select") } }
            }
            compose.onNodeWithTag("session-directory-project").assertDoesNotExist()
            compose.onNodeWithTag("session-directory-cancel").performClick()
        }

    @Test fun invalidSavedReferenceCannotBeConfirmedButCanBeReplaced() =
        fixture { files ->
            var chosen = false
            compose.setContent {
                MaterialTheme {
                    SessionDirectoryDialog(files, {}, initialReference = "invalid-reference") {
                        assertEquals(null, it)
                        chosen = true
                        true
                    }
                }
            }
            compose.onNodeWithTag("session-directory-confirm").assertIsNotEnabled()
            compose.onNodeWithTag("session-directory-private").performClick()
            compose.waitUntil(10_000) { chosen }
        }

    @Test fun unresolvedDirectoryNeverUsesItsInternalScopeIdAsTheLabel() =
        fixture { files ->
            val context = ApplicationProvider.getApplicationContext<android.content.Context>()
            compose.setContent {
                MaterialTheme {
                    SessionWorkspaceSection(files, "scope:unlisted:", true, sessionId = "owner") {}
                }
            }
            compose.waitUntil(10_000) {
                compose
                    .onAllNodesWithText(context.getString(com.hilex.app.R.string.workspace_unavailable))
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            compose.onNodeWithText("unlisted").assertDoesNotExist()
            compose.onNodeWithTag("session-settings-directory").assertIsDisplayed()
        }

    @Test fun projectDirectoryLabelWinsWhenTheProjectReusesASessionOwnedFolder() =
        fixture { files ->
            val context = ApplicationProvider.getApplicationContext<android.content.Context>()
            compose.setContent {
                MaterialTheme {
                    SessionWorkspaceSection(
                        files,
                        "scope:owned:",
                        true,
                        sessionId = "owner",
                        projectDirectory = "scope:owned:",
                        projectName = "Shared project",
                    ) {}
                }
            }
            compose.onNodeWithTag("session-directory-details").assertDoesNotExist()
            compose.onNodeWithTag("session-settings-directory").performClick()
            compose.onNodeWithTag("session-directory-details").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("directory-access-capability").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(context.getString(SharedR.string.chat_details_close)).performClick()
            compose
                .onNodeWithText(
                    context.getString(
                        com.hilex.app.R.string.workspace_project_directory_label,
                        "Shared project",
                    ),
                ).assertIsDisplayed()
        }

    @Test fun directoryIsRecheckedOnResumeAndInspectionErrorsCanBeRetried() {
        val reject =
            java.util.concurrent.atomic
                .AtomicBoolean(false)
        val owner =
            object : LifecycleOwner {
                override val lifecycle = LifecycleRegistry.createUnsafe(this)
            }
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val message = context.getString(com.hilex.app.R.string.workspace_inspection_failed)
        fixture(beforeSources = { check(!reject.get()) }) { files ->
            compose.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    MaterialTheme { SessionWorkspaceSection(files, "scope:fixture:current", true) {} }
                }
            }
            compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
            compose.waitUntil(
                10_000,
            ) { compose.onAllNodesWithText("External folder / current").fetchSemanticsNodes().isNotEmpty() }
            compose.runOnIdle {
                owner.lifecycle.currentState = Lifecycle.State.STARTED
                reject.set(true)
            }
            compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
            compose.waitUntil(10_000) { compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(context.getString(com.hilex.app.R.string.workspace_unavailable)).assertDoesNotExist()
            reject.set(false)
            compose.onNodeWithText(context.getString(SharedR.string.chat_retry)).performClick()
            compose.waitUntil(
                10_000,
            ) { compose.onAllNodesWithText("External folder / current").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(message).assertDoesNotExist()
        }
    }

    private fun fixture(
        beforeSources: () -> Unit = {},
        block: (FileManagerService) -> Unit,
    ) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "directory-selection-")
        Files.createDirectories(root.resolve("current/child"))
        Files.createDirectories(root.resolve("project"))
        val roots = ScopeRootResolver { root }
        try {
            block(
                FileManagerService(
                    WorkspaceArtifactStore(roots),
                    roots,
                    "app",
                    manual =
                        com.hilex.app.files.ManualFileOperations(
                            { scope ->
                                com.hilex.app.files
                                    .NioManualFileBackend(scope, roots, false) {}
                            },
                            { true },
                        ),
                    workspaceSources = {
                        beforeSources()
                        fixtureSources()
                    },
                ),
            )
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun fixtureSources() =
        listOf(
            FileSource(
                "fixture",
                "External folder",
                FileSourceKind.WORKSPACE,
                true,
                workspaceBackend = "PATH",
                registeredRoot = FileScopePath("fixture-external", ""),
            ),
            FileSource(
                "other",
                "External folder",
                FileSourceKind.WORKSPACE,
                true,
            ),
            FileSource(
                "offline",
                "Unavailable folder",
                FileSourceKind.WORKSPACE,
                false,
                available = false,
            ),
            FileSource(
                "owned",
                "Owned folder",
                FileSourceKind.WORKSPACE,
                true,
                workspaceBackend = "PATH",
                ownerSessionId = "owner",
            ),
        )
}
