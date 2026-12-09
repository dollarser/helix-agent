package com.hilex.app.application.tools

import com.hilex.core.model.JsonInputLimits
import com.hilex.core.workspace.FileScopePath
import com.hilex.tools.files.ViewImageTool
import com.hilex.tools.files.WriteTool
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolArgumentPreparationTest {
    private val directory = FileScopePath("app", "project")

    @Test fun javascriptModeIsPinnedOnlyWhenOmitted() {
        val descriptor =
            com.hilex.runtime.quickjs.tool.CodeJavascriptRunTool
                .descriptor()

        fun bind(
            raw: String,
            enabled: Boolean,
        ): String {
            val result =
                ToolArgumentPreparation.prepare(
                    raw,
                    descriptor,
                    { enabled },
                ) { error("Unexpected directory lookup") }
            return (result as ToolArgumentPreparation.Ready).args.getValue("access").toString()
        }
        assertEquals("\"native\"", bind("{}", true))
        assertEquals("\"isolated\"", bind("{}", false))
        assertEquals("\"isolated\"", bind("""{"access":"isolated"}""", true))
        assertEquals("\"native\"", bind("""{"access":"native"}""", false))
        assertEquals("null", bind("""{"access":null}""", true))
    }

    @Test fun malformedJsonAndNonObjectsDoNotResolveTheDirectory() {
        for (raw in listOf("not json", "[]", "null", "42", "\"text\"", "{\"path\":}")) {
            assertEquals(
                ToolArgumentPreparation.Rejected.INVALID_JSON_OBJECT,
                ToolArgumentPreparation.prepare(raw, WriteTool.descriptor()) { error("must not resolve directory") },
            )
        }
    }

    @Test fun duplicateKeysAndOverwideObjectsAreNotRepairedByIntentExtraction() {
        val duplicate = """{"description":"inspect","path":"a","path":"b"}"""
        val overwide = (0..512).joinToString(prefix = "{", postfix = "}") { "\"key$it\":0" }
        for (raw in listOf(duplicate, overwide)) {
            assertEquals(raw, ToolPresentationMetadata.extract(WriteTool.descriptor(), raw).businessArgumentsJson)
            assertEquals(
                ToolArgumentPreparation.Rejected.INVALID_JSON_OBJECT,
                ToolArgumentPreparation.prepare(raw, WriteTool.descriptor()) { error("must not resolve directory") },
            )
        }
    }

    @Test fun nestingAndNodeLimitsRemainPreExecutionRejections() {
        val deep = "{\"items\":" + "[".repeat(10000) + "0" + "]".repeat(10000) + "}"
        val wide = "{\"items\":[" + List(JsonInputLimits.MAX_NODES) { "0" }.joinToString(",") + "]}"
        for (raw in listOf(deep, wide)) {
            assertEquals(
                ToolArgumentPreparation.Rejected.JSON_LIMIT,
                ToolArgumentPreparation.prepare(raw, WriteTool.descriptor()) { error("must not resolve directory") },
            )
        }
    }

    @Test fun validJsonWithInvalidPathsGetsPathFeedbackWithoutLeakingOrRepairingInput() {
        for (path in listOf("../private-marker", "/sdcard/private-marker", "scope:bad", "x".repeat(513))) {
            val raw = buildJsonObject { put("path", JsonPrimitive(path)) }.toString()
            val result = ToolArgumentPreparation.prepare(raw, WriteTool.descriptor()) { directory }
            assertEquals(ToolArgumentPreparation.Rejected.INVALID_FILE_PATH, result)
            val detail = (result as ToolArgumentPreparation.Rejected).detail
            assertFalse(detail.contains(path))
            assertTrue(detail.contains("relative"))
            assertFalse(detail.contains("valid JSON"))
            assertEquals(raw, FileToolArguments.bindRequest(raw, directory, "write"))
        }
    }

    @Test fun guestTmpImageRejectionExplainsHowToProduceAReadableImage() {
        val descriptor = ViewImageTool.descriptor()
        for (path in listOf("/tmp", "/tmp/private-marker.png")) {
            val raw = buildJsonObject { put("path", JsonPrimitive(path)) }.toString()
            val result = ToolArgumentPreparation.prepare(raw, descriptor) { directory }
            assertEquals(ToolArgumentPreparation.Rejected.GUEST_TMP_IMAGE_PATH, result)
            val detail = (result as ToolArgumentPreparation.Rejected).detail
            assertTrue(detail.contains("/workspace"))
            assertTrue(detail.contains("workspace-relative"))
            assertFalse(detail.contains("private-marker"))
            assertEquals(raw, FileToolArguments.bindRequest(raw, directory, ViewImageTool.NAME))
            assertEquals(
                ToolArgumentPreparation.Rejected.INVALID_FILE_PATH,
                ToolArgumentPreparation.prepare(raw, WriteTool.descriptor()) { directory },
            )
        }
        assertEquals(
            ToolArgumentPreparation.Rejected.INVALID_FILE_PATH,
            ToolArgumentPreparation.prepare("""{"path":"/tmp-other/image.png"}""", descriptor) { directory },
        )
        val ready = ToolArgumentPreparation.prepare("""{"path":"tmp/image.png"}""", descriptor) { directory }
        val bound =
            (ready as ToolArgumentPreparation.Ready)
                .args
                .getValue("path")
                .jsonPrimitive.content
        assertEquals("scope:app:project/tmp/image.png", bound)
    }

    @Test fun trustedDirectoryFailuresAreNotMisreportedAsModelArgumentErrors() {
        val failure = IllegalArgumentException("trusted directory is unavailable")
        val thrown =
            assertThrows(IllegalArgumentException::class.java) {
                ToolArgumentPreparation.prepare("{}", WriteTool.descriptor()) { throw failure }
            }
        assertTrue(thrown === failure)
    }

    @Test fun validPathsAreBoundOnceWithoutChangingBusinessValues() {
        val raw = """{"path":"notes.txt","content":"../literal","value":0.123456789012345678901}"""
        val parsed = Json.parseToJsonElement(raw).jsonObject
        val first = ToolArgumentPreparation.prepare(raw, WriteTool.descriptor()) { directory }
        val bound = (first as ToolArgumentPreparation.Ready).args
        assertEquals("scope:app:project/notes.txt", bound.getValue("path").jsonPrimitive.content)
        assertEquals(parsed["content"], bound["content"])
        assertEquals(parsed["value"], bound["value"])
        assertEquals(
            first,
            ToolArgumentPreparation.prepare(bound.toString(), WriteTool.descriptor()) { FileScopePath("other", "new") },
        )
    }

    @Test fun schemaErrorsRemainForDispatcherRatherThanBeingCoercedOrDropped() {
        val descriptor = WriteTool.descriptor()
        for (raw in listOf("", "   ", "{}", """{"path":42,"content":"text"}""")) {
            val prepared = ToolArgumentPreparation.prepare(raw, descriptor) { directory }
            val args = (prepared as ToolArgumentPreparation.Ready).args
            assertEquals(Json.parseToJsonElement(raw.ifBlank { "{}" }), args)
            assertTrue(ToolSchemaValidator.validate(descriptor.inputSchema, args) is ToolSchemaValidation.Invalid)
        }
    }

    @Test fun nonFileToolArgumentsAreNotInterpretedAsPaths() {
        val raw = """{"path":"../literal","nested":"{\"key\":1}"}"""
        val prepared =
            ToolArgumentPreparation.prepare(raw, null) { error("must not resolve directory") }
        assertEquals(Json.parseToJsonElement(raw), (prepared as ToolArgumentPreparation.Ready).args)
    }
}
