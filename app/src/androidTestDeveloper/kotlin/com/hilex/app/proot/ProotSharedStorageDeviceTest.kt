package com.hilex.app.proot

import android.os.Build
import android.os.Environment
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.files.SharedStorageAccess
import com.hilex.app.terminal.ManualTerminalActivity
import com.hilex.app.ui.RequiresStorageHostPhase
import com.hilex.app.ui.SharedStoragePermissionRule
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.runtime.proot.ipc.ProotJobState
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class ProotSharedStorageDeviceTest {
    private val app get() = ApplicationProvider.getApplicationContext<HelixApplication>()

    @RequiresStorageHostPhase
    @Test fun manualTerminalUsesBothNamesInPlaceAfterReattach() =
        withSharedFile { file ->
            ensureInstalledRuntime(app)
            val workspace = File(file.parentFile, "shared-test-${UUID.randomUUID()}").apply { check(mkdir()) }
            val terminal = requireNotNull(app.appContainer.manualTerminal)
            ActivityScenario.launch(ManualTerminalActivity::class.java).use { activity ->
                runBlocking {
                    val started = terminal.start(workspace.canonicalPath, 60_000)
                    try {
                        assertEquals(workspace.canonicalPath, started.workspace)
                        terminal.attach(started.sessionId).detach()
                        val connection = terminal.attach(started.sessionId)
                        try {
                            val script = editScript(file) + " && printf done > /workspace/result.txt\n"
                            assertEquals("ACCEPTED", connection.write(script.toByteArray()))
                            withTimeout(20_000) { while (workspace.resolve("result.txt").length() != 4L) delay(50) }
                            assertEquals(started.workspace, terminal.query(started.sessionId).workspace)
                            assertEquals("host-alias-real", file.readText())
                        } finally {
                            connection.detach()
                        }
                    } finally {
                        activity.close()
                        terminal.stop(started.sessionId)
                        withTimeout(15_000) { while (!terminal.query(started.sessionId).canSettle) delay(50) }
                        terminal.settle(started.sessionId)
                        workspace.deleteRecursively()
                    }
                }
            }
        }

    @RequiresStorageHostPhase
    @Test fun jobAndBashUpdateTheSameOriginalOutsideTheirWorkspace() =
        withSharedFile { file ->
            ActivityScenario.launch(MainActivity::class.java).use {
                DetachedJobJourneyFixture(app).use { f ->
                    f.start(editScript(file) + " && printf done > /workspace/result.txt")
                    assertEquals(ProotJobState.SUCCEEDED, f.awaitTerminal().state)
                    assertEquals("done", f.output.readText())
                    assertEquals("host-alias-real", file.readText())
                    file.writeText("host")
                    val workspace = requireNotNull(f.storage.workspaces.binding(f.id)).workspaceId
                    val args =
                        buildJsonObject {
                            put("workspace", "scope:$workspace:")
                            put("script", editScript(file))
                        }
                    val outcome = f.dispatch(f.id, f.id, UUID.randomUUID().toString(), LinuxRunTool.NAME, args)
                    assertTrue(outcome.toString(), outcome is ToolDispatchOutcome.Succeeded)
                    assertEquals("host-alias-real", file.readText())
                }
            }
        }

    /** Host places marker.txt in a public fixture directory before switching the effective OS grant. */
    @RequiresStorageHostPhase
    @Test fun freshShellRespectsReadOnlyOrRevokedAndroidAccess() {
        val args = InstrumentationRegistry.getArguments()
        val phase = args.getString("legacyStoragePhase") ?: args.getString("hxaStoragePhase")
        assumeTrue(phase == "revoked" || (Build.VERSION.SDK_INT == 29 && phase == "read"))
        val access = SharedStorageAccess(app)
        assertEquals(phase == "read", access.isGranted())
        assertTrue(!access.isWritable())
        val directory = requireNotNull(args.getString("fixtureDirectory"))
        require(directory.isNotBlank() && directory.split('/').all { it.isNotEmpty() && it != "." && it != ".." })
        val marker = requireNotNull(args.getString("fixtureMarker"))
        val root = Environment.getExternalStorageDirectory()
        val real = quote(root.resolve("$directory/marker.txt").path)
        val alias = quote("/sdcard/$directory/marker.txt")
        val probe =
            if (phase == "read") {
                "test \"\$(cat $alias)\" = ${quote(marker)} && test \"\$(cat $real)\" = ${quote(marker)} && " +
                    "! ( : >> $alias ) && ! ( : >> $real )"
            } else {
                "! cat $alias && ! cat $real"
            }
        ActivityScenario.launch(MainActivity::class.java).use {
            DetachedJobJourneyFixture(app).use { f ->
                f.start("$probe && printf checked > result.txt")
                assertEquals(ProotJobState.SUCCEEDED, f.awaitTerminal().state)
                assertEquals("checked", f.output.readText())
            }
        }
    }

    private fun withSharedFile(block: (File) -> Unit) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("legacyStoragePhase") !in setOf("read", "revoked"))
        assumeTrue(args.getString("hxaStoragePhase") != "revoked")
        if (Build.VERSION.SDK_INT >= 30) assumeTrue(args.getString("hxaStoragePhase") == "granted")
        SharedStoragePermissionRule().withGrant {
            val access = SharedStorageAccess(app)
            check(access.isWritable(SharedStorageAccess.SCOPE_ID))
            val file = access.root().resolve("Documents/proot-${UUID.randomUUID()}.txt").toFile()
            check(file.parentFile!!.let { it.isDirectory || it.mkdirs() })
            check(file.createNewFile())
            try {
                file.writeText("host")
                block(file)
            } finally {
                check(file.delete())
            }
        }
    }

    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"

    private fun editScript(file: File): String {
        val real = quote(file.absolutePath)
        val alias = quote("/sdcard/Documents/${file.name}")
        return "test \"\$(cat $alias)\" = host && printf %s -alias >> $alias && " +
            "test \"\$(cat $real)\" = host-alias && printf %s -real >> $real && " +
            "test \"\$(cat $alias)\" = host-alias-real"
    }
}
