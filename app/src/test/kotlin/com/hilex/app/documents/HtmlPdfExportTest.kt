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
    ) = ExecutableToolCall(
        "call",
        HtmlPdfTool.NAME,
        "1",
        buildJsonObject {
            put("filename", "report.pdf")
            html?.let { put("html", it) }
            path?.let { put("path", it) }
        },
        ExecutionTargetType.LOCAL_ANDROID,
        Instant.now().plusSeconds(30),
        NoCancellation,
        "s",
        "t",
    )

    @Test fun inputSchemaRequiresExactlyOneSourceAndAValidLeaf() {
        val schema = HtmlPdfTool.descriptor().inputSchema
        for (args in listOf(call().args, call(null, "scope:app:input/report.html").args)) {
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schema, args))
        }
        for (args in listOf(
            call(null).args,
            call("html", "file").args,
            buildJsonObject {
                put("filename", "../escape.pdf")
                put("html", "report")
            },
        )) {
            assertTrue(ToolSchemaValidator.validate(schema, args) is ToolSchemaValidation.Invalid)
        }
    }

    @Test fun modelSchemaOmitsOnlyTheLocalFilenamePatternFromTheProperties() {
        val descriptor = HtmlPdfTool.descriptor()
        val local = descriptor.inputSchema
        val model = Json.parseToJsonElement(ToolModelSchemaProjection.project(descriptor).inputSchemaJson).jsonObject
        val properties = local.getValue("properties").jsonObject
        val filename = properties.getValue("filename").jsonObject
        assertTrue("pattern" in filename)
        val projected = model.getValue("properties").jsonObject
        assertEquals(filename - "pattern", projected.getValue("filename").jsonObject)
        assertEquals(properties - "filename", projected - "filename")
        assertEquals(local - "properties", model - "properties" - "description")
        assertEquals("报告.pdf", HtmlPdfTool.outputLeaf("报告.pdf"))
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

    @Test fun invalidOrOversizedSourcesOwnershipAndBadPdfNeverPublish() {
        val tool = tool(verify = { error("bad PDF") })
        for (call in listOf(
            call(null),
            call("both", "scope:app:input/file"),
            call(
                "界".repeat(HtmlPdfTool.HTML_BYTES / 3 + 1),
            ),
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
