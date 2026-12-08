package com.hilex.app.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.printToLog
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.AppContainer
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.test.TransferTestDocumentsProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** File manager copy, authorized locations, and system export through the normal UI. */
@RunWith(AndroidJUnit4::class)
class FilesImportExportUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var container: AppContainer

    private val wsRoot: File get() = composeRule.activity.filesDir.resolve("workspaces/app")

    @Before
    fun setUp() {
        container = (composeRule.activity.application as HelixApplication).appContainer
        composeRule.resetDeterministicUiState()
        listOf("input", "work", "output").forEach { region ->
            val dir = wsRoot.resolve(region)
            dir.deleteRecursively()
            dir.mkdirs()
        }
        val trash = wsRoot.resolve(".helix").resolve("trash")
        trash.deleteRecursively()
        trash.mkdirs()
    }

    @Test
    fun emptySafPanelCanRefreshWithoutClosingAndRechecksRevocation() {
        container.safTree.knownScopeIds().forEach { container.safTree.revoke(it) }
        composeRule.navigateTo("files")
        waitTag("files-home-source-app")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        waitTag("files-controls-open")
        composeRule.onNodeWithTag("files-controls-open").performClick()
        composeRule.onNodeWithTag("files-saf-open").performScrollTo().performClick()
        waitTag("files-saf-empty")
        waitTag("files-saf-retry")
        val source = container.safTree.grant(TransferTestDocumentsProvider.treeUri(), "Refresh fixture")
        composeRule.onNodeWithTag("files-saf-retry").performClick()
        try {
            waitTag("files-saf-remove-${source.scopeId}")
        } catch (failure: ComposeTimeoutException) {
            Log.e("SafFixture", "refresh live=${container.safTree.liveSources()}", failure)
            composeRule.onNodeWithTag("files-saf-dialog", useUnmergedTree = true).printToLog("SafFixture")
            throw failure
        }
        composeRule.onNodeWithTag("files-saf-remove-${source.scopeId}").performClick()
        waitTag("files-saf-empty")
        composeRule.onNodeWithTag("files-saf-retry").performClick()
        composeRule.waitForIdle()
        assertTrue(container.safTree.liveSources().none { it.scopeId == source.scopeId })
        composeRule.onNodeWithTag("files-saf-close").performClick()
    }

    @Test
    fun removingTheCurrentSafLocationReturnsToWorkspaceWithoutStaleActions() {
        val source = container.safTree.grant(TransferTestDocumentsProvider.treeUri(), "Removal fixture")
        composeRule.navigateTo("files")
        waitTag("files-home-source-${source.scopeId}")
        composeRule.onNodeWithTag("files-home-source-${source.scopeId}").performClick()
        waitTag("files-source-current")
        composeRule.onNodeWithTag("files-controls-open").performClick()
        composeRule.onNodeWithTag("files-saf-open").performScrollTo().performClick()
        waitTag("files-saf-dialog")
        composeRule.onNodeWithTag("files-saf-dialog", useUnmergedTree = true).printToLog("SafFixture")
        try {
            waitTag("files-saf-remove-${source.scopeId}")
        } catch (failure: ComposeTimeoutException) {
            Log.e(
                "SafFixture",
                "known=${container.safTree.knownScopeIds()} live=${container.safTree.liveSources()}",
                failure,
            )
            throw failure
        }
        composeRule.onNodeWithTag("files-saf-remove-${source.scopeId}").performClick()
        composeRule.onNodeWithTag("files-saf-close").performClick()
        waitTag("files-home-source-app")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        waitTag("files-entry-work")
        composeRule
            .onNodeWithTag(
                "files-source-current",
            ).assertTextContains(composeRule.activity.getString(com.hilex.app.R.string.files_local), substring = true)
    }

    @Test
    fun copiesLocalFileAndDirectoryToInputWithoutOverwriting() {
        seed("work/copy.txt", "source file")
        seed("work/subfolder/nested.txt", "nested content")
        composeRule.navigateTo("files")
        waitTag("files-home-source-app")
        composeRule.onNodeWithTag("files-import-open").assertDoesNotExist()
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        waitTag("files-entry-work")
        composeRule.onNodeWithTag("files-entry-work").performClick()

        waitTag("files-entry-actions-copy.txt")
        composeRule.onNodeWithTag("files-entry-actions-copy.txt").performClick()
        composeRule.onNodeWithTag("files-copy-to-helix").performClick()
        waitTag("files-copy-to-helix-dialog")
        assertFalse(wsRoot.resolve("input/copy.txt").exists())
        composeRule.onNodeWithTag("files-copy-to-helix-cancel").performClick()
        assertFalse(wsRoot.resolve("input/copy.txt").exists())
        composeRule.onNodeWithTag("files-entry-actions-copy.txt").performClick()
        composeRule.onNodeWithTag("files-copy-to-helix").performClick()
        composeRule.onNodeWithTag("files-copy-to-helix-confirm").performClick()
        waitTag("files-status")
        val copy = wsRoot.resolve("input/copy.txt")
        assertTrue(copy.readText() == "source file")

        copy.writeText("existing copy")
        composeRule.onNodeWithTag("files-entry-actions-copy.txt").performClick()
        composeRule.onNodeWithTag("files-copy-to-helix").performClick()
        composeRule.onNodeWithTag("files-copy-to-helix-confirm").performClick()
        waitTag("files-status")
        assertTrue(copy.readText() == "existing copy")

        composeRule.onNodeWithTag("files-entry-subfolder").performClick()
        composeRule.onNodeWithTag("files-controls-open").performClick()
        composeRule.onNodeWithTag("files-import-open").assertDoesNotExist()
        composeRule.onNodeWithTag("files-copy-directory-to-helix").assertDoesNotExist()
        composeRule.onNodeWithTag("files-controls-close").performClick()
        composeRule.onNodeWithTag("files-breadcrumb-crumb-work").performClick()
        waitTag("files-entry-actions-subfolder")
        composeRule.onNodeWithTag("files-entry-actions-subfolder").performClick()
        composeRule.onNodeWithTag("files-copy-to-helix").performClick()
        composeRule.onNodeWithTag("files-copy-to-helix-confirm").performClick()
        waitTag("files-status")
        assertTrue(wsRoot.resolve("input/subfolder/nested.txt").readText() == "nested content")
        assertTrue(wsRoot.resolve("work/subfolder/nested.txt").isFile)
    }

    // ── 导出 entry + dialog: 目标选择 (新建文档 / 已授权 SAF 目录) ────────────────────────

    @Test
    fun newDocumentExportRequestsFileMimeAndOriginalFilename() {
        val filename = "会议 notes.txt"
        seed("work/$filename", "meeting notes")
        composeRule.navigateTo("files")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        waitTag("files-entry-work")
        composeRule.onNodeWithTag("files-entry-work").performClick()
        waitTag("files-entry-$filename")
        composeRule.onNodeWithTag("files-entry-$filename").performClick()
        waitTag("files-preview-text")
        composeRule.onNodeWithTag("files-viewer-actions").performClick()
        composeRule.onNodeWithTag("files-action-export").performClick()
        waitTag("files-export-dialog")
        composeRule.onNodeWithTag("files-export-newdoc").performClick()

        val monitor =
            object : Instrumentation.ActivityMonitor() {
                var request: Intent? = null

                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult {
                    request = Intent(intent)
                    return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                }
            }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.addMonitor(monitor)
        try {
            composeRule.onNodeWithTag("files-export-confirm").performClick()
            val request = composeRule.runOnIdle { requireNotNull(monitor.request) { "No picker request" } }
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, request.action)
            assertEquals("text/plain", request.type)
            assertEquals(filename, request.getStringExtra(Intent.EXTRA_TITLE))
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test
    fun exportEntryShowsTheLiveAuthorizedTreeSourcesAndPolicies() {
        seed("work/export-ui.txt", "export me")
        composeRule.navigateTo("files")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        waitTag("files-entry-work")
        composeRule.onNodeWithTag("files-entry-work").performClick()
        waitTag("files-entry-export-ui.txt")

        // 导出 is an action on a Workspace file's preview (SAF/all-files sources are read-only).
        composeRule.onNodeWithTag("files-entry-export-ui.txt").performClick()
        waitTag("files-preview-dialog")
        composeRule.onNodeWithTag("files-viewer-actions").performClick()
        composeRule.onNodeWithTag("files-action-export").assertExists()

        composeRule.onNodeWithTag("files-action-export").performClick()
        waitTag("files-export-dialog")

        // The 来源 line names the file being exported.
        composeRule.onAllNodes(hasText("work/export-ui.txt", substring = true)).onFirst().assertExists()

        // 目标: both destination shapes.
        composeRule.onNodeWithTag("files-export-newdoc").assertExists()
        composeRule.onNodeWithTag("files-export-tree").assertExists()

        // 已授权 SAF 目录: the LIVE HXA-057 grants (re-verified when the tree mode opens).
        val scope = container.safTree.grant(TransferTestDocumentsProvider.treeUri(), "UI Tree").scopeId
        composeRule.onNodeWithTag("files-export-tree").performClick()
        waitTag("files-export-scope-$scope")
        composeRule.onNodeWithTag("files-export-scope-pick-$scope").performClick()
        composeRule.onNodeWithText("● UI Tree").assertExists()

        // The sub-directory field + the four conflict policies are present.
        composeRule.onNodeWithTag("files-export-parent").assertExists()
        composeRule.onNodeWithTag("files-export-policy-ASK").assertExists()
        composeRule.onNodeWithTag("files-export-policy-OVERWRITE").assertExists()

        composeRule.onNodeWithTag("files-export-dismiss").performClick()
        composeRule.waitUntil(WAIT_TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("files-export-dialog").fetchSemanticsNodes().isEmpty()
        }
    }

    // ── 导出 to an authorized tree through the UI: READ-ONLY grant, full path ───────────
    //
    // The production container keeps the REAL re-verification (ContentResolverSafTreeCheck). The
    // in-process fixture provider carries no persisted WRITE permission (the API 30+ platform
    // will not mint one for it without a real temporary grant — device-verified), so exporting
    // through the UI must be REFUSED before any byte is written: the result panel shows the
    // stable write-permission refusal and an INDEPENDENT resolver query proves the tree is
    // untouched. The WRITE happy path (create-document + verified re-read) is device-verified at
    // the facade layer (ImportExportFacadeDeviceTest.exportToATreeUnderAWriteGrantCreatesAndVerifies,
    // every re-verification fact real apart from the write bit).

    @Test
    fun exportToAnAuthorizedReadonlyTreeThroughTheUiIsRefusedBeforeAnyWrite() {
        val resolver = composeRule.activity.contentResolver
        // The grant exists BEFORE the dialog opens (the live list is re-verified per open/mode).
        val scope = container.safTree.grant(TransferTestDocumentsProvider.treeUri(), "UI Tree").scopeId

        seed("work/fresh-ui.txt", "fresh ui export")
        composeRule.navigateTo("files")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        waitTag("files-entry-work")
        composeRule.onNodeWithTag("files-entry-work").performClick()
        waitTag("files-entry-fresh-ui.txt")

        composeRule.onNodeWithTag("files-entry-fresh-ui.txt").performClick()
        waitTag("files-preview-dialog")
        composeRule.onNodeWithTag("files-viewer-actions").performClick()
        composeRule.onNodeWithTag("files-action-export").performClick()
        waitTag("files-export-dialog")

        composeRule.onNodeWithTag("files-export-tree").performClick()
        waitTag("files-export-scope-pick-$scope")
        composeRule.onNodeWithTag("files-export-scope-pick-$scope").performClick()
        composeRule.onNodeWithTag("files-export-policy-ASK").performClick()
        composeRule.onNodeWithTag("files-export-confirm").performClick()
        waitTag("files-export-result")

        // 最终结果: one item FAILED with the stable write-permission refusal — never a partial write.
        composeRule.onNodeWithText("成功 0 项，跳过/冲突/失败 1 项").assertExists()
        composeRule.onAllNodes(hasText("写权限", substring = true)).onFirst().assertExists()

        // Independent evidence: the read-only tree received nothing (real resolver query).
        assertFalse("a read-only grant writes nothing into the tree", treeContainsFreshUi(resolver))

        composeRule.onNodeWithTag("files-export-close").performClick()
        composeRule.waitUntil(WAIT_TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("files-export-dialog").fetchSemanticsNodes().isEmpty()
        }
    }

    /** True when the tree root's children (real resolver query) include fresh-ui.txt. */
    private fun treeContainsFreshUi(resolver: ContentResolver): Boolean {
        var found = false
        resolver
            .query(
                Uri.parse("content://${TransferTestDocumentsProvider.authority()}/document/tr/children"),
                null,
                null,
                null,
                null,
            )?.use { c ->
                // The fixture's tree child rows are positional: id, name, mime, size.
                while (c.moveToNext()) {
                    if (c.getString(1) == "fresh-ui.txt") found = true
                }
            }
        return found
    }

    // ── Helpers ──────────────────────────────────────────────────────────────────────────

    private fun seed(
        relative: String,
        content: String,
    ) {
        val f = wsRoot.resolve(relative)
        f.parentFile?.mkdirs()
        f.writeText(content)
    }

    companion object {
        private const val WAIT_TIMEOUT_MS = 30_000L
    }

    private fun waitTag(
        tag: String,
        timeoutMs: Long = WAIT_TIMEOUT_MS,
    ) {
        composeRule.waitUntil(timeoutMs) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
