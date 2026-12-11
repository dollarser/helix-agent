package com.hilex.tools.files

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.WorkspaceFileBackend
import com.hilex.core.workspace.WorkspaceFileInfo
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.time.Instant

class WorkspaceSearchTest {
    @get:Rule val tmp = TemporaryFolder()
    private val root by lazy { tmp.newFolder().toPath() }
    private val store by lazy {
        WorkspaceArtifactStore(
            ScopeRootResolver {
                if (it ==
                    "ws"
                ) {
                    root
                } else {
                    throw com.hilex.core.workspace
                        .ScopeNotAvailable(it)
                }
            },
        )
    }
    private val active =
        object : CancelSignal {
            override fun isCancelled() = false
        }

    private fun write(
        path: String,
        text: String,
    ) {
        Files.createDirectories(root.resolve(path).parent)
        Files.write(root.resolve(path), text.toByteArray())
    }

    private fun args(vararg values: Pair<String, Any>): JsonObject =
        buildJsonObject {
            put("path", JsonPrimitive("scope:ws:."))
            values.forEach { (key, value) ->
                put(
                    key,
                    when (value) {
                        is Int -> JsonPrimitive(value)
                        is Boolean -> JsonPrimitive(value)
                        is List<*> -> JsonArray(value.map { JsonPrimitive(it.toString()) })
                        else -> JsonPrimitive(value.toString())
                    },
                )
            }
        }

    private fun execute(
        content: Boolean,
        args: JsonObject,
        cancel: CancelSignal = active,
        deadline: Instant = Instant.now().plusSeconds(30),
        source: WorkspaceArtifactStore = store,
    ): ToolExecutorResult =
        SearchToolContract.executor(source, content).execute(
            ExecutableToolCall(
                "call",
                if (content) "grep" else "glob",
                "1",
                args,
                ExecutionTargetType.LOCAL_ANDROID,
                deadline,
                cancel,
            ),
        )

