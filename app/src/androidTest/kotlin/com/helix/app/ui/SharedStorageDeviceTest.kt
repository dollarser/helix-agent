package com.helix.app.ui

import android.os.Build
import android.os.Environment
import android.view.KeyEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.app.MainActivity
import com.helix.app.files.SharedStorageAccess
import com.helix.core.model.AgentMode
import com.helix.core.model.DispatchOutcomeCode
import com.helix.core.model.ExecutionTargetType
import com.helix.core.model.OperationEffect
import com.helix.core.model.OperationRule
import com.helix.core.model.SafetyProfile
import com.helix.core.model.SessionPermissionMode
import com.helix.core.model.ToolDispatchOutcome
import com.helix.core.model.ToolName
import com.helix.core.model.ToolVersion
import com.helix.core.policy.DataOrigin
import com.helix.core.policy.SessionPermissionConfig
import com.helix.core.policy.WorkspaceScope
import com.helix.tools.framework.ToolDispatchRequest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

class SharedStorageDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @RequiresStorageHostPhase
    @Test fun grantedRootNavigationKeepsAgentScopeSeparate() =
        SharedStoragePermissionRule().withGrant {
            assumeTrue(Build.VERSION.SDK_INT >= 30)
            compose.resetDeterministicUiState()
            val folderName = "helix-root-${UUID.randomUUID()}"

            @Suppress("DEPRECATION")
            val folder = File(Environment.getExternalStorageDirectory(), folderName)
            try {
                val access = SharedStorageAccess(compose.activity)
                assertTrue(access.isGranted())
                assertTrue(folder.mkdir())
                folder.resolve("readme.txt").writeText("shared storage fixture")
                compose.navigateTo("files")
                compose.onNodeWithTag("files-shared-open").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("files-entry-$folderName").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("files-entry-$folderName").performScrollTo().assertIsDisplayed()
                verifyExternalReadDenial(folderName)
                val manager = compose.container().fileManager
                assertTrue(manager.sources().single { it.scopeId == SharedStorageAccess.SCOPE_ID }.supportsMutation)
                assertThrows(Exception::class.java) { manager.list(SharedStorageAccess.SCOPE_ID, "../") }
            } finally {
                folder.deleteRecursively()
            }
        }

    @RequiresStorageHostPhase
    @Test fun downloadsShortcutBackReturnsToHome() =
        SharedStoragePermissionRule().withGrant {
            compose.resetDeterministicUiState()
            val name = "helix-shortcut-${UUID.randomUUID()}"

            @Suppress("DEPRECATION")
            val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val child = downloads.resolve(name)
            check(child.mkdirs())
            try {
                child.resolve("readme.txt").writeText("shared storage fixture")
                compose.navigateTo("files")
                compose.onNodeWithTag("files-quick-Download").performScrollTo().performClick()
                waitForEntry("files-entry-$name")
                compose.onNodeWithTag("files-entry-$name").performScrollTo().performClick()
                waitForEntry("files-entry-readme.txt")
                pressSystemBack()
                waitForEntry("files-entry-$name")
                pressSystemBack()
                waitForEntry("files-quick-Download")
                compose.onNodeWithTag("files-quick-Download").assertIsDisplayed()
            } finally {
                child.deleteRecursively()
            }
        }

    @RequiresStorageHostPhase
    @Test fun copiesDownloadFolderToHelixInput() =
        SharedStoragePermissionRule().withGrant {
            compose.resetDeterministicUiState()
            val name = "helix-copy-${UUID.randomUUID()}"

            @Suppress("DEPRECATION")
            val source = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).resolve(name)
            val target = compose.activity.filesDir.resolve("workspaces/app/input/$name")
            check(source.mkdirs())
            try {
                val file = source.resolve("nested/readme.txt")
                check(source.resolve("nested").mkdirs())
                file.writeText("shared copy fixture")
                compose.navigateTo("files")
                compose.onNodeWithTag("files-quick-Download").performScrollTo().performClick()
                waitForEntry("files-entry-actions-$name")
                compose.onNodeWithTag("files-entry-actions-$name").performScrollTo().performClick()
                compose.onNodeWithTag("files-copy-to-helix").performClick()
                compose.onNodeWithTag("files-copy-to-helix-confirm").performClick()
                waitForEntry("files-status")
                assertTrue(target.resolve("nested/readme.txt").readText() == "shared copy fixture")
                assertTrue(file.isFile)
            } finally {
                source.deleteRecursively()
                target.deleteRecursively()
            }
        }

    @RequiresStorageHostPhase
    @Test fun movesWorkspaceFileToNewSharedFolderAndOpensDestination() =
        SharedStoragePermissionRule().withGrant {
            compose.resetDeterministicUiState()
            val folderName = "helix-transfer-${UUID.randomUUID()}"
            val name = "$folderName.txt"
            val source = compose.activity.filesDir.resolve("workspaces/app/output/$name")
            source.parentFile?.mkdirs()
            source.writeText("cross-location move")
            @Suppress("DEPRECATION")
            val destination =
                Environment
                    .getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS,
                    ).resolve(folderName)
            try {
                compose.navigateTo("files")
                compose.onNodeWithTag("files-home-source-app").performScrollTo().performClick()
                waitForEntry("files-entry-output")
                compose.onNodeWithTag("files-entry-output").performClick()
                waitForEntry("files-entry-$name")
                compose.onNodeWithTag("files-entry-$name").performTouchInput { longClick() }
                compose.onNodeWithTag("files-batch-move").performClick()
                compose.onNodeWithTag("files-dest-up").performClick()
                compose.onNodeWithTag("files-dest-location-${SharedStorageAccess.SCOPE_ID}").performClick()
                waitForEntry("files-dest-folder-Download")
                compose.onNodeWithTag("files-dest-folder-Download").performScrollTo().performClick()
                waitForDestinationPath(" / Download")
                waitForEnabled("files-dest-new-folder")
                compose.onNodeWithTag("files-dest-new-folder").performClick()
                compose.onNodeWithTag("files-dest-folder-name").performTextInput(folderName)
                compose.onNodeWithTag("files-dest-create-folder").performClick()
                waitForEnabled("files-dest-confirm")
                waitForDestinationPath("Download/$folderName")
                compose.onNodeWithTag("files-dest-confirm").performClick()
                waitForEntry("files-batch-open-destination")
                compose.onNodeWithTag("files-batch-open-destination").performClick()
                waitForEntry("files-entry-$name")
                compose.onNodeWithTag("files-entry-$name").assertIsDisplayed()
                compose.waitUntil(10_000) {
                    runCatching { destination.resolve(name).readText() }.getOrNull() == "cross-location move"
                }
                assertFalse(source.exists())
            } finally {
                source.delete()
                destination.deleteRecursively()
            }
        }

    private fun waitForDestinationPath(path: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText(path, substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForEnabled(tag: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForEntry(tag: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun pressSystemBack() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
    }

    @RequiresStorageHostPhase
    @Test fun revokingAppOpRemovesTheManualRootWithoutGrantingAgentAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            verifyHostRevocationPhase()
            return
        }
        val permissions = SharedStoragePermissionRule()
        permissions.withGrant {
            val access = SharedStorageAccess(compose.activity)
            assertTrue(access.isGranted())
            permissions.revokeAccess()
            assertFalse(access.isGranted())
            assertThrows(
                Exception::class.java,
            ) { compose.container().fileManager.list(SharedStorageAccess.SCOPE_ID, "") }
        }
    }

    private fun verifyHostRevocationPhase() {
        val instrumentation =
            androidx.test.platform.app.InstrumentationRegistry
                .getInstrumentation()
        val context = instrumentation.targetContext
        val marker = File(context.filesDir, "storage-revocation-fixture-pid")
        val access = SharedStorageAccess(context)
        when (
            androidx.test.platform.app.InstrumentationRegistry
                .getArguments()
                .getString("hxaStoragePhase")
        ) {
            "granted" -> {
                assertTrue(access.isGranted())
                marker.writeText(
                    android.os.Process
                        .myPid()
                        .toString(),
                )
            }

            "revoked" -> {
                assertTrue("Granted phase must precede revocation", marker.isFile)
                assertTrue(
                    "Revocation must be verified in a new process",
                    marker.readText() !=
                        android.os.Process
                            .myPid()
                            .toString(),
                )
                assertFalse(access.isGranted())
                assertThrows(
                    Exception::class.java,
                ) { compose.container().fileManager.list(SharedStorageAccess.SCOPE_ID, "") }
                assertTrue(marker.delete())
            }

            else -> {
                error("Run the host-controlled granted and revoked phases")
            }
        }
    }

    private fun verifyExternalReadDenial(folder: String) {
        val container = compose.container()
        val storage = container.storage
        val session = "manual-root-${UUID.randomUUID()}"
        val turn = "$session-turn"
        val now = System.currentTimeMillis()
        storage.sessions.create(session, "Manual root boundary", null, null, now)
        try {
            val rules =
                SessionPermissionConfig.copyPreset(SessionPermissionMode.FULL_ACCESS) +
                    (OperationEffect.FILE_READ_EXTERNAL to OperationRule.DENY)
            container.sessionPermissionEdit.saveSessionConfig(session, SessionPermissionConfig.custom(rules), now)
            storage.turns.start(turn, session, now)
            val request =
                ToolDispatchRequest(
                    toolCallId = "$turn-read",
                    turnId = turn,
                    sessionId = session,
                    toolName = ToolName("read"),
                    toolVersion = ToolVersion(1),
                    args = buildJsonObject { put("path", "scope:${SharedStorageAccess.SCOPE_ID}:$folder/readme.txt") },
                    mode = AgentMode.ACT,
                    profile = SafetyProfile.STANDARD,
                    executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                    dataOrigin = DataOrigin.WORKSPACE,
                    scope = WorkspaceScope(requireNotNull(storage.workspaces.binding(session)).workspaceId),
                    uiToken = "chat:$turn",
                    onExecutionStarting = { error("Denied external read reached execution") },
                )
            val outcome = container.toolPipeline.dispatcher.dispatch(request)
            assertTrue("Expected a session permission denial, got $outcome", outcome is ToolDispatchOutcome.Denied)
            val denial = outcome as ToolDispatchOutcome.Denied
            assertEquals(DispatchOutcomeCode.OPERATION_DENIED, denial.code)
            assertTrue(denial.detail, OperationEffect.FILE_READ_EXTERNAL.name in denial.detail)
        } finally {
            storage.deleteSessionPermanently(session)
        }
    }

    @Test fun deniedRootHasNoReadableSource() {
        val access = SharedStorageAccess(compose.activity)
        assertFalse(access.isGranted())
        val manager = compose.container().fileManager
        assertThrows(Exception::class.java) { manager.list(SharedStorageAccess.SCOPE_ID, "") }
        assertFalse(manager.sources().any { it.scopeId == SharedStorageAccess.SCOPE_ID })
    }
}
