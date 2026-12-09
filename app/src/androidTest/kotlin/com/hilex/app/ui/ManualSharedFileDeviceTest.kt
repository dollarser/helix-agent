package com.hilex.app.ui

import android.os.Environment
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import com.hilex.app.MainActivity
import com.hilex.app.files.FileManagerService.FileOpResult
import com.hilex.app.files.SharedStorageAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

class ManualSharedFileDeviceTest {
    @get:Rule(order = 0)
    val sharedStorage = SharedStoragePermissionRule()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @Suppress("LongMethod") // One user journey, including the explicit delete-confirmation boundary.
    @Test
    @RequiresStorageHostPhase
    fun userCanManageSharedFilesWithoutProviderAndDeleteRequiresConfirmation() {
        compose.resetDeterministicUiState()
        val context = compose.activity
        assertTrue(SharedStorageAccess(context).isWritable())
        val name = "helix-manual-${UUID.randomUUID()}"

        @Suppress("DEPRECATION")
        val folder = File(Environment.getExternalStorageDirectory(), name)
        try {
            assertTrue(folder.mkdir())
            folder.resolve("original.txt").writeText("user file")
            val manager = compose.container().fileManager
            val scope = SharedStorageAccess.SCOPE_ID
            verifyExternalReadDenial(compose.container(), "$name/original.txt")
            assertTrue(manager.makeDirectory(scope, name, "destination") is FileOpResult.Ok)
            assertTrue(
                manager.copy(scope, "$name/original.txt", "$name/destination/copy.txt", false) is FileOpResult.Ok,
            )
            assertEquals("user file", folder.resolve("destination/copy.txt").readText())
            compose.navigateTo("files")
            compose.onNodeWithTag("files-shared-open").performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                compose.onAllNodesWithTag("files-entry-$name").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("files-entry-$name").performScrollTo().performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                compose
                    .onAllNodesWithTag(
                        "files-entry-original.txt",
                    ).fetchSemanticsNodes()
                    .isNotEmpty()
            }
            compose.onNodeWithTag("files-entry-original.txt").performTouchInput { longClick() }
            compose.onNodeWithTag("files-entry-rename").performClick()
            compose.onNodeWithTag("files-rename-field").performTextReplacement("renamed.txt")
            compose.onNodeWithTag("files-rename-confirm").performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                compose
                    .onAllNodesWithTag(
                        "files-entry-renamed.txt",
                    ).fetchSemanticsNodes()
                    .isNotEmpty()
            }
            assertFalse(folder.resolve("original.txt").exists())
            assertEquals("user file", folder.resolve("renamed.txt").readText())
            compose.onNodeWithTag("files-entry-actions-renamed.txt").performClick()
            compose.onNodeWithTag("files-entry-delete").performClick()
            compose.onNodeWithTag("files-permanent-delete-confirm").assertExists()
            androidx.test.espresso.Espresso
                .pressBack()
            compose.onNodeWithTag("files-permanent-delete-confirm").assertDoesNotExist()
            assertEquals("user file", folder.resolve("renamed.txt").readText())
            compose.onNodeWithTag("files-entry-renamed.txt").performTouchInput { longClick() }
            compose.onNodeWithTag("files-entry-delete").performClick()
            compose.onNodeWithTag("files-permanent-delete-confirm").performClick()
            compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { !folder.resolve("renamed.txt").exists() }
            assertFalse(folder.resolve("renamed.txt").exists())
        } finally {
            folder.deleteRecursively()
        }
    }
}
