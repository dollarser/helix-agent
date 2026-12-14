package com.hilex.app.ui

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.MainActivity
import com.hilex.app.files.FileManagerService.FileOpResult
import com.hilex.app.files.SharedStorageAccess
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolVersion
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Fresh instrumentation process per host-supplied Android 10 grant or mount state. */
class LegacySharedVolumeDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val args get() = InstrumentationRegistry.getArguments()

    @RequiresStorageHostPhase
    @Test fun systemDecisionIsRequeriedAfterForegroundRequest() {
        val phase = args.getString("legacyStoragePhase")
        assumeTrue(Build.VERSION.SDK_INT == 29 && phase in setOf("allow", "deny"))
        compose.resetDeterministicUiState()
        assertEquals("not-granted", receipt("hilex_permission_status"))
        val request = CompletableFuture.supplyAsync { receipt("hilex_request_permission") }
        val button = if (phase == "allow") "permission_allow_button" else "permission_deny_button"
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        compose.waitUntil(10_000) {
            val root = automation.rootInActiveWindow
            listOf("com.android.permissioncontroller", "com.google.android.permissioncontroller").any { pkg ->
                root?.findAccessibilityNodeInfosByViewId("$pkg:id/$button").orEmpty().any {
                    it.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
            }
        }
        compose.waitUntil(10_000) { automation.rootInActiveWindow?.packageName == compose.activity.packageName }
        val expected = if (phase == "allow") "granted" else "not-granted"
        assertEquals(expected, request.get(10, TimeUnit.SECONDS))
        assertEquals(expected, receipt("hilex_permission_status"))
    }

    @RequiresStorageHostPhase
    @Test fun installedGrantControlsProjectExternalFiles() {
        val phase = args.getString("legacyStoragePhase")
        assumeTrue(Build.VERSION.SDK_INT == 29 && phase in setOf("read", "write", "revoked"))
        val access = SharedStorageAccess(compose.activity)
        val manager = compose.container().fileManager
        val scope = SharedStorageAccess.SCOPE_ID
        val dir = requireNotNull(args.getString("fixtureDirectory"))
        val marker = requireNotNull(args.getString("fixtureMarker"))
        assertEquals(phase != "revoked", access.isGranted())
        assertEquals(phase == "write", access.isWritable())
        assertEquals(if (phase == "write") "granted" else "not-granted", receipt("hilex_permission_status"))
        if (phase == "revoked") {
            assertTrue(access.directories().isEmpty())
            assertFalse(manager.sources().any { it.scopeId == scope })
        } else {
            val primary = access.resolveRoot(scope).toFile()
            assertEquals(marker, manager.previewText(scope, "$dir/marker.txt"))
            assertEquals(phase == "write", manager.sources().single { it.scopeId == scope }.supportsMutation)
            assertEquals(phase == "write", manager.createFile(scope, dir, "created-$phase") is FileOpResult.Ok)
            assertEquals(phase == "write", File(primary, "$dir/created-$phase").exists())
        }
    }

    @RequiresStorageHostPhase
    @Test fun removableVolumeTracksActualMount() {
        val phase = args.getString("legacyStoragePhase")
        assumeTrue(phase in setOf("mounted", "unmounted"))
        val uuid = requireNotNull(args.getString("volumeUuid"))
        val access = SharedStorageAccess(compose.activity)
        val id = SharedStorageAccess.volumeScope(uuid)
        assertTrue(access.isWritable())
        if (phase == "mounted") {
            val root = access.resolveRoot(id).toFile().canonicalFile
            assertEquals(File("/storage/$uuid").canonicalFile, root)
            assertEquals(args.getString("fixtureMarker"), root.resolve("helix-test-marker.txt").readText())
        } else {
            assertFalse(access.directories().any { it.scopeId == id })
            org.junit.Assert.assertThrows(com.hilex.core.workspace.ScopeNotAvailable::class.java) {
                access.resolveRoot(id)
            }
        }
    }

    private fun receipt(name: String): String {
        val registry = compose.container().toolPipeline.registry
        val descriptor = registry.resolve(ToolName(name), ToolVersion(1))
        val result =
            registry.executor(descriptor.name, descriptor.version).execute(
                ExecutableToolCall(
                    "legacy-$name",
                    name,
                    "1",
                    buildJsonObject { put("permission", "allFiles") },
                    ExecutionTargetType.LOCAL_ANDROID,
                    Instant.now().plusSeconds(10),
                    NoCancellation,
                ),
            )
        assertTrue(result.toString(), result is ToolExecutorResult.Completed)
        return (result as ToolExecutorResult.Completed)
            .output.jsonObject
            .getValue("status")
            .jsonPrimitive.content
    }
}
