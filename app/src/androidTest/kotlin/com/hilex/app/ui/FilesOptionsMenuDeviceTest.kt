package com.hilex.app.ui

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.R
import com.hilex.app.files.SharedStorageAccess
import com.hilex.app.files.SortKey
import com.hilex.core.workspace.FileScopePath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class FilesOptionsMenuDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun capturesRootAndOrderMenu() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as HelixApplication
        val container = app.appContainer
        compose.setContent {
            MaterialTheme {
                FilesScreen(
                    container.fileManager,
                    container.safTree,
                    container.featureFiles,
                    initialDirectory = FileScopePath("app", "work"),
                )
            }
        }
        compose.onNodeWithTag("files-controls-open").performClick()
        capture("files-options-root.png")
        compose.onNodeWithTag("files-sort-open").performScrollTo().performClick()
        capture("files-options-order.png")
        compose.onNodeWithTag("files-controls-close").performClick()
    }

    @Test fun choicePagesKeepSelectionAndReturnWithoutChangingDirectory() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as HelixApplication
        val container = app.appContainer
        val state =
            FilesScreenState(container.fileManager).apply {
                openLocation("app", "work")
                sources = sources.map { it.copy(cleanupEligible = true) }
            }
        showDirectory(app, state)
        compose.onNodeWithTag("files-controls-open").performClick()
        compose.onNodeWithTag("files-open-terminal").assertDoesNotExist()
        compose.onNodeWithTag("files-sort-open").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithTag("files-sort-NAME").assertIsSelected().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("files-newfile").assertDoesNotExist()
        compose.onNodeWithTag("files-options-back").performClick()
        compose.onNodeWithTag("files-sort-open").assertIsDisplayed()
        compose.onNodeWithTag("files-refresh").performScrollTo().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("files-controls-close").performClick()
        chooseAllSortAndViewOptions(state)
        compose.onNodeWithTag("files-controls-open").performClick()
        compose
            .onNodeWithTag(
                "files-view-open",
            ).assertTextContains(app.getString(com.hilex.app.R.string.files_view_grid))
        compose.onNodeWithTag("files-view-open").performClick()
        compose.onNodeWithTag("files-view-grid").assertIsSelected()
        instrumentation.uiAutomation.performGlobalAction(
            android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
        )
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithTag("files-sort-open").assertIsDisplayed() }.isSuccess
        }
        instrumentation.uiAutomation.performGlobalAction(
            android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
        )
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("files-options-dialog").fetchSemanticsNodes().isEmpty()
        }
        compose.runOnIdle {
            assertEquals("work", state.currentPath)
            assertEquals("app", state.selectedScopeId)
        }
    }

    @Test fun terminalMenuOpensCurrentDirectoryOnlyForSupportedSources() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HelixApplication
        val manager = app.appContainer.fileManager
        val state = FilesScreenState(manager)
        val supported = listOf("app", "af-test", SharedStorageAccess.SCOPE_ID, "workspace-path")
        state.sources =
            (supported + "workspace-saf").map { id ->
                manager.defaultSource.copy(
                    scopeId = id,
                    supportsMutation = id == "app",
                    workspaceBackend =
                        when (id) {
                            "workspace-path" -> "PATH"
                            "workspace-saf" -> "SAF"
                            else -> null
                        },
                )
            }
        state.openLocation("app")
        val opened = mutableListOf<String>()
        showDirectory(app, state) { opened.add(it) }
        supported.forEach { id ->
            val path = if (id == "app") "" else "work/nested"
            compose.runOnIdle { state.openLocation(id, path) }
            compose.onNodeWithTag("files-open-terminal").assertDoesNotExist()
            compose.onNodeWithTag("files-controls-open").performClick()
            compose
                .onNodeWithTag("files-open-terminal")
                .performScrollTo()
                .assertTextContains(app.getString(R.string.files_open_terminal_here))
                .performClick()
            compose.onNodeWithTag("files-options-dialog").assertDoesNotExist()
        }
        compose.runOnIdle {
            assertEquals(listOf("scope:app:.") + supported.drop(1).map { "scope:$it:work/nested" }, opened)
            state.openLocation("workspace-saf")
        }
        compose.onNodeWithTag("files-controls-open").performClick()
        compose.onNodeWithTag("files-open-terminal").assertDoesNotExist()
        compose.onNodeWithTag("files-controls-close").performClick()
        compose.runOnIdle { state.openLocation("app") }
        compose.onNodeWithTag("files-controls-open").performClick()
        compose.onNodeWithTag("files-trash-open").performScrollTo().performClick()
        compose.onNodeWithTag("files-controls-open").performClick()
        compose.onNodeWithTag("files-open-terminal").assertDoesNotExist()
    }

    private fun showDirectory(
        app: HelixApplication,
        state: FilesScreenState,
        openTerminal: ((String) -> Unit)? = null,
    ) {
        val container = app.appContainer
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
                FilesScreenLayout(state, actions, onPermissions = {}, openTerminal = openTerminal)
            }
        }
    }

    private fun chooseAllSortAndViewOptions(state: FilesScreenState) {
        SortKey.entries.forEach { key ->
            compose.onNodeWithTag("files-controls-open").performClick()
            compose.onNodeWithTag("files-sort-open").performClick()
            compose.onNodeWithTag("files-sort-${key.name}").performClick()
            compose.runOnIdle {
                assertEquals(key, state.sortKey)
                assertFalse(state.controlsOpen)
            }
        }
        ViewMode.entries.forEach { mode ->
            compose.onNodeWithTag("files-controls-open").performClick()
            compose.onNodeWithTag("files-view-open").performClick()
            compose.onNodeWithTag("files-view-${mode.name.lowercase()}").assertHeightIsAtLeast(48.dp).performClick()
            compose.runOnIdle {
                assertEquals(mode, state.viewMode)
                assertFalse(state.controlsOpen)
            }
        }
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        android.os.SystemClock.sleep(300) // Wait for the platform dialog-window transition before capturing pixels.
        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        instrumentation.targetContext.cacheDir.resolve(name).outputStream().use {
            screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        screenshot.recycle()
    }
}
