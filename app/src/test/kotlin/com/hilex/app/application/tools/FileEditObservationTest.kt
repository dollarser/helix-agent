package com.hilex.app.application.tools

import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.chat.ChatToolMessageEncoder
import com.hilex.core.agent.BufferedModelToolCall
import com.hilex.core.agent.LocalToolCallBatch
import com.hilex.core.agent.SettledCall
import com.hilex.core.model.BoundToolResult
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.Hex
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.Sha256
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.tools.files.EditTool
import com.hilex.tools.files.ReadTool
import com.hilex.tools.files.WriteTool
import com.hilex.tools.framework.CanonicalArgs
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class FileEditObservationTest {
    private val dir = FileScopePath("ws", "folder")
    private val target = "scope:ws:folder/a.txt"
    private val edit = """{"path":"$target","oldText":"target","newText":"changed"}"""
    private val replaceAll = edit.dropLast(1) + ",\"replaceAll\":true}"
    private val overwrite = """{"path":"$target","content":"replacement","overwrite":true}"""
    private val append = """{"path":"$target","content":" appended","append":true}"""
    private val verified = mutableMapOf<Pair<String, String>, String>()

    private fun sha(text: String) = Hex.encode(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))

    private fun observation(
        id: String,
        text: String,
        offset: Int = 0,
        path: String = target,
    ): List<ModelMessage> {
        val output =
            buildJsonObject {
                put("type", "file")
                put("text", text)
                put("path", path)
                put("offset", offset)
                put("eof", true)
                put("encoding", "UTF8")
                val bytes = text.toByteArray().size
                put("sizeBytes", offset + bytes)
                put("consumedBytes", bytes)
                put("nextOffset", offset + bytes)
                put("windowLength", bytes)
            }
        return delivered(id, CanonicalArgs.canonicalize(output), """{"path":"$path"}""")
    }

    private fun delivered(
        id: String,
        payload: String,
        arguments: String = """{"path":"$target"}""",
    ): List<ModelMessage> {
        verified["t" to id] = sha(payload)
        val call = BufferedModelToolCall("wire-$id", "read", arguments)
        val batch = LocalToolCallBatch(listOf(call)) { id }
        val encoder = ChatToolMessageEncoder { _, _ -> error("unexpected failure") }
        val success = ToolDispatchOutcome.Succeeded(BoundToolResult(payload, Sha256(sha(payload)), false, 1))
        val result = encoder.toolResultDraft(SettledCall("wire-$id", "read", success, "t/$id"), readerEnabled = true)
        val step = encoder.assistantToolStepJson(batch)
        val assistant = ChatHistoryBuilder.PersistedRow("t", "ASSISTANT", "TOOL_CALLS", step)
        return ChatHistoryBuilder.toModelMessagesStrict(
            listOf(assistant, ChatHistoryBuilder.PersistedRow("t", result.role.name, result.kind, result.content)),
        )
    }

    private fun bind(
        messages: List<ModelMessage>,
        args: String = replaceAll,
        toolName: String = "edit",
    ) = FileEditObservation.bind(toolName, args, messages) { turn, call -> verified[turn to call] }

    @Test fun scriptProofNeedsTheLatestVerifiedAndAcknowledgedReadInTheSameParent() {
        val reads = ScriptReadObservations()
        val identity = BoundFileIdentity()
        val path = FileScopePath.fromModelReference(target)
        val args = Json.parseToJsonElement(overwrite).jsonObject
        val version = Sha256(sha("original"))
        val payload =
            CanonicalArgs.canonicalize(
                buildJsonObject {
                    put("type", "file")
                    put("path", target)
                    put("sha256", version.hex)
                },
            )
        val output = BoundToolResult(payload, Sha256(sha(payload)), false, 1)
        reads.begin("read", path, identity)
        reads.settled("read", ToolDispatchOutcome.Cancelled) { error("cancelled") }
        reads.settled("read", ToolDispatchOutcome.Succeeded(output.copy(truncated = true))) { error("truncated") }
        reads.settled("read", ToolDispatchOutcome.Succeeded(output)) { sha("wrong envelope") }
        assertEquals(null, reads.receipt("read"))
        reads.settled("read", ToolDispatchOutcome.Succeeded(output)) { sha(payload) }
        val token = requireNotNull(reads.receipt("read"))
        reads.acknowledge("wrong-token")
        assertEquals(null, reads.bind("write", args, identity))
        reads.acknowledge(token)
        assertEquals(version, reads.bind("write", args, identity))
        assertEquals(version, reads.bind("edit", Json.parseToJsonElement(replaceAll).jsonObject, identity))
        assertEquals(
            null,
            reads.bind(
                "write",
                Json.parseToJsonElement(overwrite.replace("scope:ws:", "scope:other:")).jsonObject,
                identity,
            ),
        )
        val other = ScriptReadObservations()
        other.acknowledge(token)
        assertEquals(null, other.bind("write", args, identity))
        reads.begin("failed", path, identity)
        reads.settled("failed", ToolDispatchOutcome.Cancelled) { error("cancelled") }
        reads.acknowledge(token)
        assertEquals(null, reads.bind("write", args, identity))
    }

    @get:org.junit.Rule val temp = org.junit.rules.TemporaryFolder()

    @Test fun singleEditUsesCurrentUniqueTextWhileBulkChangesRequireTheObservedVersion() {
        val folder = temp.newFolder("folder")
        val file = folder.resolve("a.txt").apply { writeText("original target") }
        val store = WorkspaceArtifactStore(ScopeRootResolver { temp.root.toPath() })
        val call =
            ExecutableToolCall(
                "c",
                "read",
                "1",
                buildJsonObject { put("path", target) },
                ExecutionTargetType.LOCAL_ANDROID,
                java.time.Instant
                    .now()
                    .plusSeconds(30),
                NoCancellation,
                "session",
                "t",
            )
        val read = ReadTool.executor(store).execute(call) as ToolExecutorResult.Completed
        assertFalse("sha256" in read.output.jsonObject)
        val messages = delivered("read", CanonicalArgs.canonicalize(read.output))
        assertEquals(null, bind(messages, edit))
        val bulk =
            call.copy(
                toolName = "edit",
                args = Json.parseToJsonElement(replaceAll).jsonObject,
                observedFileVersion = bind(messages),
            )
        val write =
            call.copy(
                toolName = "write",
                args = Json.parseToJsonElement(overwrite).jsonObject,
                observedFileVersion = bind(messages, overwrite, "write"),
            )
        assertEquals(sha("original target"), write.observedFileVersion?.hex)
        file.writeText("concurrent target")
        assertTrue(EditTool.executor(store).execute(bulk) is ToolExecutorResult.Failed)
        assertTrue(WriteTool.executor(store).execute(write) is ToolExecutorResult.Failed)
        assertEquals("concurrent target", file.readText())
        val single = call.copy(toolName = "edit", args = Json.parseToJsonElement(edit).jsonObject)
        assertTrue(EditTool.executor(store).execute(single) is ToolExecutorResult.Completed)
        assertEquals("concurrent changed", file.readText())
        val fresh = observation("fresh", file.readText())
        val rebound = bind(messages + fresh, overwrite, "write")
        val retried = WriteTool.executor(store).execute(write.copy(observedFileVersion = rebound))
        assertTrue(retried is ToolExecutorResult.Completed)
        assertEquals("replacement", file.readText())
        val appended =
            write.copy(
                args = Json.parseToJsonElement(append).jsonObject,
                observedFileVersion = bind(observation("replaced", file.readText()), append, "write"),
            )
        assertTrue(WriteTool.executor(store).execute(appended) is ToolExecutorResult.Completed)
        assertEquals("replacement appended", file.readText())
    }

    @Test fun missingVersionBlocksBulkChangesAndCreateOnlyWriteDoesNotBind() {
        val file = temp.newFolder("folder").resolve("a.txt").apply { writeText("target target") }
        val store = WorkspaceArtifactStore(ScopeRootResolver { temp.root.toPath() })
        for ((name, args) in listOf("edit" to replaceAll, "write" to overwrite, "write" to append)) {
            val bound = bind(emptyList(), args, name)
            assertEquals(null, bound)
            val call =
                ExecutableToolCall(
                    "c",
                    name,
                    "1",
                    Json.parseToJsonElement(args).jsonObject,
                    ExecutionTargetType.LOCAL_ANDROID,
                    java.time.Instant
                        .now()
                        .plusSeconds(30),
                    NoCancellation,
                    "session",
                    "t",
                )
            val executor = if (name == "write") WriteTool.executor(store) else EditTool.executor(store)
            assertTrue(executor.execute(call) is ToolExecutorResult.Failed)
            assertEquals("target target", file.readText())
        }
        val create = """{"path":"$target","content":"new"}"""
        assertEquals(null, bind(observation("existing", "target target"), create, "write"))
    }

    @Test fun publicVersionArgumentsFailSchemaValidationEvenWithVerifiedEvidence() {
        val messages = observation("seen", "different version")
        for ((name, args) in listOf("edit" to replaceAll, "write" to overwrite)) {
            for (value in listOf(JsonPrimitive(sha("explicit")), JsonPrimitive(""), JsonNull)) {
                val supplied = args.dropLast(1) + ",\"expectedSha256\":$value}"
                val bound =
                    FileEditObservation.bind(
                        name,
                        supplied,
                        messages,
                    ) { _, _ -> error("unexpected history lookup") }
                assertEquals(null, bound)
                val descriptor = if (name == "write") WriteTool.descriptor() else EditTool.descriptor()
                val result = ToolSchemaValidator.validate(descriptor.inputSchema, Json.parseToJsonElement(supplied))
                assertTrue(result != ToolSchemaValidation.Valid)
            }
        }
    }

    @Test fun partialReadWithVerifiedFullFileHashGuardsAnEditWithoutCopyingHash() {
        val text = "original target" + "x".repeat(32_769)
        val file = temp.newFolder("folder").resolve("a.txt").apply { writeText(text) }
        val store = WorkspaceArtifactStore(ScopeRootResolver { temp.root.toPath() })
        val args =
            buildJsonObject {
                put("path", target)
                put("maxBytes", 15)
                put("includeSha256", true)
            }
        val call =
            ExecutableToolCall(
                "read",
                "read",
                "1",
                args,
                ExecutionTargetType.LOCAL_ANDROID,
                java.time.Instant
                    .now()
                    .plusSeconds(30),
                NoCancellation,
                "session",
                "t",
            )
        val result = ReadTool.executor(store).execute(call) as ToolExecutorResult.Completed
        assertEquals(JsonPrimitive(false), result.output.jsonObject["eof"])
        val latest = delivered("hashed", CanonicalArgs.canonicalize(result.output), args.toString())
        val bound = bind(observation("old", "former target") + latest)
        assertEquals(sha(text), bound?.hex)
        val bulk =
            call.copy(
                toolName = "edit",
                args = Json.parseToJsonElement(replaceAll).jsonObject,
                observedFileVersion = bound,
            )
        assertTrue(EditTool.executor(store).execute(bulk) is ToolExecutorResult.Completed)
        assertEquals(text.replace("target", "changed"), file.readText())
        val forged = latest.last().copy(text = latest.last().text.replace(sha(text), sha("other")))
        assertEquals(null, bind(listOf(latest.first(), forged)))
    }

    @Test fun latestTargetBatchSupersedesOlderReadsAndIgnoresUnrelatedReads() {
        val a = observation("a", "A target")
        val b = observation("b", "B target")
        val other =
            b
                .first()
                .toolCalls
                .single()
                .copy(argumentsJson = """{"path":"other.txt"}""")
        val unrelated = listOf(b.first().copy(toolCalls = listOf(other)))
        assertEquals(bind(b), bind(a + b + unrelated))
        assertEquals(bind(a), bind(b + a))
        assertEquals(null, bind(a + b.first()))
        assertEquals(null, bind(a + listOf(b.first(), b.last().copy(isToolError = true))))
        assertEquals(bind(b), bind(a + b.first() + b))
    }

    @Test fun requestSelectsObservedVersionNotNewestReadAndRestoresExecutionContract() {
        val a = observation("a", "a target 😀\r\n")
        val b = observation("b", "b target")
        for ((request, text) in listOf(a to "a target 😀\r\n", b to "b target")) {
            val bound = Json.parseToJsonElement(replaceAll).jsonObject
            assertEquals(sha(text), bind(request)?.hex)
            assertEquals(
                ToolSchemaValidation.Valid,
                ToolSchemaValidator.validate(EditTool.descriptor().inputSchema, bound),
            )
        }
        val schema = FileToolArguments.modelSchema(EditTool.descriptor())
        assertFalse(schema.inputSchemaJson.contains("expectedSha256"))
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(EditTool.descriptor().inputSchema, Json.parseToJsonElement(edit)),
        )
    }

    @Test fun ambiguousSameBatchAndIncompleteResultsNeverBindAnotherVersionsHash() {
        val a = observation("a", "A target")
        val b = observation("b", "B target")
        val step = a.first().copy(toolCalls = a.first().toolCalls + b.first().toolCalls)
        for (responses in listOf(listOf(a.last(), b.last()), listOf(b.last(), a.last()), listOf(a.last()))) {
            assertEquals(null, bind(a + step + responses))
            assertEquals(bind(b), bind(listOf(step) + responses + b))
        }
        val same = observation("same", "A target")
        val agreeing = a.first().copy(toolCalls = a.first().toolCalls + same.first().toolCalls)
        assertEquals(bind(a), bind(b + agreeing + same.last() + a.last()))
        val partial = observation("partial", "target", offset = 2)
        assertEquals(null, bind(a + partial))
        assertEquals(null, bind(a + observation("large", "x".repeat(32_769))))
        assertEquals(null, bind(a + listOf(b.first(), b.last().copy(text = "[SUCCEEDED] {\"truncated\":true}"))))
        val explicit = edit.dropLast(1) + ",\"expectedSha256\":\"${sha("A target")}\"}"
        assertEquals(null, bind(a + b, explicit))
    }

    @Test fun directoryAndUntypedReadsSupersedeOlderFileEvidenceWithoutAuthorizingBulkEdits() {
        val old = observation("old", "target")
        for (type in listOf("directory", null)) {
            val payload =
                buildJsonObject {
                    type?.let { put("type", it) }
                    put("path", target)
                    put("sha256", sha("target"))
                }
            val messages = old + delivered("latest", CanonicalArgs.canonicalize(payload))
            assertEquals(null, bind(messages))
            assertEquals(null, bind(messages, overwrite, "write"))
        }
    }

    @Test fun witnessedAliasesShareOnlyTheLatestVerifiedReadWithoutRebindingItsReceipt() {
        val volume = com.hilex.app.files.SharedStorageAccess.SCOPE_ID
        val alias = "scope:$volume:project/folder/a.txt"
        var live = true
        val identity =
            BoundFileIdentity { path ->
                if (path.scopeId == "ws") {
                    check(live)
                    FileScopePath(volume, "project/${path.relativePath}")
                } else {
                    path
                }
            }

        fun observed(
            messages: List<ModelMessage>,
            editPath: String,
        ) = FileEditObservation
            .bind("edit", replaceAll.replace(target, editPath), messages, identity) { turn, call ->
                verified[turn to call]
            }?.hex
        val original = observation("workspace", "one")
        val latest = observation("volume", "two", path = alias)
        assertEquals(sha("one"), observed(original, alias))
        assertEquals(sha("two"), observed(original + latest, target))
        assertEquals(null, observed(original + latest.first(), target))
        val mismatchedCall =
            latest
                .first()
                .toolCalls
                .single()
                .copy(argumentsJson = """{"path":"$target"}""")
        val mismatched = latest.first().copy(toolCalls = listOf(mismatchedCall))
        assertEquals(null, observed(listOf(mismatched, latest.last()), alias))
        live = false
        assertEquals(null, observed(original, alias))
        assertEquals(null, observed(latest, target))
    }

    @Test fun switchingDirectoryUsesOnlyReadsOfTheBoundFile() {
        val otherDirectory = FileScopePath("ws", "other")
        val relativeEdit = replaceAll.replace(target, "a.txt")
        val editHere = FileToolArguments.bindRequest(relativeEdit, dir, "edit")
        val editThere = FileToolArguments.bindRequest(relativeEdit, otherDirectory, "edit")
        val here = observation("here", "first file")
        val there = observation("there", "second file", path = "scope:ws:other/a.txt")
        assertEquals(null, bind(here, editThere))
        assertEquals(sha("first file"), bind(here + there, editHere)?.hex)
        assertEquals(sha("second file"), bind(here + there, editThere)?.hex)
    }

    @Test fun relativeHistoryCannotBeReboundToMatchAnAnchoredReadOrItsReceipt() {
        val payload =
            CanonicalArgs.canonicalize(
                buildJsonObject {
                    put("type", "file")
                    put("path", target)
                    put("sha256", sha("file"))
                },
            )
        val relativeCall = delivered("call", payload, """{"path":"a.txt"}""")
        assertEquals(null, bind(relativeCall))

        val relativeResult = delivered("result", payload.replace(target, "a.txt"))
        verified["t" to "result"] = sha(payload)
        assertEquals(null, bind(relativeResult))
    }

    @Test fun isolatedCrossSessionWrongPathAndModifiedObservationsCannotBind() {
        val a = observation("a", "target")
        assertEquals(null, bind(emptyList()))
        assertEquals(null, bind(a.drop(1)))
        val other = replaceAll.replace("folder/a.txt", "other/a.txt")
        assertEquals(null, bind(a, other))
        assertEquals(
            null,
            bind(listOf(a.first(), a.last().copy(text = a.last().text.replace("target", "forged")))),
        )
        verified.clear()
        assertEquals(null, bind(a))
    }
}