    @Test fun integralDecimalPaginationMatchesSchemaAcceptedValues() {
        repeat(4) { write("record$it.txt", "needle") }
        val input =
            kotlinx.serialization.json.Json
                .parseToJsonElement(
                    """{"path":"scope:ws:.","offset":1e0,"maxResults":2.0}""",
                ).jsonObject
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(GlobTool.descriptor().inputSchema, input))
        val output = (execute(false, input) as ToolExecutorResult.Completed).output.jsonObject
        assertEquals("1", output.getValue("offset").jsonPrimitive.content)
        assertEquals(
            listOf("2", "3"),
            output.getValue("matches").jsonArray.map {
                it.jsonObject
                    .getValue("number")
                    .jsonPrimitive.content
            },
        )
        assertEquals("3", output.getValue("nextOffset").jsonPrimitive.content)
    }

    @Test fun oversizedSearchWindowsReturnCappedMatchesForBothTools() {
        repeat(101) { write("record$it.txt", "needle") }
        for (content in listOf(false, true)) {
            val base = if (content) args("query" to "needle") else args()
            val size = Json.parseToJsonElement("1e50")
            val input = JsonObject(base + ("maxResults" to size))
            val schema = SearchToolContract.descriptor(content).inputSchema
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schema, input))
            val page = (execute(content, input) as ToolExecutorResult.Completed).output.jsonObject
            assertEquals(100, page.getValue("matches").jsonArray.size)
            assertEquals(JsonPrimitive(true), page["truncated"])
            val next = JsonObject(input + ("offset" to page.getValue("nextOffset")))
            val last = (execute(content, next) as ToolExecutorResult.Completed).output.jsonObject
            assertEquals(
                JsonPrimitive(101),
                last
                    .getValue("matches")
                    .jsonArray
                    .single()
                    .jsonObject["number"],
            )
            assertEquals(JsonPrimitive(true), last["complete"])
            for (token in listOf("0", "-1", "1.2", "null", "\"2\"", "1e10001")) {
                val invalid = JsonObject(base + ("maxResults" to Json.parseToJsonElement(token)))
                assertTrue(ToolSchemaValidator.validate(schema, invalid) is ToolSchemaValidation.Invalid)
                assertTrue(execute(content, invalid) is ToolExecutorResult.Failed)
            }
        }
    }

    @Test fun omittedPathPatternUsesAllFilesAndValidatesForBothTools() {
        write("nested/record.txt", "unique needle")
        for (content in listOf(false, true)) {
            val input = if (content) args("query" to "needle") else args()
            assertEquals(
                ToolSchemaValidation.Valid,
                ToolSchemaValidator.validate(SearchToolContract.descriptor(content).inputSchema, input),
            )
            val output = (execute(content, input) as ToolExecutorResult.Completed).output.jsonObject
            assertEquals(
                "nested/record.txt",
                output
                    .getValue("matches")
                    .jsonArray
                    .single()
                    .jsonObject
                    .getValue("path")
                    .jsonPrimitive.content,
            )
        }
    }

    @Test fun invalidEmptyOrMultilineContentQueriesFailSchemaValidation() {
        for (query in listOf("", "first\nsecond", "first\rsecond", "last\n", "last\r")) {
            assertTrue(
                ToolSchemaValidator.validate(
                    GrepTool.descriptor().inputSchema,
                    args("query" to query),
                ) is ToolSchemaValidation.Invalid,
            )
        }
    }

    private fun result(
        content: Boolean,
        vararg values: Pair<String, Any>,
    ): JsonObject = (execute(content, args(*values)) as ToolExecutorResult.Completed).output.jsonObject

    @Test fun globFindsNestedUnicodeFilesAndAnchoredReadBack() {
        write("报告.md", "root")
        write("nested/报告.md", "nested")
        write("nested/unrelated.txt", "other")
        val out = result(false, "pattern" to "**/*.md")
        val paths =
            out.getValue("matches").jsonArray.map {
                it.jsonObject
                    .getValue("path")
                    .jsonPrimitive.content
            }
        val base = FileScopePath.fromModelReference(out.getValue("path").jsonPrimitive.content)
        assertEquals(FileScopePath("ws", ""), base)
        assertEquals(setOf("报告.md", "nested/报告.md"), paths.toSet())
        assertEquals(
            setOf("root", "nested"),
            paths
                .map {
                    store.readAll(FileScopePath(base.scopeId, it)).toString(Charsets.UTF_8)
                }.toSet(),
        )
        assertEquals("true", out.getValue("complete").jsonPrimitive.content)
    }

    @Test fun bothSearchToolsKeepTheExplicitSearchDirectoryWithRelativeMatches() {
        write("old/sub/report.txt", "needle")
        write("other/sub/report.txt", "decoy")
        for (content in listOf(false, true)) {
            val out =
                if (content) {
                    result(true, "path" to "scope:ws:old", "query" to "needle")
                } else {
                    result(false, "path" to "scope:ws:old")
                }
            assertEquals("scope:ws:old", out.getValue("path").jsonPrimitive.content)
            val match =
                out
                    .getValue("matches")
                    .jsonArray
                    .single()
                    .jsonObject
            assertEquals("sub/report.txt", match.getValue("path").jsonPrimitive.content)
        }
    }

    @Test fun globIsSegmentAwareAndBoundedWithoutRegexBacktracking() {
        assertTrue(PathGlob.matches("**/*.md", "a.md", false))
        assertTrue(PathGlob.matches("**/*.md", "a/b.md", false))
        assertFalse(PathGlob.matches("*.md", "a/b.md", false))
        assertTrue(PathGlob.matches("**/*REPORT?*", "deep/report1.txt", true))
        assertFalse(PathGlob.matches("**/(a+)+", "aaaa", false))
        assertFalse(PathGlob.matches("*a".repeat(120) + "b", "a".repeat(400), false))
    }

    @Test fun globSkipsUnaddressableNamesAndMatchesCaseInsensitively() {
        write("work/photo\u0001.txt", "invalid path")
        write("work/sub/Photo.TXT", "valid path")
        val out = result(false, "path" to "scope:ws:work", "pattern" to "**/*photo*", "ignoreCase" to true)
        assertEquals(
            JsonPrimitive("sub/Photo.TXT"),
            out
                .getValue("matches")
                .jsonArray
                .single()
                .jsonObject["path"],
        )
        assertEquals(JsonPrimitive(1), out["unreadableEntries"])
        assertEquals(JsonPrimitive(false), out["truncated"])
        assertTrue(execute(false, args("pattern" to "")) is ToolExecutorResult.Failed)
    }

    @Test fun globReportsTruncationAtTheEntryBudget() {
        val entries = List(20_001) { "file$it" }
        val source = documentListingStore(entries) {}
        val result = execute(false, args("exclude" to listOf("*")), source = source) as ToolExecutorResult.Completed
        val out = result.output.jsonObject
        assertEquals(JsonPrimitive(20_000), out["scannedEntries"])
        assertEquals(JsonPrimitive(true), out["truncated"])
        assertTrue(out.getValue("matches").jsonArray.isEmpty())
    }

    @Test fun grepHashesOnlyEmittedFilesAndReusesTheirVersionAcrossLines() {
        write("a", "absent")
        write("b", "hit before offset")
        write("c", "hit one\nhit two")
        write("d", "hit beyond page")
        val input = args("query" to "hit", "offset" to 1, "maxResults" to 2)
        val call =
            ExecutableToolCall(
                "call",
                "grep",
                "1",
                input,
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(30),
                active,
            )
        val hashed = mutableListOf<String>()
        val output =
            WorkspaceSearch(store, call, true) { bytes ->
                hashed += bytes.decodeToString()
                "version"
            }.run()
        assertEquals(listOf("hit one\nhit two"), hashed)
        assertEquals(
            listOf(JsonPrimitive("version"), JsonPrimitive("version")),
            output.getValue("matches").jsonArray.map { it.jsonObject["sha256"] },
        )
        assertEquals(JsonPrimitive(3), output["nextOffset"])
    }

    @Test fun exclusionsPruneDirectoriesAndHiddenFilesAreExplicitlyIncluded() {
        write("skip/hidden.txt", "needle")
        write(".hidden.txt", "needle")
        val out = result(false, "pattern" to "**/*", "exclude" to listOf("skip"))
        assertEquals(
            ".hidden.txt",
            out
                .getValue("matches")
                .jsonArray
                .single()
                .jsonObject
                .getValue("path")
                .jsonPrimitive.content,
        )
    }

    @Test fun grepReturnsLiteralUnicodeLinesAndHashOfTheSameRead() {
        write("nested/a.md", "zero\n你好 [a.*]\nTAIL")
        val out = result(true, "query" to "[a.*]")
        val match =
            out
                .getValue("matches")
                .jsonArray
                .single()
                .jsonObject
        assertEquals("2", match.getValue("line").jsonPrimitive.content)
        assertEquals("你好 [a.*]", match.getValue("text").jsonPrimitive.content)
        val read =
            store.readWindow(
                FileScopePath("ws", match.getValue("path").jsonPrimitive.content),
                0,
                1024,
                true,
            )
        assertEquals(read.sha256, match.getValue("sha256").jsonPrimitive.content)
    }

    @Test fun grepCaseAndPatternCanNarrowSearch() {
        write("one.md", "NEEDLE")
        write("two.txt", "needle")
        assertEquals(
            1,
            result(
                true,
                "query" to "needle",
                "ignoreCase" to true,
                "pattern" to "**/*.md",
            ).getValue("matches").jsonArray.size,
        )
        assertTrue(result(true, "query" to "needle", "pattern" to "**/*.md").getValue("matches").jsonArray.isEmpty())
    }

    @Test fun pagesRescanAndKeepDistinctLineLocations() {
        write("one.txt", "skip\nhit\nhit\nhit")
        val first = result(true, "query" to "hit", "maxResults" to 2)
        assertEquals("2", first.getValue("nextOffset").jsonPrimitive.content)
        assertEquals("true", first.getValue("truncated").jsonPrimitive.content)
        val last = result(true, "query" to "hit", "maxResults" to 2, "offset" to 2)
        assertEquals(
            "3",
            last
                .getValue("matches")
                .jsonArray
                .single()
                .jsonObject
                .getValue("number")
                .jsonPrimitive.content,
        )
        assertEquals(
            "4",
            last
                .getValue("matches")
                .jsonArray
                .single()
                .jsonObject
                .getValue("line")
                .jsonPrimitive.content,
        )
        assertEquals("true", last.getValue("complete").jsonPrimitive.content)
    }

    @Test fun grepContinuationStopsAtTheLargestAcceptedOffset() {
        write("dense.txt", "hit\n".repeat(20_003))
        val first = result(true, "query" to "hit", "offset" to 19_999, "maxResults" to 1)
        val next =
            first
                .getValue("nextOffset")
                .jsonPrimitive.content
                .toInt()
        assertEquals(20_000, next)
        val input = args("query" to "hit", "offset" to next, "maxResults" to 2)
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(GrepTool.descriptor().inputSchema, input))
        val final = (execute(true, input) as ToolExecutorResult.Completed).output.jsonObject
        assertEquals(2, final.getValue("matches").jsonArray.size)
        assertEquals("true", final.getValue("truncated").jsonPrimitive.content)
        assertEquals("false", final.getValue("complete").jsonPrimitive.content)
        assertFalse(final.containsKey("nextOffset"))
    }

    @Test fun binaryAndOversizeDoNotBecomeFalseCompleteAbsence() {
        write("binary", "\u0000needle")
        write("large", "x".repeat(262145))
        val out = result(true, "query" to "not-present")
        assertEquals("2", out.getValue("skippedContentFiles").jsonPrimitive.content)
        assertEquals("false", out.getValue("complete").jsonPrimitive.content)
    }

    @Test fun cancelledAndExpiredCallsDoNotPretendCompleted() {
        write("one", "hello")
        assertEquals(
            ToolExecutorResult.Cancelled,
            execute(
                false,
                args("pattern" to "**/*"),
                object : CancelSignal {
                    override fun isCancelled() = true
                },
            ),
        )
        assertEquals(ToolExecutorResult.TimedOut, execute(false, args("pattern" to "**/*"), deadline = Instant.EPOCH))
        var checkpoints = 0
        assertEquals(
            ToolExecutorResult.Cancelled,
            execute(
                true,
                args("query" to "hello"),
                object : CancelSignal {
                    override fun isCancelled() = ++checkpoints > 3
                },
            ),
        )
    }

    @Test fun scopeRevocationAndTraversalFailClosed() {
        assertTrue(execute(false, args("path" to "scope:other:.", "pattern" to "**/*")) is ToolExecutorResult.Failed)
        assertTrue(
            execute(false, args("path" to "scope:ws:../private", "pattern" to "**/*")) is ToolExecutorResult.Failed,
        )
        assertTrue(execute(false, args("pattern" to "../*")) is ToolExecutorResult.Failed)
    }

    @Test fun symlinksAreNotFollowed() {
        val outside = tmp.newFolder().toPath()
        Files.write(outside.resolve("secret"), "needle".toByteArray())
        Files.createSymbolicLink(root.resolve("link"), outside)
        val out = result(true, "query" to "needle")
        assertTrue(out.getValue("matches").jsonArray.isEmpty())
        assertEquals("false", out.getValue("complete").jsonPrimitive.content)
    }

    @Test fun modifiedFileHasDifferentIdentityAndOldLocationIsNotAWriteToken() {
        write("a", "needle")
        val first =
            result(true, "query" to "needle")
                .getValue("matches")
                .jsonArray
                .single()
                .jsonObject
        write("a", "other\nneedle")
        val second =
            result(true, "query" to "needle")
                .getValue("matches")
                .jsonArray
                .single()
                .jsonObject
        assertNotEquals(first["sha256"], second["sha256"])
        assertEquals(first["path"], second["path"])
    }

    @Test fun cancellationDuringFinalEmptyProviderListingDoesNotReportComplete() {
        val cancelled =
            java.util.concurrent.atomic
                .AtomicBoolean(false)
        val source = documentListingStore { cancelled.set(true) }
        val signal =
            object : CancelSignal {
                override fun isCancelled() = cancelled.get()
            }
        assertEquals(
            ToolExecutorResult.Cancelled,
            execute(false, args("pattern" to "**/*"), cancel = signal, source = source),
        )
    }

    @Test fun deadlineDuringFinalEmptyProviderListingDoesNotReportComplete() {
        val deadline = Instant.now().plusMillis(100)
        val source =
            documentListingStore {
                while (!Instant.now().isAfter(deadline)) Thread.sleep(5)
            }
        assertEquals(
            ToolExecutorResult.TimedOut,
            execute(false, args("pattern" to "**/*"), deadline = deadline, source = source),
        )
    }

    private fun documentListingStore(
        entries: List<String> = emptyList(),
        onList: () -> Unit,
    ): WorkspaceArtifactStore {
        val backend =
            object : WorkspaceFileBackend {
                override fun stat(path: String) = WorkspaceFileInfo(true, 0)

                override fun children(path: String): List<String> {
                    onList()
                    return entries
                }

                override fun read(path: String) = error("read-only empty fixture")

                override fun validateMutation(path: String) = error("read-only fixture")

                override fun create(
                    path: String,
                    directory: Boolean,
                ) = error("read-only fixture")

                override fun write(path: String) = error("read-only fixture")

                override fun rename(
                    path: String,
                    destination: String,
                ) = error("read-only fixture")

                override fun delete(path: String) = error("read-only fixture")
            }
        return WorkspaceArtifactStore(
            ScopeRootResolver { error("No native fallback") },
            documentBackend = { backend },
        )
    }

    @Test fun documentBackendUsesSameSearchAndReadIdentity() {
        val backend =
            object : WorkspaceFileBackend {
                override fun stat(path: String) =
                    when (path) {
                        "" -> WorkspaceFileInfo(true, 0)
                        "note.md" -> WorkspaceFileInfo(false, 6)
                        else -> null
                    }

                override fun children(path: String) = listOf("note.md")

                override fun read(path: String) = ByteArrayInputStream("needle".toByteArray())

                override fun validateMutation(path: String) = error("read-only fixture")

                override fun create(
                    path: String,
                    directory: Boolean,
                ) = error("read-only fixture")

                override fun write(path: String): java.io.OutputStream = error("read-only fixture")

                override fun rename(
                    path: String,
                    destination: String,
                ) = error("read-only fixture")

                override fun delete(path: String) = error("read-only fixture")
            }
        val document =
            WorkspaceArtifactStore(
                ScopeRootResolver {
                    throw com.hilex.core.workspace
                        .ScopeNotAvailable(it)
                },
                documentBackend = { backend },
            )
        val out =
            (
                execute(
                    true,
                    args("query" to "needle"),
                    source = document,
                ) as ToolExecutorResult.Completed
            ).output.jsonObject
        val hit =
            out
                .getValue("matches")
                .jsonArray
                .single()
                .jsonObject
        assertEquals("note.md", hit.getValue("path").jsonPrimitive.content)
        assertEquals(
            64,
            hit
                .getValue("sha256")
                .jsonPrimitive.content.length,
        )
    }

    @Test fun schemasRejectRegexAndOutputsConform() {
        val invalid =
            ToolSchemaValidator.validate(
                GrepTool.descriptor().inputSchema,
                args(
                    "query" to "x",
                    "regex" to true,
                ),
            )
        assertNotEquals(ToolSchemaValidation.Valid, invalid)
        write("a", "needle")
        val out = result(true, "query" to "needle")
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(GrepTool.descriptor().outputSchema, out))
    }
}
