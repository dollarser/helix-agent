package com.hilex.app.ui

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.AppContainer
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * HXA-046 文件管理 UI, verified on a real device (the consumer gate runs this; the developer build
 * also passes it — the extra all-files source is simply one more chip the test ignores). It drives
 * the same [com.hilex.app.files.FileManagerService] facade the model's `files.*` tools use, so the
 * containment / no-default-overwrite / trash round-trip are exercised through the UI the user sees,
 * with files seeded into the real app workspace (`filesDir/workspaces/app/work`).
 *
 * Covers the roadmap line end to end: 来源标识 (Workspace chip + current-source label), 路径面包屑
 * (root → region navigation), 名称/大小排序, 列表/网格视图, 多选, 文本预览 + MIME/大小/哈希, 重命名
 * 冲突 (询问 → 跳过, never a default overwrite), 删除到回收站/恢复/永久删除, 新建文件夹, and the
 * 分享 action's presence (its real [File] handoff is JVM-tested; the OS chooser is not asserted).
 * The long-operation 进度/取消 mechanics are covered by the JVM [FileManagerServiceTest].
 */
@RunWith(AndroidJUnit4::class)
class FilesScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var container: AppContainer

    /** The app workspace's real root on device (== AppContainer's `workspaces/app`). */
    private val wsRoot: File get() = composeRule.activity.filesDir.resolve("workspaces/app")

    @Before
    fun setUp() {
        container = (composeRule.activity.application as HelixApplication).appContainer
        // Start with a fresh conversation after the optional first-launch permission review.
        composeRule.resetDeterministicUiState()
        // Start every test from a clean slate: clear the three user regions (files AND any
        // subdirectories a previous test created) plus the trash, then recreate the layout. Test
        // order is not guaranteed, so each test must leave no residue for the next — the files-only
        // delete that was here leaked a created folder (e.g. work/newdir) into the next test's listing.
        listOf("input", "work", "output").forEach { region ->
            val dir = wsRoot.resolve(region)
            dir.deleteRecursively()
            dir.mkdirs()
        }
        val trash = wsRoot.resolve(".helix").resolve("trash")
        trash.deleteRecursively()
        trash.mkdirs()
    }

    // ── 来源标识 + 路径面包屑 + 列表 ─────────────────────────────────────────────────────

    @Test
    fun listsWorkspaceSourceAndNavigatesByBreadcrumb() {
        seed("work/alpha.txt", "hello alpha")
        seed("work/nested/beta.txt", "hello beta")
        composeRule.navigateTo("files")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()

        // 来源标识: the always-present Workspace is the current (and, in consumer, only) source.
        waitTag("files-entry-work")
        composeRule
            .onNodeWithTag(
                "files-source-current",
            ).assertTextContains(composeRule.activity.getString(com.hilex.app.R.string.files_local), substring = true)

        // Root lists the three user regions; .helix is hidden.
        composeRule.onNodeWithTag("files-entry-input").assertExists()
        composeRule.onNodeWithTag("files-entry-output").assertExists()
        composeRule
            .onAllNodes(tagPrefix("files-entry-.helix"))
            .fetchSemanticsNodes()
            .isEmpty()
            .let { assertTrue(".helix must be hidden at the workspace root", it) }

        // Drill into work and a nested folder, then use the ancestor crumb.
        composeRule.onNodeWithTag("files-entry-work").performClick()
        waitTag("files-entry-alpha.txt")
        composeRule.onNodeWithTag("files-breadcrumb-root").assertDoesNotExist()
        composeRule.onNodeWithTag("files-entry-nested").performClick()
        waitTag("files-entry-beta.txt")
        composeRule.onNodeWithTag("files-breadcrumb-crumb-work").performClick()
        waitTag("files-entry-alpha.txt")
    }

    // ── 排序 + 列表/网格视图 + 多选 ───────────────────────────────────────────────────────

    @Test
    fun sortsByNameAndSizeSwitchesViewAndMultiSelects() {
        seed("work/a.txt", "1") // 1 byte
        seed("work/b.txt", "222") // 3 bytes
        composeRule.navigateTo("files")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        waitTag("files-entry-work")
        composeRule.onNodeWithTag("files-entry-work").performClick()
        waitTag("files-entry-a.txt")

        // Default NAME sort: a.txt before b.txt. SIZE sort (desc): b.txt (3) before a.txt (1).
        assertEquals("files-entry-a.txt", entryTags().first())
        composeRule.onNodeWithTag("files-controls-open").performClick()
        composeRule.onNodeWithTag("files-sort-open").performScrollTo().performClick()
        composeRule.onNodeWithTag("files-sort-SIZE").performScrollTo().performClick()
        composeRule.waitUntil(5_000) { entryTags().firstOrNull() == "files-entry-b.txt" }
        assertEquals("files-entry-b.txt", entryTags().first())

        // 网格视图: the same entries re-render in the grid.
        composeRule.onNodeWithTag("files-controls-open").performClick()
        composeRule.onNodeWithTag("files-view-open").performScrollTo().performClick()
        composeRule.onNodeWithTag("files-view-grid").performScrollTo().performClick()
        composeRule.waitUntil(5_000) { entryTags().size >= 2 }
        assertTrue(
            "grid still lists both entries",
            entryTags().containsAll(listOf("files-entry-a.txt", "files-entry-b.txt")),
        )

        composeRule.onNodeWithTag("files-entry-a.txt").performTouchInput { longClick() }
        composeRule.onNodeWithTag("files-entry-select").performClick()
        waitTag("files-batch-copy")
        assertSelectionCount(1)
        composeRule.onNodeWithTag("files-entry-b.txt").performClick()
        assertSelectionCount(2)
        composeRule.onNodeWithTag("files-batch-move").assertExists()
        composeRule.onNodeWithTag("files-batch-trash").assertExists()
        composeRule.onNodeWithTag("files-entry-b.txt").performTouchInput { longClick() }
        assertSelectionCount(1)
        composeRule.onNodeWithTag("files-batch-clear").performScrollTo().performClick()
        composeRule.onNodeWithTag("files-batch-copy").assertDoesNotExist()
        composeRule.onNodeWithTag("files-entry-actions-a.txt").assertExists()
    }

    private fun assertSelectionCount(count: Int) {
        val label = composeRule.activity.getString(com.hilex.app.R.string.files_selected_count, count)
        composeRule.onNodeWithText(label).assertExists()
    }

    @Test
    fun listFileAndFolderExposeActionsByLongPressAndOverflow() = checkEntryMenus("list")

    @Test
    fun gridFileAndFolderExposeActionsByLongPressAndOverflow() = checkEntryMenus("grid")

    private fun checkEntryMenus(view: String) {
        seed("work/note.txt", "file")
        seed("work/folder/nested.txt", "nested")
        composeRule.navigateTo("files")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        waitTag("files-entry-work")
        composeRule.onNodeWithTag("files-entry-work").performClick()
        waitTag("files-entry-note.txt")
        composeRule.onNodeWithTag("files-controls-open").performClick()
        composeRule.onNodeWithTag("files-view-open").performScrollTo().performClick()
        composeRule.onNodeWithTag("files-view-$view").performScrollTo().performClick()

        for ((name, copyTag) in listOf("note.txt" to "files-entry-copy", "folder" to "files-copy-folder")) {
            fun assertMenuAndDismiss() {
                for (tag in listOf(
                    "files-entry-rename",
                    "files-entry-delete",
                    "files-entry-move",
                )) {
                    composeRule.onNodeWithTag(tag).assertExists()
                }
                val activity = composeRule.activity
                composeRule
                    .onNodeWithTag(copyTag)
                    .assertTextContains(activity.getString(com.hilex.feature.conversation.R.string.files_copy))
                composeRule
                    .onNodeWithTag("files-entry-select")
                    .assertTextContains(activity.getString(com.hilex.app.R.string.files_multi_select))
                val sync = composeRule.onNodeWithTag("files-copy-to-helix")
                if (name == "folder") {
                    sync.assertDoesNotExist()
                } else {
                    sync.assertTextContains(activity.getString(com.hilex.app.R.string.files_copy_to_helix))
                }
                composeRule.onNodeWithTag("files-batch-copy").assertDoesNotExist()
                Espresso.pressBack()
                composeRule.onNodeWithTag("files-entry-select").assertDoesNotExist()
            }
            composeRule.onNodeWithTag("files-entry-$name").performTouchInput { longClick() }
            assertMenuAndDismiss()
            composeRule.onNodeWithTag("files-entry-actions-$name").performClick()
            assertMenuAndDismiss()
        }
    }

    // ── 预览 + MIME/大小/哈希 ─────────────────────────────────────────────────────────────

    @Test
    fun previewsTextFileWithHashInfo() {
        seed("work/note.txt", "hello alpha")
        composeRule.navigateTo("files")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        waitTag("files-entry-work")
        composeRule.onNodeWithTag("files-entry-work").performClick()
        waitTag("files-entry-note.txt")

        composeRule.onNodeWithTag("files-entry-note.txt").performClick()
        waitTag("files-preview-text")

        assertEquals("hello alpha", nodeText("files-preview-text"))
        openViewerDetails()
        composeRule.onNodeWithTag("files-info-sha").assertIsDisplayed()
        val sha = nodeText("files-info-sha")
        assertTrue(
            "hash line must be a SHA-256: $sha",
            sha.startsWith("SHA-256：") && sha.length >= "SHA-256：".length + 64,
        )
    }

    @Test
    fun unavailablePreviewShowsFailureAndCanBeReopenedAfterRepair() {
        seed("work/note.txt", "original")
        seed("work/target.txt", "target")
        composeRule.navigateTo("files")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        composeRule.onNodeWithTag("files-entry-work").performScrollTo().performClick()
        waitTag("files-entry-note.txt")
        val file = wsRoot.resolve("work/note.txt").toPath()
        java.nio.file.Files
            .delete(file)
        java.nio.file.Files
            .createSymbolicLink(file, wsRoot.resolve("work/target.txt").toPath())
        composeRule.onNodeWithTag("files-entry-note.txt").performClick()
        waitTag("files-preview-error")
        composeRule.onNodeWithTag("files-preview-text").assertDoesNotExist()
        composeRule.onNodeWithTag("files-preview-close").performClick()
        java.nio.file.Files
            .delete(file)
        seed("work/note.txt", "repaired")
        composeRule.onNodeWithTag("files-entry-note.txt").performClick()
        waitTag("files-preview-text")
        assertEquals("repaired", nodeText("files-preview-text"))
        openViewerDetails()
    }

    @Test
    fun binaryWithoutPreviewStillShowsCompletedMetadata() {
        seed("work/data.bin", "\u0000binary")
        composeRule.navigateTo("files")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        composeRule.onNodeWithTag("files-entry-work").performScrollTo().performClick()
        waitTag("files-entry-data.bin")
        composeRule.onNodeWithTag("files-entry-data.bin").performClick()
        waitTag("files-preview-none")
        composeRule.onNodeWithTag("files-preview-loading").assertDoesNotExist()
        openViewerDetails()
    }

    @Test
    fun longTextPreviewKeepsTheMetadataReachable() {
        seed("work/long.txt", (1..100).joinToString("\n") { "preview line $it" })
        composeRule.navigateTo("files")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        waitTag("files-entry-work")
        composeRule.onNodeWithTag("files-entry-work").performClick()
        waitTag("files-entry-long.txt")
        composeRule.onNodeWithTag("files-entry-long.txt").performClick()
        waitTag("files-preview-text")
        openViewerDetails()
        composeRule.onNodeWithTag("files-info-sha").assertIsDisplayed()
        assertTrue(nodeText("files-info-sha").startsWith("SHA-256："))
    }

    // ── 冲突: 重命名 onto an existing file → 询问, 跳过 never overwrites ─────────────────

    @Test
    fun renameConflictAsksAndSkipNeverOverwrites() {
        seed("work/a.txt", "keep-me-a")
        seed("work/b.txt", "keep-me-b")
        composeRule.navigateTo("files")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        waitTag("files-entry-work")
        composeRule.onNodeWithTag("files-entry-work").performClick()
        waitTag("files-entry-a.txt")

        composeRule.onNodeWithTag("files-entry-a.txt").performClick()
        waitTag("files-preview-dialog")
        composeRule.onNodeWithTag("files-viewer-actions").performClick()
        composeRule.onNodeWithTag("files-action-rename").performClick()
        waitTag("files-rename-dialog")
        composeRule.onNodeWithTag("files-rename-field").performTextInput("b.txt")
        composeRule.onNodeWithTag("files-rename-confirm").performClick()

        // The rename onto the occupied b.txt must surface the 询问 dialog, not clobber it.
        waitTag("files-conflict-dialog")
        composeRule.onNodeWithTag("files-conflict-skip").performClick()
        composeRule.waitUntil(5_000) { nodeText("files-status").contains("已跳过") }
        assertTrue(nodeText("files-status").contains("已跳过"))

        // 禁止默认覆盖: neither file was touched by the skipped rename.
        assertEquals("keep-me-b", File(wsRoot, "work/b.txt").readText())
        assertEquals("keep-me-a", File(wsRoot, "work/a.txt").readText())
    }

    // ── trash: 删除到回收站 → 恢复 → 永久删除 ─────────────────────────────────────────────

    @Test
    fun trashesRestoresAndPurges() {
        seed("work/doomed.txt", "bye")
        composeRule.navigateTo("files")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        waitTag("files-entry-work")
        composeRule.onNodeWithTag("files-entry-work").performClick()
        waitTag("files-entry-doomed.txt")

        // 删除到回收站 (single-file delete goes through the batch path with progress).
        composeRule.onNodeWithTag("files-entry-doomed.txt").performClick()
        waitTag("files-preview-dialog")
        composeRule.onNodeWithTag("files-viewer-actions").performClick()
        composeRule.onNodeWithTag("files-action-trash").performClick()
        composeRule.waitUntil(5_000) { nodeText("files-status").contains("完成") }

        // The file is now in the trash (not in the listing); the panel lists it.
        composeRule.onNodeWithTag("files-controls-open").performClick()
        composeRule.onNodeWithTag("files-trash-open").performScrollTo().performClick()
        waitTagPrefix("files-trash-entry-")
        composeRule.onNodeWithTag("files-trash-back").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("files-entry-doomed.txt").fetchSemanticsNodes().isEmpty()
        }

        // 恢复: back in the trash panel, restore the single entry → it returns to work/.
        composeRule.onNodeWithTag("files-controls-open").performClick()
        composeRule.onNodeWithTag("files-trash-open").performScrollTo().performClick()
        waitTagPrefix("files-trash-entry-")
        composeRule.onAllNodes(tagPrefix("files-trash-restore-"), true).onFirst().performClick()
        composeRule.waitUntil(5_000) { nodeText("files-status").contains("已恢复") }
        composeRule.onNodeWithTag("files-trash-back").performClick()
        waitTag("files-entry-doomed.txt")
        assertEquals("bye", File(wsRoot, "work/doomed.txt").readText())

        // 永久删除: trash again, then purge → the trash ends up empty.
        composeRule.onNodeWithTag("files-entry-doomed.txt").performClick()
        waitTag("files-preview-dialog")
        composeRule.onNodeWithTag("files-viewer-actions").performClick()
        composeRule.onNodeWithTag("files-action-trash").performClick()
        composeRule.waitUntil(5_000) { nodeText("files-status").contains("完成") }
        composeRule.onNodeWithTag("files-controls-open").performClick()
        composeRule.onNodeWithTag("files-trash-open").performScrollTo().performClick()
        waitTagPrefix("files-trash-entry-")
        composeRule.onAllNodes(tagPrefix("files-trash-purge-"), true).onFirst().performClick()
        composeRule.onNodeWithTag("files-trash-confirm-message").assertTextContains("doomed.txt", substring = true)
        composeRule.onNodeWithTag("files-trash-cancel").performClick()
        waitTagPrefix("files-trash-entry-")
        composeRule.onAllNodes(tagPrefix("files-trash-purge-"), true).onFirst().performClick()
        composeRule.onNodeWithTag("files-trash-confirm").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(tagPrefix("files-trash-entry-"), true).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun emptyTrashConfirmsCountAndDeletesOnlyConfirmedEntries() {
        val files = container.fileManager
        val scopeId = files.defaultSource.scopeId
        for (name in listOf("first.txt", "second.txt", "at-confirm.txt", "late.txt")) seed("work/$name", name)
        files.trash(scopeId, "work/first.txt")
        files.trash(scopeId, "work/second.txt")
        composeRule.navigateTo("files")
        waitTag("files-home-trash")
        composeRule.onNodeWithTag("files-home-trash").performScrollTo().performClick()
        waitTagPrefix("files-trash-entry-")
        composeRule.onNodeWithTag("files-trash-empty").performClick()
        waitTag("files-trash-confirm-message")
        val expected = composeRule.activity.getString(com.hilex.app.R.string.files_empty_trash_confirm, 2)
        composeRule.onNodeWithTag("files-trash-confirm-message").assertTextContains(expected)
        composeRule.onNodeWithTag("files-trash-cancel").performClick()
        assertEquals(2, files.trashSnapshot(scopeId).size)

        files.trash(scopeId, "work/at-confirm.txt")
        composeRule.onNodeWithTag("files-trash-empty").performClick()
        waitTag("files-trash-confirm-message")
        composeRule.onNodeWithTag("files-trash-confirm-message").assertTextContains(
            composeRule.activity.getString(com.hilex.app.R.string.files_empty_trash_confirm, 3),
        )
        files.trash(scopeId, "work/late.txt")
        composeRule.onNodeWithTag("files-trash-confirm").performClick()
        composeRule.waitUntil(10_000) {
            files.trashSnapshot(scopeId).map { it.originalRelativePath } == listOf("work/late.txt")
        }
    }

    @Test
    fun trashPageAndPartialRetryKeepNewArrivalsOutsideTheConfirmedSet() {
        val trash = wsRoot.resolve(".helix/trash")
        repeat(50) { trash.resolve("1700000000000-deadbeef__work%2Fitem-$it").writeText("x") }
        val folder = trash.resolve("1700000000001-deadbeef__work%2Ffolder").apply { mkdir() }
        val original = wsRoot.resolve("work/keep").apply { writeText("keep") }
        val link = folder.resolve("link").toPath()
        java.nio.file.Files
            .createSymbolicLink(link, original.toPath())
        composeRule.navigateTo("files")
        waitTag("files-home-trash")
        composeRule.onNodeWithTag("files-home-trash").performScrollTo().performClick()
        waitTag("files-trash-next")
        composeRule.onNodeWithTag("files-trash-next").performClick()
        waitTag("files-trash-entry-${folder.name}")
        composeRule.onNodeWithTag("files-trash-empty").performClick()
        waitTag("files-trash-confirm-message")
        composeRule.onNodeWithTag("files-trash-confirm").performClick()
        waitTag("files-trash-retry")
        assertEquals(listOf(folder.name), trash.list()?.toList())
        assertEquals("keep", original.readText())
        java.nio.file.Files
            .delete(link)
        val late = trash.resolve("1700000000002-deadbeef__work%2Flate").apply { writeText("late") }
        composeRule.onNodeWithTag("files-trash-retry").performClick()
        waitTag("files-trash-confirm-message")
        composeRule.onNodeWithTag("files-trash-confirm").performClick()
        composeRule.waitUntil(5_000) { !folder.exists() }
        assertEquals("late", late.readText())
    }

    // ── 新建文件夹 + 分享 action presence ────────────────────────────────────────────────

    @Test
    fun createsFolderAndExposesShare() {
        seed("work/share.txt", "share me")
        composeRule.navigateTo("files")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        waitTag("files-entry-work")
        composeRule.onNodeWithTag("files-entry-work").performClick()
        waitTag("files-entry-share.txt")

        // 新建文件夹.
        composeRule.onNodeWithTag("files-controls-open").performClick()
        composeRule.onNodeWithTag("files-newfolder").performScrollTo().performClick()
        waitTag("files-newfolder-dialog")
        composeRule.onNodeWithTag("files-newfolder-field").performTextInput("newdir")
        composeRule.onNodeWithTag("files-newfolder-confirm").performClick()
        waitTag("files-entry-newdir")

        // 分享: the action is present on a file's detail dialog (its FileProvider handoff is
        // JVM-tested; the OS chooser is intentionally not driven on-device).
        composeRule.onNodeWithTag("files-entry-share.txt").performClick()
        waitTag("files-preview-dialog")
        composeRule.onNodeWithTag("files-viewer-actions").performClick()
        composeRule.onNodeWithTag("files-action-share").assertExists()
    }

    // ── Helpers ──────────────────────────────────────────────────────────────────────────

    /** Seeds a file into the app workspace under [relative] (e.g. "work/note.txt"). */
    @Test
    fun copiesAbsolutePathAndFolderFromLongPressMenu() {
        seed("work/folder/nested/note.txt", "folder copy fixture")
        composeRule.navigateTo("files")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        waitTag("files-entry-work")
        composeRule.onNodeWithTag("files-controls-open").performClick()
        composeRule.onNodeWithTag("files-copy-current-directory").assertDoesNotExist()
        composeRule.onNodeWithTag("files-controls-close").performClick()
        composeRule.onNodeWithTag("files-entry-work").performClick()
        waitTag("files-entry-folder")
        composeRule.onNodeWithTag("files-entry-folder").performClick()
        waitTag("files-entry-nested")
        composeRule.onNodeWithTag("files-directory-name").assertTextContains("folder")

        val clipboard = composeRule.activity.getSystemService(android.content.ClipboardManager::class.java)
        val previous = composeRule.runOnIdle { clipboard.primaryClip }
        try {
            composeRule.onNodeWithTag("files-copy-path").performClick()
            assertEquals(
                wsRoot.resolve("work/folder").canonicalPath,
                awaitClipboardText(clipboard, wsRoot.resolve("work/folder").canonicalPath),
            )
        } finally {
            composeRule.runOnIdle {
                if (previous != null) {
                    clipboard.setPrimaryClip(previous)
                } else if (android.os.Build.VERSION.SDK_INT >= 28) {
                    clipboard.clearPrimaryClip()
                }
            }
        }

        composeRule.onNodeWithTag("files-breadcrumb-crumb-work").performClick()
        waitTag("files-entry-folder")
        composeRule.onNodeWithTag("files-entry-folder").performTouchInput { longClick() }
        composeRule.onNodeWithTag("files-copy-folder").performClick()
        composeRule.onNodeWithTag("files-dest-cancel").performClick()
        assertTrue(!wsRoot.resolve("output/folder").exists())
        composeRule.onNodeWithTag("files-entry-folder").performTouchInput { longClick() }
        composeRule.onNodeWithTag("files-copy-folder").performClick()
        waitTag("files-dest-folder-output")
        composeRule.onNodeWithTag("files-dest-folder-output").performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(hasTestTag("files-dest-confirm") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("files-dest-confirm").performClick()
        val copied = wsRoot.resolve("output/folder/nested/note.txt")
        composeRule.waitUntil(10_000) { copied.isFile }
        assertEquals("folder copy fixture", copied.readText())
        assertTrue(wsRoot.resolve("work/folder/nested/note.txt").isFile)
    }

    @Test
    fun overwriteCopyAndMovePromptOnlyForExistingDestinations() {
        seed("work/folder/nested.txt", "new")
        seed("output/folder/nested.txt", "old")
        seed("work/clean.txt", "move")
        composeRule.navigateTo("files")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        waitTag("files-entry-work")
        composeRule.onNodeWithTag("files-entry-work").performClick()
        waitTag("files-entry-folder")

        fun copyFolder() {
            composeRule.onNodeWithTag("files-entry-folder").performTouchInput { longClick() }
            composeRule.onNodeWithTag("files-copy-folder").performClick()
            chooseOverwriteDestination()
        }
        copyFolder()
        waitTag("files-overwrite-dialog")
        composeRule.onNodeWithText("output/folder/nested.txt", substring = true).assertExists()
        composeRule.onNodeWithTag("files-overwrite-cancel").performClick()
        assertEquals("old", wsRoot.resolve("output/folder/nested.txt").readText())
        copyFolder()
        waitTag("files-overwrite-dialog")
        composeRule.onNodeWithTag("files-overwrite-confirm").performClick()
        composeRule.waitUntil(10_000) {
            runCatching { wsRoot.resolve("output/folder/nested.txt").readText() }.getOrNull() == "new"
        }
        assertTrue(wsRoot.resolve("work/folder/nested.txt").isFile)
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("files-batch-progress").fetchSemanticsNodes().isEmpty()
        }

        waitTag("files-entry-clean.txt")
        composeRule.onNodeWithTag("files-entry-clean.txt").performTouchInput { longClick() }
        composeRule.onNodeWithTag("files-entry-select").performClick()
        composeRule.onNodeWithTag("files-batch-move").performClick()
        chooseOverwriteDestination()
        composeRule.waitUntil(10_000) {
            wsRoot.resolve("output/clean.txt").isFile && !wsRoot.resolve("work/clean.txt").exists()
        }
        composeRule.onNodeWithTag("files-overwrite-dialog").assertDoesNotExist()
    }

    @Test
    fun entryMenusCopyFileAndMoveFolderToChosenDestination() {
        seed("work/note.txt", "copy me")
        seed("work/folder/nested.txt", "move me")
        composeRule.navigateTo("files")
        composeRule.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
        waitTag("files-entry-work")
        composeRule.onNodeWithTag("files-entry-work").performClick()
        waitTag("files-entry-note.txt")

        composeRule.onNodeWithTag("files-entry-actions-note.txt").performClick()
        composeRule.onNodeWithTag("files-entry-copy").performClick()
        chooseOverwriteDestination()
        val copied = wsRoot.resolve("output/note.txt")
        composeRule.waitUntil(10_000) { copied.isFile && copied.readText() == "copy me" }
        assertEquals("copy me", wsRoot.resolve("work/note.txt").readText())
        waitTag("files-entry-actions-folder")
        composeRule.onNodeWithTag("files-entry-actions-folder").performClick()
        composeRule.onNodeWithTag("files-entry-move").performClick()
        chooseOverwriteDestination()
        val moved = wsRoot.resolve("output/folder/nested.txt")
        composeRule.waitUntil(10_000) { moved.isFile && !wsRoot.resolve("work/folder").exists() }
        assertEquals("move me", moved.readText())
    }

    private fun chooseOverwriteDestination() {
        waitTag("files-dest-folder-output")
        composeRule.onNodeWithTag("files-dest-folder-output").performClick()
        composeRule.onNodeWithTag("files-dest-policy").performClick()
        composeRule.onNodeWithTag("files-policy-OVERWRITE").performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(hasTestTag("files-dest-confirm") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("files-dest-confirm").performClick()
    }

    private fun awaitClipboardText(
        clipboard: android.content.ClipboardManager,
        expected: String,
    ): String? {
        var value: String? = null
        composeRule.waitUntil(10_000) {
            value =
                composeRule.runOnIdle {
                    clipboard.primaryClip
                        ?.getItemAt(0)
                        ?.text
                        ?.toString()
                }
            value == expected
        }
        return value
    }

    private fun seed(
        relative: String,
        content: String,
    ) {
        val f = wsRoot.resolve(relative)
        f.parentFile?.mkdirs()
        f.writeText(content)
    }

    private fun tagPrefix(prefix: String): SemanticsMatcher =
        SemanticsMatcher("tag-prefix:$prefix") { node -> tagOf(node).startsWith(prefix) }

    /** The `files-entry-*` node tags in current visual (tree) order — the first is the top row. */
    private fun entryTags(): List<String> =
        composeRule
            .onAllNodes(tagPrefix("files-entry-"), true)
            .fetchSemanticsNodes()
            .map { tagOf(it) }

    private fun nodeText(tag: String): String = textOf(composeRule.onNodeWithTag(tag).fetchSemanticsNode())

    private fun tagOf(node: SemanticsNode): String =
        if (node.config.contains(SemanticsProperties.TestTag)) node.config.get(SemanticsProperties.TestTag) else ""

    private fun textOf(node: SemanticsNode): String =
        node.config
            .getOrElse(SemanticsProperties.Text) { emptyList() }
            .joinToString("") { it.text }

    companion object {
        /**
         * Budget for [waitTag]/[waitTagPrefix]. Each test cold-starts a fresh MainActivity
         * (JUnit4 rule), so the first wait absorbs app cold start + first frame on the
         * slowest supported emulator image (API 29). `waitUntil` returns as soon as the
         * condition holds, so healthy runs pay nothing for the budget. (The API 29
         * ComposeTimeoutExceptions first seen during HXA-048 were production defects —
         * `java.*` stdlib calls missing from the API 29 platform (`Stream.toList()` in
         * `WorkspaceArtifactStore.listDir`, API 31+; `InputStream.skipNBytes` in
         * `ReadWindow`) — not a budget problem; see
         * docs/bug-fixes/2026-09-03-jvm-stdlib-calls-missing-on-api29.md.)
         */
        private const val WAIT_TIMEOUT_MS = 30_000L
    }

    private fun openViewerDetails() {
        composeRule.onNodeWithTag("files-viewer-actions").performClick()
        composeRule.onNodeWithTag("files-action-details").performClick()
        waitTag("files-info-sha")
    }

    private fun waitTag(
        tag: String,
        timeoutMs: Long = WAIT_TIMEOUT_MS,
    ) {
        try {
            composeRule.waitUntil(timeoutMs) {
                composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (failure: ComposeTimeoutException) {
            val tree =
                runCatching { composeRule.onAllNodes(isRoot(), useUnmergedTree = true).printToString(maxDepth = 20) }
                    .getOrElse { "Semantics snapshot unavailable: ${it.message}" }
            throw AssertionError("Timed out waiting for $tag\n$tree", failure)
        }
    }

    private fun waitTagPrefix(
        prefix: String,
        timeoutMs: Long = WAIT_TIMEOUT_MS,
    ) {
        composeRule.waitUntil(timeoutMs) {
            composeRule.onAllNodes(tagPrefix(prefix), true).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
