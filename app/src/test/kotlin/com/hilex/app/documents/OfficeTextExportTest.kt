package com.hilex.app.documents

import com.helix.core.model.CancelSignal
import com.helix.core.model.ExecutionTargetType
import com.helix.core.model.NoCancellation
import com.helix.core.storage.content.FileContentStore
import com.helix.core.workspace.FileScopePath
import com.helix.core.workspace.ScopeRootResolver
import com.helix.core.workspace.WorkspaceArtifactStore
import com.helix.core.workspace.WorkspaceFileBackend
import com.helix.extensions.documents.DocumentException
import com.helix.extensions.documents.OfficeTextTool
import com.helix.tools.framework.ExecutableToolCall
import com.helix.tools.framework.ToolExecutorResult
import com.helix.tools.framework.ToolSchemaValidation
import com.helix.tools.framework.ToolSchemaValidator
import com.hilex.app.files.NioManualFileBackend
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

class OfficeTextExportTest {
    @get:Rule val tmp = TemporaryFolder()
    private val root by lazy { tmp.newFolder("workspace") }
    private val staging by lazy { tmp.newFolder("private") }
    private val store by lazy {
        WorkspaceArtifactStore(ScopeRootResolver { root.toPath() })
    }
    private val source by lazy {
        store.ensureLayout("app")
        root.resolve("input/source.docx").also { it.writeText("observed bytes") }
    }
    private val target get() = root.resolve("output/copy.docx")
    private val original by lazy { FileContentStore.sha256Hex(source) }
    private val bytes = byteArrayOf(0x50, 0x4b, 3, 4, 5, 6)

    private fun call(
        filename: String = "copy.docx",
        hash: String = original,
    ) = ExecutableToolCall(
        "id",
        OfficeTextTool.NAME,
        "1",
        buildJsonObject {
            put("filename", filename)
            put("path", "scope:app:input/source.docx")
            put("sourceSha256", hash)
            put("location", 1)
            put("oldText", "text")
            put("newText", "")
        },
        ExecutionTargetType.LOCAL_ANDROID,
        Instant.now().plusSeconds(30),
        NoCancellation,
        "session",
        "turn",
    )

    private fun inPlace(
        path: String,
        hash: String = original,
    ): ExecutableToolCall {
        val request = call(hash = hash)
        return request.copy(
            args = JsonObject(request.args - "filename" + ("path" to JsonPrimitive(path))),
        )
    }

    private fun tool(
        workspace: WorkspaceArtifactStore = store,
        resolve: (FileScopePath) -> FileScopePath = { it },
        edit: (ExecutableToolCall, File, File, String) -> Unit,
    ) = OfficeTextExport(
        workspace,
        staging,
        { s, t -> s == "session" && t == "turn" },
        { _, row ->
            assertEquals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", row.mediaType)
            assertEquals(FileContentStore.sha256Hex(target), row.sha256)
            "artifact-id"
        },
        edit,
        resolve,
    )

