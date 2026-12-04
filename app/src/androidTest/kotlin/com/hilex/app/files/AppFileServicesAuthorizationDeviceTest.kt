package com.hilex.app.files

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.AppDocumentBackends
import com.hilex.app.AppFileServices
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ScopeNotAvailable
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class AppFileServicesAuthorizationDeviceTest {
    @Test fun rawAndBoundScopesUseLiveGrantAndBindingChecks() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rawScope = "saf-${java.util.UUID.randomUUID()}"
        var translations = 0
        val production =
            AppDocumentBackends(context, { it == "ws-bound" }) { path ->
                translations++
                check(translations == 1) { "Workspace document changed" }
                FileScopePath(rawScope, path.relativePath)
            }
        for (selector in listOf(AppDocumentBackends(context), production)) {
            assertNull(selector.select("app"))
            val raw = requireNotNull(selector.select(rawScope))
            assertThrows(ScopeNotAvailable::class.java) { raw.stat("") }
        }
        assertEquals(0, translations)
        val bound = requireNotNull(production.select("ws-bound"))
        assertThrows(ScopeNotAvailable::class.java) { bound.stat("") }
        assertThrows(IllegalStateException::class.java) { bound.stat("") }
        assertEquals(2, translations)
    }

    @Test fun fileManagerRechecksStoreAndManualWriteAccessAfterRevocation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "file-services").toFile()
        try {
            val roots = ScopeRootResolver { root.toPath() }
            var writable = true
            val store = WorkspaceArtifactStore(roots, checkWriteAccess = { check(writable) { "store revoked" } })
            store.ensureLayout("app")
            val manager =
                AppFileServices(
                    context,
                    store,
                    roots,
                    "app",
                    { _, _ -> "" },
                    checkSharedWriteAccess = { check(writable) { "manual revoked" } },
                ).fileManager
            assertTrue(manager.makeDirectory("app", "work", "allowed") is FileManagerService.FileOpResult.Ok)
            val file = root.resolve("work/retained.txt").apply { writeText("retained") }
            writable = false
            assertEquals(
                FileManagerService.FileOpResult.Error("store revoked"),
                manager.trash("app", "work/retained.txt"),
            )
            assertTrue(manager.makeDirectory("app", "work", "denied") is FileManagerService.FileOpResult.Error)
            assertFalse(root.resolve("work/denied").exists())
            assertEquals("retained", file.readText())
        } finally {
            root.deleteRecursively()
        }
    }
}
