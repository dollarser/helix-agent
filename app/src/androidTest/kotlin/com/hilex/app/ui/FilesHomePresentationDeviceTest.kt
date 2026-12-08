package com.hilex.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.R
import com.hilex.app.files.FileSource
import com.hilex.app.files.FileSourceKind
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class FilesHomePresentationDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun sameNamedDirectoriesShowTheirActualDocumentOrPathSource() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HelixApplication
        val state = FilesScreenState(app.appContainer.fileManager)
        state.replaceSources(
            state.sources +
                listOf(
                    FileSource("fixture-path", "Project", FileSourceKind.WORKSPACE, true, workspaceBackend = "PATH"),
                    FileSource("fixture-doc", "Project", FileSourceKind.WORKSPACE, true, workspaceBackend = "SAF"),
                ),
        )
        state.workspaceQuery = "Project"
        compose.setContent { MaterialTheme { FilesWorkspaces(state) } }
        compose.onNodeWithTag("files-workspace-fixture-path").assertIsDisplayed()
        compose.onNodeWithTag("files-workspace-fixture-doc").assertIsDisplayed()
        compose.onNodeWithText("fixture-", substring = true).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.workspace_path_backend), substring = true).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.workspace_document_backend), substring = true).assertIsDisplayed()
    }

    @Test fun nestedShortcutReturnsToHomeAfterBackingOutOfChild() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HelixApplication
        val state = FilesScreenState(app.appContainer.fileManager)
        state.openLocation(state.localScopeId, "work/common", fromHome = true)
        state.currentPath = "work/common/child"

        state.goBack()
        assertEquals("work/common", state.currentPath)
        assertEquals(false, state.homeOpen)
        state.goBack()
        assertEquals(true, state.homeOpen)

        state.openLocation(state.localScopeId)
        state.currentPath = "work/common"
        state.goBack()
        assertEquals("work", state.currentPath)
        assertEquals(false, state.homeOpen)
    }

    @Test fun manyWorkspacesStayBehindOneEntryAndShortcutsUseDeviceFolders() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HelixApplication
        val container = app.appContainer
        val state = FilesScreenState(container.fileManager)
        val workspaces = (1..100).map { FileSource("ws-$it", "Session $it", FileSourceKind.WORKSPACE, true) }
        state.replaceSources(state.sources + workspaces)
        val requested = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                val actions =
                    FilesScreenActions(
                        state,
                        container.fileManager,
                        container.safTree,
                        container.featureFiles,
                        rememberCoroutineScope(),
                        app,
                        app.resources,
                    )
                if (state.workspacesOpen) FilesWorkspaces(state) else FilesHome(state, actions) { requested += it }
            }
        }
        compose.onNodeWithTag("files-quick-Download").performScrollTo().performClick()
        compose.onNodeWithTag("files-quick-Documents").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("Download", "Documents"), requested) }
        compose.onNodeWithTag("files-home-source-ws-1").assertDoesNotExist()
        compose.onNodeWithTag("files-workspaces-open").performScrollTo().performClick()
        compose.onNodeWithTag("files-workspace-search").performTextReplacement("Session 100")
        compose.onNodeWithTag("files-workspace-ws-100").assertIsDisplayed()
        compose.onNodeWithTag("files-workspace-ws-1").assertDoesNotExist()
        compose
            .onNodeWithTag("files-home-open")
            .assertContentDescriptionEquals(app.getString(R.string.files_home))
            .performClick()
        compose.onNodeWithTag("files-workspaces-open").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(container.fileManager.defaultSource.scopeId, state.selectedScopeId) }
    }
}