    @Test fun editsOnlyTheVerifiedPrivateSnapshotAndNeverOverwrites() {
        val request = call()
        val tool =
            tool { _, input, output, format ->
                assertEquals(staging, input.parentFile)
                assertEquals(staging, output.parentFile)
                assertEquals("docx", format)
                assertEquals(original, FileContentStore.sha256Hex(input))
                output.writeBytes(bytes)
            }
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(OfficeTextTool.descriptor().inputSchema, request.args),
        )
        val result = (tool.execute(request) as ToolExecutorResult.Completed).output.jsonObject
        assertEquals("artifact-id", result.getValue("artifactRef").jsonPrimitive.content)
        assertTrue((tool.execute(request) as ToolExecutorResult.Failed).sideEffectFree)
        assertEquals(original, FileContentStore.sha256Hex(source))
        assertArrayEquals(bytes, target.readBytes())
        assertTrue(staging.listFiles()!!.isEmpty())
    }

    @Test fun staleBytesBadDestinationsAndWrongOwnerNeverReachEditor() {
        val request = call()
        val tool = tool { _, _, _, _ -> throw AssertionError("Editor reached without valid source and destination") }
        source.appendText(" new revision")
        for (c in listOf(request, call("../copy.docx"), call("copy.pptx"), request.copy(turnId = "other"))) {
            assertTrue((tool.execute(c) as ToolExecutorResult.Failed).sideEffectFree)
        }
        assertFalse(target.exists())
        assertTrue(staging.listFiles()!!.isEmpty())
    }

    @Test fun validationFailureIsNotCancellationAndDiscardsPartialCandidate() {
        val tool =
            tool { _, _, output, _ ->
                output.writeBytes(bytes)
                throw DocumentException("UNSUPPORTED_EDIT")
            }
        val failure = tool.execute(call()) as ToolExecutorResult.Failed
        assertTrue(failure.sideEffectFree && failure.detail.contains("UNSUPPORTED_EDIT"))
        assertFalse(target.exists())
        assertTrue(staging.listFiles()!!.isEmpty())
    }

    @Test fun replacesManagedOriginalAndReturnsVerifiedDigest() {
        val file = source.copyTo(root.resolve("work/source.docx"))
        val path = "scope:app:work/source.docx"
        val result = tool { _, _, output, _ -> output.writeBytes(bytes) }.execute(inPlace(path))
        val output = (result as ToolExecutorResult.Completed).output.jsonObject
        assertEquals(setOf("path", "size", "sha256", "mediaType"), output.keys)
        assertEquals(path, output.getValue("path").jsonPrimitive.content)
        assertEquals(bytes.size.toString(), output.getValue("size").jsonPrimitive.content)
        assertEquals(FileContentStore.sha256Hex(file), output.getValue("sha256").jsonPrimitive.content)
        assertArrayEquals(bytes, file.readBytes())
        assertFalse(target.exists())
        assertTrue(staging.listFiles()!!.isEmpty())
    }

    @Test fun matchingFilenameEditsOnlyTheRequestedOriginal() {
        val filename = "(Quarterly) report.DOCX"
        val originalFile = source.copyTo(root.resolve("work/$filename"))
        val unrelated = source.copyTo(root.resolve("output/$filename"))
        val request = inPlace("scope:app:work/$filename")
        val sameLeaf = request.copy(args = JsonObject(request.args + ("filename" to JsonPrimitive(filename))))
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(OfficeTextTool.descriptor().inputSchema, sameLeaf.args),
        )
        val executor = tool { _, _, output, _ -> output.writeBytes(bytes) }
        assertTrue(executor.execute(sameLeaf) is ToolExecutorResult.Completed)
        assertArrayEquals(bytes, originalFile.readBytes())
        assertEquals(original, FileContentStore.sha256Hex(unrelated))
        val imported = call(filename = "source.docx")
        assertTrue((executor.execute(imported) as ToolExecutorResult.Failed).sideEffectFree)
        assertEquals(original, FileContentStore.sha256Hex(source))
    }

    @Test fun refusesInputCopiesAndRejectsAChangeDuringEditing() {
        val file = source.copyTo(root.resolve("work/source.docx"))
        val executor =
            tool { _, _, output, _ ->
                file.writeText("another writer")
                output.writeBytes(bytes)
            }
        val rejected = executor.execute(inPlace("scope:app:input/source.docx")) as ToolExecutorResult.Failed
        assertTrue(rejected.sideEffectFree)
        assertEquals(original, FileContentStore.sha256Hex(file))
        val stale = executor.execute(inPlace("scope:app:work/source.docx")) as ToolExecutorResult.Failed
        assertTrue(stale.sideEffectFree && stale.detail.contains("SOURCE_CHANGED"))
        assertEquals("another writer", file.readText())
    }

    @Test fun cancellationAfterEditingLeavesOriginalUntouched() {
        val file = source.copyTo(root.resolve("work/source.docx"))
        var stopped = false
        val cancel =
            object : CancelSignal {
                override fun isCancelled() = stopped
            }
        val request = inPlace("scope:app:work/source.docx").copy(cancel = cancel)
        val result =
            tool { _, _, output, _ ->
                output.writeBytes(bytes)
                stopped = true
            }.execute(request) as ToolExecutorResult.CancelledWithEffectTruth
        assertTrue(result.sideEffectFree)
        assertEquals(original, FileContentStore.sha256Hex(file))
        assertTrue(staging.listFiles()!!.isEmpty())
    }

    @Test fun remappedBindingCannotRetargetOriginalEvenWithIdenticalBytes() {
        val first = source.copyTo(root.resolve("work/first.docx"))
        val second = source.copyTo(root.resolve("work/second.docx"))
        var backing = "work/first.docx"
        val executor =
            tool(resolve = { FileScopePath("app", backing) }) { _, _, output, _ ->
                output.writeBytes(bytes)
                backing = "work/second.docx"
            }
        val failure = executor.execute(inPlace("scope:bound:source.docx")) as ToolExecutorResult.Failed
        assertTrue(failure.sideEffectFree)
        assertEquals(original, FileContentStore.sha256Hex(first))
        assertEquals(original, FileContentStore.sha256Hex(second))
    }

    @Test fun externalMappingsWriteTheOriginalThroughTheirAuthorizedBackend() {
        val roots = ScopeRootResolver { root.toPath() }
        val delegate = NioManualFileBackend("saf-test", roots, false) {}
        var writable = true
        var corrupt = false
        var writing = false
        val documents =
            object : WorkspaceFileBackend by delegate {
                override fun validateMutation(path: String) = check(writable)

                override fun write(path: String) =
                    delegate.write(path).also {
                        writing = true
                        if (corrupt) it.write(1)
                    }
            }
        val workspace =
            WorkspaceArtifactStore(
                roots,
                documentBackend = { if (it == "saf-test") documents else null },
                externalScope = { true },
                checkWriteAccess = { check(writable) },
            )
        val request = inPlace("scope:bound:source.docx")
        var backing = "shared-test"
        val executor =
            tool(workspace, { FileScopePath(backing, "input/source.docx") }) { _, _, output, _ ->
                output.writeBytes(bytes)
            }
        for (scope in listOf("shared-test", "saf-test")) {
            backing = scope
            source.writeText("observed bytes")
            assertTrue(executor.execute(request) is ToolExecutorResult.Completed)
            assertArrayEquals(bytes, source.readBytes())
        }
        source.writeText("observed bytes")
        writable = false
        assertTrue((executor.execute(request) as ToolExecutorResult.Failed).sideEffectFree)
        assertEquals(original, FileContentStore.sha256Hex(source))
        writable = true
        writing = false
        val cancelOnPublish =
            object : CancelSignal {
                override fun isCancelled() = writing
            }
        val cancelled =
            executor.execute(
                request.copy(cancel = cancelOnPublish),
            ) as ToolExecutorResult.CancelledWithEffectTruth
        assertTrue(cancelled.requiresReview && !cancelled.sideEffectFree)
        assertArrayEquals(bytes, source.readBytes())
        source.writeText("observed bytes")
        corrupt = true
        val uncertain = executor.execute(request) as ToolExecutorResult.Failed
        assertTrue(uncertain.requiresReview && !uncertain.sideEffectFree)
        assertFalse(bytes.contentEquals(source.readBytes()))
    }
}
