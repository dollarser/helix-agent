package com.hilex.extensions.mobileuse

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.Sha256
import com.hilex.core.policy.PluginSelectionScope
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
    private val selections = mutableMapOf("session" to "first-selection", "other" to "other-selection")
    private val files get() = MobileWorkflowFiles(folder.root, selections::get)
    private val settings get() = MobileUseWorkflowStore.open(folder.root)
    private val dir = MobileWorkflowPaths.PREFIX + pkg
    private val path = "$dir/create-note.md"

    private fun skill(
        name: String,
        body: String,
    ) = "---\nname: $name\ndescription: 打开列表\n---\n$body"

    private val content = skill("create-note", "# 步骤\n\n打开列表。")

    private fun call(
        name: String,
        target: String = path,
        vararg values: Pair<String, String>,
        session: String = "session",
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
        session,
        authorizationScopeRef = selections[session]?.let { PluginSelectionScope(it).toScopeRef() },
    )

    private fun receipt(call: ExecutableToolCall) =
        (files.execute(call) as ToolExecutorResult.Completed).output.jsonObject

    private fun write(
        text: String = content,
        target: String = path,
    ) = call("write", target, "content" to text)

    @Test fun ordinaryFileReceiptsAndSettingsUseTheSameSkillFile() {
        assertTrue(receipt(call("glob", dir, "pattern" to "create-note.md")).getValue("matches").jsonArray.isEmpty())
        val first = receipt(write())
        assertEquals(JsonPrimitive(false), first["overwritten"])
        assertTrue(files.execute(write()) is ToolExecutorResult.Failed)
        val before = settings.list().single()
        assertEquals(content, before.markdown)
        assertEquals(content, settings.directory.resolve("$pkg/create-note.md").readText())
        assertEquals(JsonPrimitive(content), receipt(call("read", session = "other"))["text"])
        assertTrue(receipt(call("read", dir)).getValue("entries").jsonArray.isNotEmpty())
        val replacement = write(skill("create-note", "New route"))
        val overwrite = replacement.copy(args = JsonObject(replacement.args + ("overwrite" to JsonPrimitive(true))))
        assertTrue(files.execute(overwrite) is ToolExecutorResult.Failed)
        receipt(overwrite.copy(observedFileVersion = Sha256(first.getValue("sha256").jsonPrimitive.content)))
        receipt(call("edit", path, "oldText" to "New", "newText" to "Updated"))
        assertEquals(skill("create-note", "Updated route"), settings.list().single().markdown)
        assertTrue(settings.delete(before))
        assertFalse(settings.delete(before))
        receipt(write())
        assertEquals(JsonPrimitive(path), receipt(call("files_delete"))["path"])
        assertTrue(settings.list().isEmpty())
    }

    @Test fun catalogKeepsTheFileSelectorButChangesVersionOnlyAfterValidUpdates() {
        val first = receipt(write())
        settings.directory.resolve("$pkg/old-note.md").writeText("# Plain Markdown")

        fun entry() = settings.skills().single().catalogEntry
        val original = entry()
        assertEquals("mobile-workflow-create-note-1e8e89c785c66374f2b1", original.name)
        assertTrue(settings.skills().single().untrustedContent)
        assertEquals("$path — 打开列表", original.description)
        assertEquals(first.getValue("sha256").jsonPrimitive.content, original.contentHash)
        val invalid = call("edit", path, "oldText" to "create-note", "newText" to "other")
        assertTrue(files.execute(invalid) is ToolExecutorResult.Failed)
        assertEquals(original, entry())
        val updated = receipt(call("edit", path, "oldText" to "# 步骤", "newText" to "# 新步骤"))
        assertEquals(original.name, entry().name)
        assertFalse(original.contentHash == entry().contentHash)
        assertEquals(updated.getValue("sha256").jsonPrimitive.content, entry().contentHash)
        assertEquals(content.replace("# 步骤", "# 新步骤"), settings.skills().single().rawContent)
    }

    @Test fun workflowWindowsUseRealFileReceiptsOnlyWhileAuthorized() {
        receipt(write(skill("create-note", "abcd")))
        receipt(write(skill("other", "efgh"), "$dir/other.md"))

        fun window(
            name: String,
            target: String,
            key: String,
        ) = call(name, target).let {
            it.copy(args = JsonObject(it.args + (key to JsonPrimitive(Long.MAX_VALUE))))
        }
        val read = window("read", path, "maxBytes")
        val list = window("read", dir, "maxEntries")
        val glob = window("glob", dir, "maxResults")
        val offset = skill("create-note", "").toByteArray().size
        val args = read.args + ("offset" to JsonPrimitive(offset)) + ("maxBytes" to JsonPrimitive(2))
        val page = receipt(read.copy(args = JsonObject(args)))
        assertEquals(JsonPrimitive("ab"), page["text"])
        val next = read.copy(args = JsonObject(read.args + ("offset" to page.getValue("nextOffset"))))
        assertEquals(JsonPrimitive("cd"), receipt(next)["text"])
        assertEquals(2, receipt(list).getValue("entries").jsonArray.size)
        val matches = receipt(glob)
        assertEquals(2, matches.getValue("matches").jsonArray.size)
        assertTrue("nextOffset" !in matches)
        selections.remove("session")
        for (request in listOf(read, list, glob)) {
            assertEquals(ToolExecutorResult.Failed("WORKFLOW_TARGET_NOT_AUTHORIZED", true), files.execute(request))
        }
    }

    @Test fun revocationAndReselectionInvalidatePreviouslyBoundCalls() {
        receipt(write())
        val read = call("read")
        val delete = call("files_delete")
        val denied = ToolExecutorResult.Failed("WORKFLOW_TARGET_NOT_AUTHORIZED", true)
        assertEquals(denied, files.execute(read.copy(sessionId = "other")))
        assertEquals(denied, files.execute(read.copy(authorizationScopeRef = null)))
        selections.remove("session")
        assertEquals(denied, files.execute(read))
        assertEquals(denied, files.execute(delete))
        assertEquals(JsonPrimitive(content), receipt(call("read", session = "other"))["text"])
        selections["session"] = "second-selection"
        assertEquals(denied, files.execute(read))
        assertEquals(denied, files.execute(delete))
        assertEquals(JsonPrimitive(content), receipt(call("read"))["text"])
        receipt(call("files_delete"))
        assertTrue(settings.list().isEmpty())
    }

    @Test fun selectionRevokedDuringReadCannotReturnContents() {
        receipt(write())
        val read = call("read")
        val revoked = MobileWorkflowFiles(folder.root) { session -> selections.remove(session) }
        assertEquals(ToolExecutorResult.Failed("WORKFLOW_TARGET_NOT_AUTHORIZED", true), revoked.execute(read))
    }

    @Test fun selectedSessionCanReadAndWriteNotesForDifferentPackages() {
        val otherPath = MobileWorkflowPaths.PREFIX + "org.other/create-note.md"
        val otherContent = skill("create-note", "Other app steps")
        receipt(write())
        receipt(write(otherContent, otherPath))
        assertEquals(JsonPrimitive(content), receipt(call("read"))["text"])
        assertEquals(JsonPrimitive(otherContent), receipt(call("read", otherPath))["text"])
        assertEquals(setOf(content, otherContent), settings.skills().map { it.rawContent }.toSet())
    }

    @Test fun isolationAndUnsafePathsFailWithoutPublishing() {
        assertNull(MobileWorkflowPaths.document(pkg, "../private"))
        assertNull(MobileWorkflowPaths.document(pkg, "a/b"))
        assertEquals("$dir/Café.md", MobileWorkflowPaths.document(pkg, "Cafe\u0301"))
        for (target in listOf(
            "scope:mobile-use:.",
            "$dir/.private.md",
            "$dir/x/y.md",
            "$dir/name.txt",
        )) {
            assertTrue(files.execute(write(target = target)) is ToolExecutorResult.Failed)
        }
        selections.remove("session")
        assertEquals(ToolExecutorResult.Failed("WORKFLOW_TARGET_NOT_AUTHORIZED", true), files.execute(write()))
        assertTrue(settings.list().isEmpty())
    }

    @Test fun editAndWriteValidateFinalBytesAndRetainPreviousDocument() {
        receipt(write())
        val invalid =
            listOf(
                "# Old plain route",
                content.replace("name: create-note\n", ""),
                content.replace("description: 打开列表", "description: "),
                content.replace("name: create-note", "name: different"),
                content.replace("description:", "allowed-tools: bash\ndescription:"),
                content.replace("description:", "metadata: {}\ndescription:"),
                skill("create-note", " "),
                skill("create-note", "passcode"),
                skill("create-note", "a".repeat(4097)),
            )
        val rejected = ToolExecutorResult.Failed("WORKFLOW_INVALID_CONTENT", true)
        for (text in invalid) {
            val edit = call("edit", path, "oldText" to content, "newText" to text)
            assertEquals(rejected, files.execute(edit))
            assertEquals(rejected, files.execute(write(text.replace("create-note", "other"), "$dir/other.md")))
            assertEquals(content, settings.list().single().markdown)
        }
        val original = settings.directory.resolve("$pkg/create-note.md").toPath()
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
        repeat(31) { receipt(write(skill("note-$it", "Steps"), "$dir/note-$it.md")) }
        assertEquals(
            ToolExecutorResult.Failed("WORKFLOW_PACKAGE_FULL", true),
            files.execute(write(skill("extra", "Steps"), "$dir/extra.md")),
        )
        assertEquals(32, settings.list().size)
        val revoked = MobileWorkflowFiles(folder.root) { session -> selections.remove(session) }
        assertTrue(revoked.execute(call("files_delete")) is ToolExecutorResult.Failed)
        assertEquals(32, settings.list().size)
        selections["session"] = "second-selection"
        assertEquals(
            ToolExecutorResult.Failed("WORKFLOW_TARGET_NOT_AUTHORIZED", true),
            files.execute(call("read").copy(deadline = Instant.EPOCH)),
        )
    }
}
