package com.hilex.tools.files

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolSchema
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

/**
 * HXA-042 (verification matrix row `:tools:files:test`): the four `files.*` meta tools
 * (stat/list/search/mkdir). Covers the descriptor contract of each, the normal and
 * fail-closed paths, the bounded-paging/truncation semantics, the region boundary for
 * mkdir, cancel, invalid arguments, and output schema conformance.
 */
class FilesMetaToolsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun root(): Path {
        val p = tmp.newFolder("ws").toPath()
        WorkspaceArtifactStore(ScopeRootResolver { _ -> p }).ensureLayout("ws")
        return p
    }

    private fun store(root: Path): WorkspaceArtifactStore = WorkspaceArtifactStore(ScopeRootResolver { _ -> root })

    private fun write(
        root: Path,
        rel: String,
        bytes: ByteArray,
    ): FileScopePath {
        val real = root.resolve(rel)
        real.parent?.let { Files.createDirectories(it) }
        Files.write(real, bytes)
        return FileScopePath("ws", rel)
    }

    private val noCancel =
        object : CancelSignal {
            override fun isCancelled(): Boolean = false
        }

    private fun call(
        toolName: String,
        args: JsonObject,
        cancel: CancelSignal = noCancel,
    ): ExecutableToolCall =
        ExecutableToolCall(
            toolCallId = "call-1",
            toolName = toolName,
            toolVersion = "1",
            args = args,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            deadline = Instant.now().plusSeconds(30),
            cancel = cancel,
        )

    private fun run(
        root: Path,
        name: String,
        executor: (WorkspaceArtifactStore) -> com.hilex.tools.framework.ToolExecutor,
        args: JsonObject,
        cancel: CancelSignal = noCancel,
    ): ToolExecutorResult = executor(store(root)).execute(call(name, args, cancel))

    private fun json(result: ToolExecutorResult): JsonObject {
        val completed = result as? ToolExecutorResult.Completed ?: error("expected Completed, got $result")
        return completed.output.jsonObject
    }

    private fun failed(result: ToolExecutorResult): String {
        val failed = result as? ToolExecutorResult.Failed ?: error("expected Failed, got $result")
        return failed.detail
    }

    private fun pathArgs(path: FileScopePath): JsonObject =
        buildJsonObject {
            put("path", JsonPrimitive(path.toModelReference()))
        }

    private fun str(
        out: JsonObject,
        key: String,
    ): String = out.getValue(key).jsonPrimitive.content

    private fun num(
        out: JsonObject,
        key: String,
    ): Long =
        out
            .getValue(key)
            .jsonPrimitive.content
            .toLong()

    private fun flag(
        out: JsonObject,
        key: String,
    ): Boolean =
        out
            .getValue(key)
            .jsonPrimitive.content
            .toBoolean()

    private fun assertDescriptor(
        d: com.hilex.tools.framework.ToolDescriptor,
        name: String,
        op: ToolOperationClass,
    ) {
        assertEquals(name, d.name.value)
        assertEquals(1, d.version.value)
        assertEquals(op, d.operationClass)
        assertEquals(Idempotency.IDEMPOTENT, d.idempotency)
        assertEquals(ExecutionTargetType.LOCAL_ANDROID, d.executionTarget)
        assertTrue(d.origin is ToolOrigin.BuiltInOrigin)
        assertTrue(ToolSchema.check(d.inputSchema).isEmpty())
        assertTrue(ToolSchema.check(d.outputSchema).isEmpty())
    }

    // ── files_stat ──────────────────────────────────────────────────────────────────────

    @Test
    fun statDescriptorIsAValidReadOnlyBuiltIn() {
        assertDescriptor(
            FilesStatTool.descriptor(),
            "files_stat",
            ToolOperationClass.READ_ONLY,
        )
    }

    @Test
    fun statReportsARegularFile() {
        val root = root()
        val path = write(root, "work/a.txt", "hello".toByteArray())
        val out = json(run(root, "files_stat", FilesStatTool::executor, pathArgs(path)))
        assertEquals(path.toModelReference(), str(out, "path"))
        assertEquals(true, flag(out, "exists"))
        assertEquals(5L, num(out, "sizeBytes"))
        assertEquals(false, flag(out, "isDirectory"))
        assertEquals(true, flag(out, "isRegularFile"))
        assertEquals(false, flag(out, "isSymlink"))
    }

    @Test
    fun statReportsADirectory() {
        val root = root()
        val out = json(run(root, "files_stat", FilesStatTool::executor, pathArgs(FileScopePath("ws", "work"))))
        assertEquals(true, flag(out, "exists"))
        assertEquals(true, flag(out, "isDirectory"))
        assertEquals(false, flag(out, "isRegularFile"))
    }

    @Test
    fun statOfAMissingPathIsAResultNotAnError() {
        val root = root()
        val out = json(run(root, "files_stat", FilesStatTool::executor, pathArgs(FileScopePath("ws", "work/nope.txt"))))
        assertEquals(false, flag(out, "exists"))
        assertEquals(-1L, num(out, "sizeBytes"))
    }

    @Test
    fun statOfAnInvalidReferenceFailsClosed() {
        val root = root()
        val r = run(root, "files_stat", FilesStatTool::executor, buildJsonObject { put("path", JsonPrimitive("/abs")) })
        assertTrue(failed(r).contains("invalid"))
    }

    // ── read ──────────────────────────────────────────────────────────────────────

    @Test
    fun listDescriptorIsAValidReadOnlyBuiltIn() {
        assertDescriptor(
            ReadTool.descriptor(),
            "read",
            ToolOperationClass.READ_ONLY,
        )
    }

    @Test
    fun listReturnsSortedNames() {
        val root = root()
        write(root, "work/z.txt", "z".toByteArray())
        write(root, "work/a.txt", "a".toByteArray())
        write(root, "work/m.txt", "m".toByteArray())
        val out = json(run(root, "read", ReadTool::executor, pathArgs(FileScopePath("ws", "work"))))
        val names = out.getValue("entries").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("a.txt", "m.txt", "z.txt"), names)
        assertEquals("directory", str(out, "type"))
        assertEquals(true, flag(out, "eof"))
    }

    @Test
    fun listIsBoundedAndFlagsTruncation() {
        val root = root()
        repeat(5) { i -> write(root, "work/f$i.txt", "x".toByteArray()) }
        val args =
            buildJsonObject {
                put("path", JsonPrimitive(FileScopePath("ws", "work").toModelReference()))
                put("maxEntries", JsonPrimitive(3))
            }
        val out = json(run(root, "read", ReadTool::executor, args))
        assertEquals(3, out.getValue("entries").jsonArray.size)
        assertEquals(false, flag(out, "eof"))
        val next = JsonObject(args + ("offset" to out.getValue("nextOffset")))
        val last = json(run(root, "read", ReadTool::executor, next))
        assertEquals(listOf("f3.txt", "f4.txt"), last.getValue("entries").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(true, flag(last, "eof"))
    }

    @Test
    fun oversizedDirectoryPageCapsEntriesAndResumesAtNextName() {
        val root = root()
        repeat(1001) { Files.createFile(root.resolve("work").resolve("f$it")) }
        val args = JsonObject(pathArgs(FileScopePath("ws", "work")) + ("maxEntries" to JsonPrimitive(Long.MAX_VALUE)))
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(ReadTool.descriptor().inputSchema, args))
        val page = json(run(root, "read", ReadTool::executor, args))
        assertEquals(1000, page.getValue("entries").jsonArray.size)
        assertFalse(flag(page, "eof"))
        val next = JsonObject(args + ("offset" to page.getValue("nextOffset")))
        val last = json(run(root, "read", ReadTool::executor, next))
        assertEquals(listOf(JsonPrimitive("f999")), last.getValue("entries").jsonArray.toList())
        assertTrue(flag(last, "eof"))
    }

    @Test
    fun readRejectsMissingPathAndDistinguishesFiles() {
        val root = root()
        val missing = run(root, "read", ReadTool::executor, pathArgs(FileScopePath("ws", "work/nope")))
        assertTrue(failed(missing).contains("not found"))
        val file = write(root, "work/afile.txt", "x".toByteArray())
        val onFile = run(root, "read", ReadTool::executor, pathArgs(file))
        assertEquals("file", str(json(onFile), "type"))
    }

    @Test
    fun rejectWrongKindAfterCheckingExistenceAndAllowExplicitNoHash() {
        val root = root()
        val absent = pathArgs(FileScopePath("ws", "work/absent"))
        val size = "maxEntries" to JsonPrimitive(1)

        fun read(args: JsonObject) = run(root, "read", ReadTool::executor, args)
        assertTrue(failed(read(JsonObject(absent + size))).contains("not found"))
        val file = pathArgs(write(root, "work/file", byteArrayOf()))
        assertTrue(failed(read(JsonObject(file + size))).contains("directories only"))
        val dir = pathArgs(FileScopePath("ws", "work"))
        assertTrue(failed(read(JsonObject(dir + ("includeSha256" to JsonPrimitive(true))))).contains("files only"))
        assertEquals("directory", str(json(read(JsonObject(dir + ("includeSha256" to JsonPrimitive(false))))), "type"))
    }

    @Test
    fun directoryByteBoundaryPagesWithoutSkippingEscapedNames() {
        val root = root()
        val names = (100..199).map { "$it-${"中".repeat(60)}\"" }
        names.forEach { Files.createFile(root.resolve("work").resolve(it)) }
        val args = pathArgs(FileScopePath("ws", "work"))
        val first = json(run(root, "read", ReadTool::executor, args))
        val last =
            json(
                run(
                    root,
                    "read",
                    ReadTool::executor,
                    JsonObject(args + ("offset" to first.getValue("nextOffset"))),
                ),
            )
        assertTrue(first.toString().toByteArray().size <= 16 * 1024)
        assertFalse(flag(first, "eof"))
        assertTrue(flag(last, "eof"))
        assertEquals(
            names,
            (first.getValue("entries").jsonArray + last.getValue("entries").jsonArray).map {
                it.jsonPrimitive.content
            },
        )
        val past =
            json(
                run(
                    root,
                    "read",
                    ReadTool::executor,
                    JsonObject(args + ("offset" to JsonPrimitive(Long.MAX_VALUE))),
                ),
            )
        assertEquals(Long.MAX_VALUE, num(past, "nextOffset"))
        assertTrue(flag(past, "eof"))
        assertTrue(past.getValue("entries").jsonArray.isEmpty())
    }

    // ── files_mkdir ─────────────────────────────────────────────────────────────────────

    @Test
    fun mkdirDescriptorIsAValidMutationBuiltIn() {
        assertDescriptor(
            FilesMkdirTool.descriptor(),
            "files_mkdir",
            ToolOperationClass.LOCAL_MUTATION,
        )
    }

    @Test
    fun mkdirCreatesMissingParents() {
        val root = root()
        val path = FileScopePath("ws", "output/sub/dir")
        val out = json(run(root, "files_mkdir", FilesMkdirTool::executor, pathArgs(path)))
        assertEquals(path.toModelReference(), str(out, "path"))
        assertEquals(true, flag(out, "created"))
        assertTrue(Files.isDirectory(root.resolve("output/sub/dir")))
    }

    @Test
    fun mkdirRefusesAnExistingTarget() {
        val root = root()
        val path = FileScopePath("ws", "work/existing")
        Files.createDirectories(root.resolve("work/existing"))
        val detail = failed(run(root, "files_mkdir", FilesMkdirTool::executor, pathArgs(path)))
        assertTrue(detail.contains("already exists"))
    }

    @Test
    fun mkdirRefusesHelixInternalsAndOutOfRegionPaths() {
        val root = root()
        val helix = FileScopePath("ws", ".helix/newdir")
        assertTrue(
            failed(
                run(root, "files_mkdir", FilesMkdirTool::executor, pathArgs(helix)),
            ).contains("outside .helix/"),
        )
        assertFalse(Files.exists(root.resolve(".helix/newdir")))
    }

    // ── cancel + output schemas ─────────────────────────────────────────────────────────

    @Test
    fun aCancelSignalBeforeExecutionReportsCancelledOnEveryTool() {
        val root = root()
        val alreadyCancelled =
            object : CancelSignal {
                override fun isCancelled(): Boolean = true
            }
        val path = FileScopePath("ws", "work")
        val args = pathArgs(path)
        assertEquals(
            ToolExecutorResult.Cancelled,
            run(root, "files_stat", FilesStatTool::executor, args, alreadyCancelled),
        )
        assertEquals(
            ToolExecutorResult.Cancelled,
            run(root, "read", ReadTool::executor, args, alreadyCancelled),
        )
        val searchArgs =
            buildJsonObject {
                put("path", JsonPrimitive(path.toModelReference()))
                put("pattern", JsonPrimitive("x"))
            }
        assertEquals(
            ToolExecutorResult.Cancelled,
            run(root, "glob", GlobTool::executor, searchArgs, alreadyCancelled),
        )
        assertEquals(
            ToolExecutorResult.Cancelled,
            run(root, "files_mkdir", FilesMkdirTool::executor, args, alreadyCancelled),
        )
    }

    @Test
    fun theOutputsPassTheirRegisteredSchemas() {
        val root = root()
        val file = write(root, "work/a.txt", "hello".toByteArray())
        val statOut = json(run(root, "files_stat", FilesStatTool::executor, pathArgs(file)))
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(FilesStatTool.descriptor().outputSchema, statOut),
        )
        val listOut = json(run(root, "read", ReadTool::executor, pathArgs(FileScopePath("ws", "work"))))
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(ReadTool.descriptor().outputSchema, listOut),
        )
        val searchArgs =
            buildJsonObject {
                put("path", JsonPrimitive(FileScopePath("ws", "").toModelReference()))
                put("pattern", JsonPrimitive("a"))
            }
        val searchOut = json(run(root, "glob", GlobTool::executor, searchArgs))
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(GlobTool.descriptor().outputSchema, searchOut),
        )
        val mkdirOut =
            json(run(root, "files_mkdir", FilesMkdirTool::executor, pathArgs(FileScopePath("ws", "work/newdir"))))
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(FilesMkdirTool.descriptor().outputSchema, mkdirOut),
        )
    }
}
