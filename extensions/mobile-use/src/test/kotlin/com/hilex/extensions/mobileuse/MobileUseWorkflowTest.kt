package com.hilex.extensions.mobileuse

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.Sha256
import com.hilex.core.policy.AutomationSessionScope
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class MobileUseWorkflowTest {
    @get:Rule val folder = TemporaryFolder()
    private val pkg = "org.example.App"
    private val scope = AutomationSessionScope(setOf(pkg), emptySet(), 0, Instant.MAX)
    private var live: AutomationSessionScope? = scope
    private val files get() = MobileWorkflowFiles(folder.root) { live }
    private val settings get() = MobileUseWorkflowStore.open(folder.root)
    private val dir = MobileWorkflowPaths.PREFIX + pkg
    private val path = "$dir/创建笔记.md"
    private val content = "# 步骤\n\n打开列表。"

    private fun call(
        name: String,
        target: String = path,
        vararg values: Pair<String, String>,
    ) = ExecutableToolCall(
        "call",
        name,
        "1",
        buildJsonObject {
            put("path", target)
            values.forEach { put(it.first, it.second) }
        },
        ExecutionTargetType.LOCAL_ANDROID,
        Instant.now().plusSeconds(10),
        NoCancellation,
        "session",
        authorizationScopeRef = scope.toScopeRef(),
    )

    private fun receipt(call: ExecutableToolCall) =
        (files.execute(call) as ToolExecutorResult.Completed).output.jsonObject

    private fun write(
        text: String = content,
        target: String = path,
    ) = call("write", target, "content" to text)

    @Test fun ordinaryFileReceiptsAndSettingsUseTheSamePlainMarkdown() {
        assertTrue(receipt(call("glob", dir, "pattern" to "创建笔记.md")).getValue("matches").jsonArray.isEmpty())
        val first = receipt(write())
        assertEquals(JsonPrimitive(false), first["overwritten"])
        assertTrue(files.execute(write()) is ToolExecutorResult.Failed)
        val before = settings.list().single()
        assertEquals(content, before.markdown)
        assertEquals(content, settings.directory.resolve("$pkg/创建笔记.md").readText())
        assertEquals(JsonPrimitive(content), receipt(call("read").copy(sessionId = "other"))["text"])
        assertTrue(receipt(call("read", dir)).getValue("entries").jsonArray.isNotEmpty())
        val replacement = write("New route")
        val overwrite = replacement.copy(args = JsonObject(replacement.args + ("overwrite" to JsonPrimitive(true))))
        assertTrue(files.execute(overwrite) is ToolExecutorResult.Failed)
        receipt(overwrite.copy(observedFileVersion = Sha256(first.getValue("sha256").jsonPrimitive.content)))
        receipt(call("edit", path, "oldText" to "New", "newText" to "Updated"))
        assertEquals("Updated route", settings.list().single().markdown)
        assertTrue(settings.delete(before))
        assertFalse(settings.delete(before))
        receipt(write())
        assertEquals(JsonPrimitive(path), receipt(call("files_delete"))["path"])
        assertTrue(settings.list().isEmpty())
    }

    @Test fun retainedGrantCannotReadWhilePluginIsUnreadyOrAfterAdmissionCloses() {
        receipt(write())
        var ready = true
        val access = MobileWorkflowAccess({ ready }) { scope }
        val admitted = call("read").copy(authorizationScopeRef = access.scope("session")!!.toScopeRef())
        val executor = MobileWorkflowFiles(folder.root, access::scope)
        ready = false
        assertNull(access.scope("session"))
        assertTrue(executor.execute(admitted) is ToolExecutorResult.Failed)
        ready = true
        assertTrue(executor.execute(admitted) is ToolExecutorResult.Completed)
        var checks = 0
        val interrupted = MobileWorkflowAccess({ ++checks == 1 }) { scope }
        assertTrue(MobileWorkflowFiles(folder.root, interrupted::scope).execute(admitted) is ToolExecutorResult.Failed)
    }

    @Test fun isolationAndUnsafePathsFailWithoutPublishing() {
        assertNull(MobileWorkflowPaths.document(pkg, "../private"))
        assertNull(MobileWorkflowPaths.document(pkg, "a/b"))
        assertEquals("$dir/Café.md", MobileWorkflowPaths.document(pkg, "Cafe\u0301"))
        for (target in listOf(
            "scope:mobile-use:.",
            "scope:mobile-use:org.other/secret.md",
            "$dir/.private.md",
            "$dir/x/y.md",
            "$dir/name.txt",
        )) {
            assertTrue(files.execute(write(target = target)) is ToolExecutorResult.Failed)
        }
        for (grant in listOf(
            null,
            scope.copy(expiresAt = Instant.EPOCH),
            scope.copy(grantId = "changed"),
            scope.copy(allApplications = true, allowedPackages = emptySet(), deniedPackages = setOf(pkg)),
        )) {
            live = grant
            assertTrue(files.execute(write()) is ToolExecutorResult.Failed)
            assertTrue(files.execute(call("read", dir)) is ToolExecutorResult.Failed)
        }
        assertTrue(settings.list().isEmpty())
    }

    @Test fun editAndWriteValidateFinalBytesAndRetainPreviousDocument() {
        receipt(write())
        for (text in listOf("password", " ", "a".repeat(4097))) {
            val edit = call("edit", path, "oldText" to content, "newText" to text)
            assertTrue(files.execute(edit) is ToolExecutorResult.Failed)
            assertTrue(files.execute(write(text, "$dir/other.md")) is ToolExecutorResult.Failed)
            assertEquals(content, settings.list().single().markdown)
        }
        val original = settings.directory.resolve("$pkg/创建笔记.md").toPath()
        val outside = folder.root.resolve("outside").toPath()
        Files.move(original, outside)
        Files.createSymbolicLink(original, outside)
        assertTrue(files.execute(call("read")) is ToolExecutorResult.Failed)
        assertTrue(files.execute(call("files_delete")) is ToolExecutorResult.Failed)
        assertEquals(content, outside.toFile().readText())
    }

    @Test fun concurrentCreateCapacityAndRevocationRemainBounded() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val results = pool.invokeAll(List(2) { Callable { files.execute(write()) } }).map { it.get() }
            assertEquals(1, results.count { it is ToolExecutorResult.Completed })
            assertEquals(1, results.count { it is ToolExecutorResult.Failed })
        } finally {
            pool.shutdownNow()
        }
        repeat(31) { receipt(write(target = "$dir/Note $it.md")) }
        assertTrue(files.execute(write(target = "$dir/Extra.md")) is ToolExecutorResult.Failed)
        assertEquals(32, settings.list().size)
        var checks = 0
        val revoked = MobileWorkflowFiles(folder.root) { scope.takeIf { ++checks == 1 } }
        assertTrue(revoked.execute(call("files_delete")) is ToolExecutorResult.Failed)
        assertEquals(32, settings.list().size)
        assertFalse(files.execute(write().copy(deadline = Instant.EPOCH)) is ToolExecutorResult.Completed)
    }
}
