package com.hilex.tools.files

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.Sha256
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.WorkspaceQuotaPolicy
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
import java.security.MessageDigest
import java.time.Instant

/**
 * HXA-042 (`:tools:files:test`): the `write` tool — atomic UTF-8 publish with an EXPLICIT,
 * fail-closed overwrite policy and a 前置 hash guard. Covers the descriptor contract, a clean
 * write, overwrite refusal without the flag, guarded overwrite, hash-mismatch rejection, region
 * restriction (`.helix/` internals refused), directory-target refusal (no real path in the
 * failure, doc 10), the quota boundary, cancel, and output-schema conformance.
 */
class WriteToolTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun missingParentReturnsActionableFailureWithoutPublishing() {
        val root = root()
        val args =
            buildJsonObject {
                put("path", JsonPrimitive("scope:ws:missing/fetch_dy.py"))
                put("content", JsonPrimitive("print('hello')"))
            }
        val result = WriteTool.executor(store(root)).execute(call(args)) as ToolExecutorResult.Failed
        assertTrue(result.detail.contains("parent directory"))
        assertTrue(result.sideEffectFree)
        assertFalse(result.requiresReview)
        assertFalse(Files.exists(root.resolve("missing/fetch_dy.py")))
    }

    @Test
    fun createRefusesAFileThatAppearsAfterPreflight() {
        val root = root()
        val target = root.resolve("output/race.txt")
        val store =
            WorkspaceArtifactStore(
                ScopeRootResolver { root },
                externalScope = {
                    // Quota admission runs in the real publisher, after the tool accepted the absent target.
                    Files.writeString(target, "concurrent", java.nio.file.StandardOpenOption.CREATE_NEW)
                    false
                },
            )
        val args =
            buildJsonObject {
                put("path", JsonPrimitive("scope:ws:output/race.txt"))
                put("content", JsonPrimitive("proposed"))
            }
        val result = WriteTool.executor(store).execute(call(args)) as ToolExecutorResult.Failed
        assertTrue(result.detail.contains("already exists"))
        assertTrue(result.sideEffectFree)
        assertFalse(result.requiresReview)
        assertEquals("concurrent", Files.readString(target))
    }

    @Test
    fun failureAfterPublicationRequiresReviewAndKeepsThePublishedBytes() {
        val root = root()
        val store = store(root)
        val executor =
            WriteTool.executorWithPublisher(store) { path, bytes, region, expected, _ ->
                store.writeArtifact(path, bytes, region, expected)
                throw java.io.IOException("private fixture path must not escape")
            }
        val args =
            buildJsonObject {
                put("path", JsonPrimitive("scope:ws:output/published.txt"))
                put("content", JsonPrimitive("published before metadata failure"))
            }
        val outcome = executor.execute(call(args)) as ToolExecutorResult.Failed
        assertEquals("published before metadata failure", Files.readString(root.resolve("output/published.txt")))
        assertFalse(outcome.sideEffectFree)
        assertTrue(outcome.requiresReview)
        assertFalse(outcome.detail.contains("not performed"))
        assertFalse(outcome.detail.contains("private fixture"))
    }

    @Test
    fun theExecutorRegistersTheArtifactWithTheCallSessionAndTurn() {
        val root = root()
        val recorded = mutableListOf<Pair<String, WorkspaceArtifactStore.ArtifactRecord>>()
        val sink =
            object : WorkspaceArtifactStore.ArtifactSink {
                override fun register(
                    sessionId: String,
                    record: WorkspaceArtifactStore.ArtifactRecord,
                ) {
                    recorded += sessionId to record
                }
            }
        val args =
            buildJsonObject {
                put("path", JsonPrimitive("scope:ws:output/tracked.txt"))
                put("content", JsonPrimitive("tracked"))
            }
        val r = WriteTool.executor(store(root), sink).execute(call(args, sessionId = "session-9", turnId = "turn-7"))
        assertTrue(r is ToolExecutorResult.Completed)
        assertEquals(1, recorded.size)
        assertEquals("session-9", recorded[0].first)
        assertEquals("turn-7", recorded[0].second.turnId)
        assertEquals("output/tracked.txt", recorded[0].second.relativePath)
    }

    @Test
    fun aCallWithoutSessionContextPublishesButRegistersNothing() {
        val root = root()
        val recorded = mutableListOf<Pair<String, WorkspaceArtifactStore.ArtifactRecord>>()
        val sink =
            object : WorkspaceArtifactStore.ArtifactSink {
                override fun register(
                    sessionId: String,
                    record: WorkspaceArtifactStore.ArtifactRecord,
                ) {
                    recorded += sessionId to record
                }
            }
        val args =
            buildJsonObject {
                put("path", JsonPrimitive("scope:ws:work/untracked.txt"))
                put("content", JsonPrimitive("untracked"))
            }
        val r = WriteTool.executor(store(root), sink).execute(call(args))
        assertTrue(r is ToolExecutorResult.Completed)
        assertTrue("the file is the source of truth; registration is optional", recorded.isEmpty())
        assertEquals("untracked", Files.readString(root.resolve("work/untracked.txt")))
    }

    private fun sha(b: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test
    fun appendIsExactAndAReplayWithTheSameObservationCannotDuplicateContent() {
        val root = root()
        val target = root.resolve("out.txt")
        Files.writeString(target, "α".repeat(180_000))
        val before = Files.readAllBytes(target)
        val guarded = Sha256(sha(before))
        val args =
            buildJsonObject {
                put("path", JsonPrimitive("scope:ws:out.txt"))
                put("content", JsonPrimitive("末\n"))
                put("append", JsonPrimitive(true))
            }
        val executor = WriteTool.executor(store(root))
        val request = call(args).copy(observedFileVersion = guarded)
        assertTrue(executor.execute(call(args)) is ToolExecutorResult.Failed)
        val receipt = json(executor.execute(request))
        val expected = before + "末\n".toByteArray()
        assertEquals(sha(expected), receipt.getValue("sha256").jsonPrimitive.content)
        assertTrue(executor.execute(request) is ToolExecutorResult.Failed)
        assertTrue(Files.readAllBytes(target).contentEquals(expected))
        Files.delete(target)
        assertTrue(executor.execute(request) is ToolExecutorResult.Failed)
        assertFalse(Files.exists(target))
    }

    @Test
    fun appendPreservesConcurrentChangeAndCancellationBeforePublish() {
        val root = root()
        val target = root.resolve("out.txt")
        Files.writeString(target, "a")
        val store = store(root)
        val args =
            buildJsonObject {
                put("path", JsonPrimitive("scope:ws:out.txt"))
                put("content", JsonPrimitive("b"))
                put("append", JsonPrimitive(true))
            }
        val request = call(args).copy(observedFileVersion = Sha256(sha("a".toByteArray())))
        var checks = 0
        val cancelled =
            object : CancelSignal {
                override fun isCancelled(): Boolean = ++checks > 1
            }
        assertEquals(ToolExecutorResult.Cancelled, WriteTool.executor(store).execute(request.copy(cancel = cancelled)))
        assertEquals("a", Files.readString(target))
        val racing =
            WriteTool.executorWithPublisher(store) { path, bytes, region, expected, _ ->
                Files.writeString(target, "newer")
                store.writeArtifact(path, bytes, region, expected)
            }
        assertTrue(racing.execute(request) is ToolExecutorResult.Failed)
        assertEquals("newer", Files.readString(target))
    }

    @Test fun explicitEmptyHashIsInvalidEvenForCreation() {
        val root = root()
        assertTrue(write(root, "scope:ws:new.txt", "v1", publicHash = "") is ToolExecutorResult.Failed)
        assertFalse(Files.exists(root.resolve("new.txt")))
    }

    @Test fun suppliedHashCannotCreateAMissingFile() {
        val root = root()
        val result = write(root, "scope:ws:new.txt", "x", overwrite = true, observedHash = "f".repeat(64))
        assertTrue(failed(result).contains("hash mismatch"))
        assertFalse(Files.exists(root.resolve("new.txt")))
    }

    @Test fun writesOrdinaryFileAtWorkspaceRoot() {
        val root = root()
        assertTrue(write(root, "scope:ws:cnn.py", "print(1)") is ToolExecutorResult.Completed)
        assertEquals("print(1)", String(Files.readAllBytes(root.resolve("cnn.py"))))
        assertTrue(write(root, "scope:ws:.helix/private", "no") is ToolExecutorResult.Failed)
    }

    private fun root(): Path {
        val p = tmp.newFolder("ws").toPath()
        WorkspaceArtifactStore(ScopeRootResolver { _ -> p }).ensureLayout("ws")
        return p
    }

    private fun store(root: Path): WorkspaceArtifactStore = WorkspaceArtifactStore(ScopeRootResolver { _ -> root })

    private val noCancel =
        object : CancelSignal {
            override fun isCancelled(): Boolean = false
        }

    private fun call(
        args: JsonObject,
        cancel: CancelSignal = noCancel,
        sessionId: String? = null,
        turnId: String? = null,
    ): ExecutableToolCall =
        ExecutableToolCall(
            toolCallId = "call-1",
            toolName = "write",
            toolVersion = "1",
            args = args,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            deadline = Instant.now().plusSeconds(30),
            cancel = cancel,
            sessionId = sessionId,
            turnId = turnId,
        )

    private fun write(
        root: Path,
        ref: String,
        content: String,
        overwrite: Boolean? = null,
        observedHash: String? = null,
        publicHash: String? = null,
    ): ToolExecutorResult {
        val args =
            buildJsonObject {
                put("path", JsonPrimitive(ref))
                put("content", JsonPrimitive(content))
                overwrite?.let { put("overwrite", JsonPrimitive(it)) }
                publicHash?.let { put("expectedSha256", JsonPrimitive(it)) }
            }
        val version =
            observedHash?.let {
                Sha256(it)
            }
        return WriteTool.executor(store(root)).execute(call(args).copy(observedFileVersion = version))
    }

    private fun json(result: ToolExecutorResult): JsonObject =
        (result as? ToolExecutorResult.Completed ?: error("expected Completed, got $result")).output.jsonObject

    private fun failed(result: ToolExecutorResult): String =
        (result as? ToolExecutorResult.Failed ?: error("expected Failed, got $result")).detail

    // ── descriptor contract ─────────────────────────────────────────────────────────────

    @Test
    fun descriptorIsAValidRegisterableBuiltIn() {
        val d = WriteTool.descriptor()
        assertEquals("write", d.name.value)
        assertEquals(1, d.version.value)
        assertEquals(ToolOperationClass.LOCAL_MUTATION, d.operationClass)
        assertEquals(Idempotency.NON_IDEMPOTENT, d.idempotency)
        assertTrue(d.origin is ToolOrigin.BuiltInOrigin)
        assertTrue(ToolSchema.check(d.inputSchema).isEmpty())
        assertTrue(ToolSchema.check(d.outputSchema).isEmpty())
    }

    // ── clean write + explicit overwrite ────────────────────────────────────────────────

    @Test
    fun writesNewFileAtomicallyAndReportsItsHash() {
        val root = root()
        val completed = write(root, "scope:ws:work/a.txt", "hello") as ToolExecutorResult.Completed
        val out = json(completed)
        assertEquals(out - setOf("usageBytesAfter", "encoding", "mimeType"), completed.modelContent.jsonObject)
        assertEquals("scope:ws:work/a.txt", out.getValue("path").jsonPrimitive.content)
        assertEquals(
            5L,
            out
                .getValue("sizeBytes")
                .jsonPrimitive.content
                .toLong(),
        )
        assertEquals(sha("hello".toByteArray()), out.getValue("sha256").jsonPrimitive.content)
        assertFalse(out.containsKey("previousSha256"))
        assertEquals("UTF8", out.getValue("encoding").jsonPrimitive.content)
        assertEquals(
            false,
            out
                .getValue("overwritten")
                .jsonPrimitive.content
                .toBoolean(),
        )
        assertEquals("hello", String(Files.readAllBytes(root.resolve("work/a.txt"))))
    }

    @Test
    fun anExistingFileIsNotOverwrittenWithoutTheFlag() {
        val root = root()
        write(root, "scope:ws:work/a.txt", "first")
        val r = write(root, "scope:ws:work/a.txt", "second")
        assertTrue(failed(r).contains("already exists"))
        assertEquals("the file is unchanged", "first", String(Files.readAllBytes(root.resolve("work/a.txt"))))
    }

    @Test
    fun overwriteTrueRequiresAFullFileHash() {
        val root = root()
        write(root, "scope:ws:work/a.txt", "first")
        for (expected in listOf(null, "", "  ")) {
            val result = write(root, "scope:ws:work/a.txt", "second", overwrite = true, publicHash = expected)
            assertTrue(failed(result).contains(if (expected == null) "includeSha256" else "invalid"))
            assertEquals("first", Files.readString(root.resolve("work/a.txt")))
        }
    }

    @Test
    fun aGuardedOverwriteSucceedsWhenTheExpectedHashMatches() {
        val root = root()
        write(root, "scope:ws:work/a.txt", "v1")
        val out =
            json(
                write(root, "scope:ws:work/a.txt", "v2", overwrite = true, observedHash = sha("v1".toByteArray())),
            )
        assertEquals(sha("v2".toByteArray()), out.getValue("sha256").jsonPrimitive.content)
        assertEquals(sha("v1".toByteArray()), out.getValue("previousSha256").jsonPrimitive.content)
    }

    @Test
    fun aGuardedOverwriteFailsClosedOnHashMismatchAndLeavesTheFile() {
        val root = root()
        write(root, "scope:ws:work/a.txt", "v1")
        val r =
            write(root, "scope:ws:work/a.txt", "v2", overwrite = true, observedHash = "0".repeat(64))
        assertTrue(failed(r).contains("hash mismatch"))
        assertTrue(failed(r).contains("observedSha256=${sha("v1".toByteArray())}"))
        assertEquals("the file is intact", "v1", String(Files.readAllBytes(root.resolve("work/a.txt"))))
    }

    // ── region / containment boundary ───────────────────────────────────────────────────

    @Test
    fun writingIntoHelixInternalsIsRefused() {
        val root = root()
        val r = write(root, "scope:ws:.helix/trash/x", "x")
        assertTrue(failed(r).contains("outside .helix/"))
    }

    @Test
    fun writingToTheScopeRootIsRefused() {
        val root = root()
        val r = write(root, "scope:ws:.", "x")
        assertTrue(failed(r).contains("outside .helix/"))
    }

    @Test
    fun aDirectoryTargetIsRefusedWithAStableMessageAndNoRealPathLeak() {
        val root = root()
        Files.createDirectories(root.resolve("work/sub"))
        val detail = failed(write(root, "scope:ws:work/sub", "x"))
        assertTrue(detail.contains("directory"))
        // doc 10: the sanitized message must not carry the real scope-root path.
        assertFalse(detail.contains(root.toString()))
        // overwrite=true does not turn a directory into a writable target.
        assertTrue(failed(write(root, "scope:ws:work/sub", "x", overwrite = true)).contains("directory"))
        assertTrue("the directory must remain untouched", Files.isDirectory(root.resolve("work/sub")))
    }

    // ── quota boundary ──────────────────────────────────────────────────────────────────

    @Test
    fun aQuotaExceedingWriteFailsClosedAndWritesNothing() {
        val root = tmp.newFolder("q").toPath()
        val tiny = WorkspaceArtifactStore(ScopeRootResolver { _ -> root }, WorkspaceQuotaPolicy(16L))
        tiny.ensureLayout("ws")
        val args =
            buildJsonObject {
                put("path", JsonPrimitive("scope:ws:work/big.bin"))
                put("content", JsonPrimitive("x".repeat(32)))
            }
        val r = WriteTool.executor(tiny).execute(call(args))
        assertTrue(failed(r).contains("quota"))
        assertFalse(Files.exists(root.resolve("work/big.bin")))
    }

    // ── invalid args + cancel ───────────────────────────────────────────────────────────

    @Test
    fun anInvalidModelReferenceFailsClosed() {
        val root = root()
        val args =
            buildJsonObject {
                put("path", JsonPrimitive("/abs"))
                put("content", JsonPrimitive("x"))
            }
        val r = WriteTool.executor(store(root)).execute(call(args))
        assertTrue(failed(r).contains("invalid"))
    }

    @Test
    fun aMalformedExpectedSha256FailsClosed() {
        val root = root()
        val r = write(root, "scope:ws:work/a.txt", "x", overwrite = true, publicHash = "zz")
        assertTrue(failed(r).contains("invalid"))
    }

    @Test
    fun aCancelSignalBeforeExecutionReportsCancelled() {
        val root = root()
        val args =
            buildJsonObject {
                put("path", JsonPrimitive("scope:ws:work/a.txt"))
                put("content", JsonPrimitive("x"))
            }
        val cancelled =
            object : CancelSignal {
                override fun isCancelled(): Boolean = true
            }
        assertEquals(ToolExecutorResult.Cancelled, WriteTool.executor(store(root)).execute(call(args, cancelled)))
    }

    @Test
    fun theOutputPassesTheRegisteredOutputSchema() {
        val root = root()
        val out = json(write(root, "scope:ws:work/a.txt", "ok"))
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(WriteTool.descriptor().outputSchema, out))
    }
}
