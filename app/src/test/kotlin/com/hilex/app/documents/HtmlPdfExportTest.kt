package com.hilex.app.documents

import com.hilex.app.application.tools.ToolModelSchemaProjection
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.extensions.documents.HtmlPdfTool
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.json.Json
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
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class HtmlPdfExportTest {
    @get:Rule val tmp = TemporaryFolder()
    private val staging by lazy { tmp.newFolder("staging") }
    private val root by lazy { tmp.newFolder("workspace") }
    private val store by lazy {
        WorkspaceArtifactStore(ScopeRootResolver { root.toPath() }).also { it.ensureLayout("app") }
    }
    private val bytes = "%PDF-1.7\ntest renderer output\n%%EOF".toByteArray()
    private val output get() = root.resolve("output/report.pdf")
    private var registrations = 0

    private fun tool(
        render: suspend (String, File) -> Unit = { _, file -> file.writeBytes(bytes) },
        verify: (File) -> Unit = { assertArrayEquals(bytes, it.readBytes()) },
        register: (String, WorkspaceArtifactStore.ArtifactRecord) -> String = { session, row ->
            assertEquals("s", session)
            assertEquals("t", row.turnId)
            assertArrayEquals(bytes, output.readBytes())
            registrations++
            "stable-id"
        },
    ) = HtmlPdfExport(store, staging, { s, t -> s == "s" && t == "t" }, register, render, verify)

    private fun call(
        html: String? = "<p>Test</p>",
        path: String? = null,
        filename: String? = "report.pdf",
    ) = ExecutableToolCall(
        "call",
        HtmlPdfTool.NAME,
        "1",
        buildJsonObject {
            filename?.let { put("filename", it) }
            html?.let { put("html", it) }
            path?.let { put("path", it) }
        },
        ExecutionTargetType.LOCAL_ANDROID,
        Instant.now().plusSeconds(30),
        NoCancellation,
        "s",
        "t",
    )

    @Test fun inputSchemaAcceptsAnOptionalNameAndRejectsInvalidLeaves() {
        val schema = HtmlPdfTool.descriptor().inputSchema
        val valid = listOf(call(), call(filename = null), call(null, "scope:app:input/report.html", null))
        for (args in valid.map { it.args }) {
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schema, args))
        }
        for (args in listOf(
            call(null, filename = null).args,
            call("html", "file").args,
            buildJsonObject {
                put("filename", "../escape.pdf")
                put("html", "report")
            },
        )) {
            assertTrue(ToolSchemaValidator.validate(schema, args) is ToolSchemaValidation.Invalid)
        }
    }

    @Test fun modelSchemaDescribesSourcesAndOptionalName() {
        val descriptor = HtmlPdfTool.descriptor()
        val model = Json.parseToJsonElement(ToolModelSchemaProjection.project(descriptor).inputSchemaJson).jsonObject
        assertEquals(setOf("type", "properties"), model.keys - "description")
        val fields = model.getValue("properties").jsonObject
        assertEquals(setOf("html", "path", "filename"), fields.keys)
        fields.values.forEach { assertEquals(setOf("type", "description"), it.jsonObject.keys) }
        assertEquals("报告.pdf", HtmlPdfTool.outputLeaf("报告.pdf"))
    }

    @Test fun concurrentUnnamedExportsReturnTheirOwnNewFilesAndRegistrations() {
        val barrier = CyclicBarrier(2)
        val tool =
            tool(
                render = { html, file ->
                    barrier.await(10, TimeUnit.SECONDS)
                    file.writeText("%PDF-1.7\n$html\n%%EOF")
                },
                verify = {},
                register = { _, row -> row.relativePath },
            )
        output.writeText("pre-existing")
        val pool = Executors.newFixedThreadPool(2)
        try {
            val reports = listOf("first", "second")
            val futures =
                reports.map { text ->
                    val request = call(text, filename = null).copy(toolCallId = text)
                    pool.submit<ToolExecutorResult> { tool.execute(request) }
                }
            val paths =
                futures.mapIndexed { index, future ->
                    val result = future.get(20, TimeUnit.SECONDS)
                    check(result is ToolExecutorResult.Completed) { result.toString() }
                    val fields = result.output.jsonObject
                    val path = fields.getValue("artifactRef").jsonPrimitive.content
                    assertEquals("scope:app:$path", fields.getValue("path").jsonPrimitive.content)
                    assertEquals("%PDF-1.7\n${reports[index]}\n%%EOF", root.resolve(path).readText())
                    path
                }
            assertEquals(2, paths.distinct().size)
            assertEquals("pre-existing", output.readText())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun verifiedPublishedFileUsesStableRegisteredIdAndNeverOverwrites() {
        val tool = tool()
        val result = (tool.execute(call()) as ToolExecutorResult.Completed).output.jsonObject
        assertEquals(
            ToolSchemaValidation.Valid,
            ToolSchemaValidator.validate(HtmlPdfTool.descriptor().outputSchema, result),
        )
        assertEquals("stable-id", result.getValue("artifactRef").jsonPrimitive.content)
        assertEquals("scope:app:output/report.pdf", result.getValue("path").jsonPrimitive.content)
        assertEquals("application/pdf", result.getValue("mediaType").jsonPrimitive.content)
        assertTrue((tool.execute(call()) as ToolExecutorResult.Failed).sideEffectFree)
        assertArrayEquals(bytes, output.readBytes())
        assertEquals(1, registrations)
        assertTrue(staging.listFiles()!!.isEmpty())
    }

    @Test fun fileSourceDoesNotRoundTripThroughModelAndRejectsInvalidUtf8() {
        val tool =
            tool(render = { html, file ->
                assertEquals("报告", html)
                file.writeBytes(bytes)
            })
        val input = root.resolve("input/report.html")
        input.writeBytes(byteArrayOf(0xff.toByte()))
        val call = call(null, "scope:app:input/report.html")
        assertTrue((tool.execute(call) as ToolExecutorResult.Failed).sideEffectFree)
        input.writeText("报告")
        assertTrue(tool.execute(call) is ToolExecutorResult.Completed)
    }

    @Test fun invalidSourceCombinationsAndOversizedUtf8FailBeforeRendering() {
        val tool = tool(render = { _, _ -> throw AssertionError("unexpected render") })
        val input = root.resolve("input/large.html")
        input.writeBytes(ByteArray(HtmlPdfTool.HTML_BYTES + 1))
        for ((request, code) in listOf(
            call(null, filename = null) to "EXPECTED_EXACTLY_ONE_HTML_SOURCE",
            call("both", "scope:app:input/file", null) to "EXPECTED_EXACTLY_ONE_HTML_SOURCE",
            call("界".repeat(HtmlPdfTool.HTML_BYTES / 3 + 1)) to "HTML_BYTE_LIMIT",
            call(null, "scope:app:input/large.html", null) to "HTML_BYTE_LIMIT",
        )) {
            val failed = tool.execute(request) as ToolExecutorResult.Failed
            assertTrue(failed.sideEffectFree && failed.detail.contains(code))
        }
        assertTrue(root.resolve("output").listFiles()!!.isEmpty())
        assertTrue(staging.listFiles()!!.isEmpty())
    }

    @Test fun invalidFilenameOwnershipAndBadPdfNeverPublish() {
        val tool = tool(verify = { error("bad PDF") })
        for (call in listOf(
            call(filename = "../invalid.pdf"),
            call().copy(turnId = "wrong"),
            call(),
        )) {
            assertTrue((tool.execute(call) as ToolExecutorResult.Failed).sideEffectFree)
        }
        assertFalse(output.exists())
        assertEquals(0, registrations)
        assertTrue(staging.listFiles()!!.isEmpty())
    }

    @Test fun cancellationStopsSuspendedRendererAndCleansUpWithoutPublishing() {
        val cancelled = AtomicBoolean(false)
        val exited = AtomicBoolean(false)
        val tool =
            tool(render = { _, _ ->
                cancelled.set(true)
                try {
                    awaitCancellation()
                } finally {
                    exited.set(true)
                }
            })
        val signal =
            object : CancelSignal {
                override fun isCancelled() = cancelled.get()
            }
        val result = tool.execute(call().copy(cancel = signal)) as ToolExecutorResult.CancelledWithEffectTruth
        assertTrue(result.sideEffectFree && exited.get())
        assertTrue(tool.execute(call().copy(deadline = Instant.EPOCH)) is ToolExecutorResult.TimedOutWithEffectTruth)
        assertTrue(staging.listFiles()!!.isEmpty())
        assertFalse(output.exists())
    }

    @Test fun registrationFailureKeepsPublishedFileAndReportsReviewRatherThanSuccess() {
        val result =
            tool(register = {
                _,
                _,
                ->
                error("registration failed")
            }).execute(call()) as ToolExecutorResult.Failed
        assertTrue(result.requiresReview && !result.sideEffectFree)
        assertTrue(result.detail.contains("scope:app:output/report.pdf"))
        assertArrayEquals(bytes, output.readBytes())
        assertTrue(staging.listFiles()!!.isEmpty())
    }
}
