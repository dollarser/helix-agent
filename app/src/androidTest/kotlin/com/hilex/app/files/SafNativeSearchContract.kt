package com.hilex.app.files

import com.hilex.app.application.tools.FileToolArguments
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.tools.files.GlobTool
import com.hilex.tools.files.GrepTool
import com.hilex.tools.files.ReadTool
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import java.time.Instant

/** Same production glob/grep on the real user-selected system DocumentsProvider, never NIO. */
internal class SafNativeSearchContract(
    private val saf: SafManualFileBackend,
    private val scope: String,
    owned: String,
) {
    private val readBase = FileScopePath(scope, "$owned/read-pages")
    private val names = "$owned/search"
    private val base = "$owned/native"
    private val store =
        WorkspaceArtifactStore(
            ScopeRootResolver { error("System SAF search must not fall back to native paths") },
            documentBackend = { requested ->
                require(requested == scope)
                saf
            },
        )

    fun verifyReadPages() {
        val dir = readBase.relativePath
        saf.create(dir, true)
        put("$dir/a.txt", "from the document provider")
        saf.create("$dir/b", true)
        for ((offset, expected) in listOf("a.txt", "b").withIndex()) {
            val args =
                buildJsonObject {
                    put("path", JsonPrimitive("."))
                    put("offset", JsonPrimitive(offset))
                    put("maxEntries", JsonPrimitive(1))
                }
            val page = (read(args) as ToolExecutorResult.Completed).output.jsonObject
            assertEquals(JsonPrimitive("directory"), page["type"])
            assertEquals(JsonPrimitive(readBase.toModelReference()), page["path"])
            assertEquals(JsonPrimitive(offset), page["offset"])
            assertEquals(JsonPrimitive(offset + 1), page["nextOffset"])
            assertEquals(JsonPrimitive(offset == 1), page["eof"])
            assertEquals(listOf(JsonPrimitive(expected)), page.getValue("entries").jsonArray.toList())
        }
        val child = read(buildJsonObject { put("path", JsonPrimitive("a.txt")) }) as ToolExecutorResult.Completed
        assertEquals(JsonPrimitive("file"), child.output.jsonObject["type"])
        assertEquals(JsonPrimitive("from the document provider"), child.output.jsonObject["text"])
    }

    fun verifyReadRevoked() {
        assertTrue(read(buildJsonObject { put("path", JsonPrimitive(".")) }) is ToolExecutorResult.Failed)
    }

    private fun read(args: JsonObject) =
        ReadTool.executor(store).execute(
            ExecutableToolCall(
                "saf-read",
                "read",
                "1",
                FileToolArguments.normalize(args, readBase, "read"),
                ExecutionTargetType.LOCAL_ANDROID,
                Instant.now().plusSeconds(30),
                NoCancellation,
            ),
        )

    fun verifyNameSearch() {
        saf.create(names, true)
        saf.create("$names/nested", true)
        put("$names/Match-root.txt", "root")
        put("$names/nested/match-child.txt", "child")
        for (parent in listOf(names, "$names/nested")) {
            saf.create("$parent/.helix", true)
            put("$parent/.helix/match-hidden.txt", "metadata")
        }

        fun page(
            directory: String,
            limit: Int,
        ) = output(
            false,
            "pattern" to "**/*MATCH*",
            "ignoreCase" to true,
            "exclude" to listOf("**/.helix"),
            "maxResults" to limit,
            directory = directory,
        )

        val exact = page(names, 2)
        assertEquals(FileScopePath(scope, names).toModelReference(), exact.getValue("path").jsonPrimitive.content)
        assertEquals(
            listOf("Match-root.txt", "nested/match-child.txt"),
            hits(exact).map { it.getValue("path").jsonPrimitive.content },
        )
        assertEquals(JsonPrimitive(true), exact["complete"])
        val limited = page(names, 1)
        assertEquals(JsonPrimitive("Match-root.txt"), hits(limited).single()["path"])
        assertEquals(JsonPrimitive(true), limited["truncated"])
        val nested = page("$names/nested", 1)
        assertEquals(JsonPrimitive("match-child.txt"), hits(nested).single()["path"])
        assertEquals(JsonPrimitive(true), nested["complete"])
        for (parent in listOf(names, "$names/nested")) {
            assertEquals("metadata", saf.read("$parent/.helix/match-hidden.txt").bufferedReader().use { it.readText() })
        }
    }

    fun verify() {
        verifyNameSearch()
        verifyReadPages()
        saf.create(base, true)
        saf.create("$base/nested", true)
        put("$base/条款.md", "decoy\nnot the requested clause")
        put("$base/nested/条款.md", "first\nCLAUSE.[42] 甲方\nlast")
        val glob = output(false, "pattern" to "**/*.md")
        assertEquals("true", glob.getValue("complete").jsonPrimitive.content)
        assertEquals(
            setOf("条款.md", "nested/条款.md"),
            hits(glob).map { it.getValue("path").jsonPrimitive.content }.toSet(),
        )
        val page = output(false, "pattern" to "**/*.md", "maxResults" to 1)
        assertEquals("false", page.getValue("complete").jsonPrimitive.content)
        assertEquals("1", page.getValue("nextOffset").jsonPrimitive.content)
        val second = output(false, "pattern" to "**/*.md", "maxResults" to 1, "offset" to 1)
        assertNotEquals(hits(page).single()["path"], hits(second).single()["path"])
        val grep = output(true, "query" to "CLAUSE.[42]")
        val searchRoot = FileScopePath.fromModelReference(grep.getValue("path").jsonPrimitive.content)
        assertEquals(FileScopePath(scope, base), searchRoot)
        val hit = hits(grep).single()
        assertEquals("2", hit.getValue("line").jsonPrimitive.content)
        val relativePath = hit.getValue("path").jsonPrimitive.content
        val path = FileScopePath(searchRoot.scopeId, "${searchRoot.relativePath}/$relativePath")
        assertEquals("$base/nested/条款.md", path.relativePath)
        assertEquals(store.readWindow(path, 0, 1024, true).sha256, hit.getValue("sha256").jsonPrimitive.content)
        put(path.relativePath, "changed\nCLAUSE.[42] 乙方")
        val changed = hits(output(true, "query" to "CLAUSE.[42]")).single()
        assertNotEquals(hit["sha256"], changed["sha256"])
        assertEquals(store.readWindow(path, 0, 1024, true).sha256, changed.getValue("sha256").jsonPrimitive.content)
        assertTrue(hits(output(true, "query" to "CLAUSEX42")).isEmpty())
        put("$base/binary", "\u0000CLAUSE.[42]")
        val partial = output(true, "query" to "ABSENT")
        assertTrue(hits(partial).isEmpty())
        assertEquals("false", partial.getValue("complete").jsonPrimitive.content)
        assertEquals("1", partial.getValue("skippedContentFiles").jsonPrimitive.content)
    }

    fun verifyRevoked() {
        verifyReadRevoked()
        verifyGlobRevoked()
    }

    fun verifyGlobRevoked() {
        val result =
            GlobTool.executor(store).execute(
                ExecutableToolCall(
                    "system-saf-revoked",
                    "glob",
                    "1",
                    buildJsonObject {
                        put("path", JsonPrimitive(FileScopePath(scope, names).toModelReference()))
                        put("pattern", JsonPrimitive("**/*"))
                    },
                    ExecutionTargetType.LOCAL_ANDROID,
                    Instant.now().plusSeconds(30),
                    object : CancelSignal {
                        override fun isCancelled() = false
                    },
                ),
            )
        assertTrue(result is ToolExecutorResult.Failed)
    }

    private fun put(
        path: String,
        value: String,
    ) {
        if (saf.stat(path) == null) saf.create(path, false)
        saf.write(path).use { it.write(value.toByteArray()) }
    }

    private fun hits(output: JsonObject) = output.getValue("matches").jsonArray.map { it.jsonObject }

    private fun output(
        content: Boolean,
        vararg arguments: Pair<String, Any>,
        directory: String = base,
    ): JsonObject {
        val tool = if (content) GrepTool.executor(store) else GlobTool.executor(store)
        val result =
            tool.execute(
                ExecutableToolCall(
                    "system-saf-search",
                    if (content) "grep" else "glob",
                    "1",
                    buildJsonObject {
                        put("path", JsonPrimitive(FileScopePath(scope, directory).toModelReference()))
                        arguments.forEach { (key, value) ->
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
                    },
                    ExecutionTargetType.LOCAL_ANDROID,
                    Instant.now().plusSeconds(30),
                    object : CancelSignal {
                        override fun isCancelled() = false
                    },
                ),
            )
        assertTrue("Expected completed search, got $result", result is ToolExecutorResult.Completed)
        return (result as ToolExecutorResult.Completed).output.jsonObject
    }
}
