package com.hilex.extensions.documents

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolImagePublication
import com.hilex.tools.framework.ToolSchemaValidation.Valid
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class DocumentReadingContractTest {
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject

    private fun output(
        format: String,
        fields: JsonObject,
    ): JsonObject {
        val source = json("""{"documentRef":"ref","sourcePath":"scope:ws:a.$format","format":"$format"}""")
        return JsonObject(source + ("sourceSha256" to JsonPrimitive("a".repeat(64))) + fields)
    }

    private fun validate(
        operation: String,
        value: JsonObject,
    ) = ToolSchemaValidator.validate(DocumentTools.descriptor(operation).outputSchema, value)

    @Test fun realPresentationOutputsMatchOnlyTheirOperation() {
        for ((format, fixture) in listOf("ppt" to "/PptBinaryOrdered.ppt", "pptx" to "/PptxStationChecks.pptx")) {
            for (operation in listOf("inspect", "read")) {
                val value = presentationOutput(format, fixture, operation)
                assertEquals(Valid, validate(operation, value))
                val other = if (operation == "read") "inspect" else "read"
                assertNotEquals(Valid, validate(other, value))
                assertNotEquals(Valid, validate("view", value))
            }
        }
    }

    private fun presentationOutput(
        format: String,
        fixture: String,
        operation: String,
    ): JsonObject {
        val parsed =
            requireNotNull(javaClass.getResourceAsStream(fixture)).use { stream ->
                if (format == "ppt") PptReader.read(stream, operation) else PptxReader.read(stream, operation)
            }
        return output(format, parsed.metadata)
    }

    @Test fun previewReportsPreparationWithoutTextOrReadCursors() {
        val fields =
            json(
                """{"status":"VISUAL_UNAVAILABLE","imagePrepared":false,"page":1,"coverage":"page:1",
                    "partial":true,"truncated":false,"warnings":[],"region":[0,0,1,1]}""",
            )
        val view = output("pdf", fields)
        assertEquals(Valid, validate("view", view))
        assertNotEquals(Valid, validate("view", JsonObject(view - "imagePrepared")))
        assertNotEquals(Valid, validate("view", JsonObject(view + ("text" to JsonPrimitive("")))))
        assertNotEquals(Valid, validate("view", JsonObject(view + ("nextOffset" to JsonPrimitive(2)))))
        assertNotEquals(Valid, validate("read", view))
    }

    @Test fun pdfPreviewDropsParserTextPlaceholdersBeforeOutputValidation() {
        val snapshot = DocumentSnapshot("ref", "scope:ws:a.pdf", "a".repeat(64), "pdf")
        val snapshots =
            object : DocumentSnapshots {
                override fun create(
                    call: ExecutableToolCall,
                    path: String,
                ) = error("View cannot create a snapshot")

                override fun resolve(
                    call: ExecutableToolCall,
                    reference: String,
                ) = snapshot
            }
        val parser =
            DocumentParser { _, _, _ ->
                val page =
                    json(
                        """{"status":"CONTENT_READ","coverage":"page:1",
                    "partial":true,"truncated":false,"warnings":[],"text":"","offset":0,"endOffset":0,"totalCharacters":0,
                    "page":1,"pageCount":1,"textExtractionSupported":false,"eof":true}""",
                    )
                DocumentResult(page)
            }
        val bindings = DocumentTools.bindings(snapshots, parser, ToolImagePublication { _, _, _ -> error("No pixels") })
        val view = bindings.single { it.descriptor.name.value == "documents_view" }
        val call =
            ExecutableToolCall(
                "c",
                "documents_view",
                "1",
                json("""{"documentRef":"ref"}"""),
                ExecutionTargetType.LOCAL_ANDROID,
                java.time.Instant
                    .now()
                    .plusSeconds(30),
                NoCancellation,
                "s",
                "t",
            )
        val result = view.executor.execute(call) as ToolExecutorResult.Completed
        assertEquals(Valid, validate("view", result.output.jsonObject))
        assertEquals(JsonPrimitive("VISUAL_UNAVAILABLE"), result.output.jsonObject["status"])
    }

    @Test fun readValidatesNestedBlocksAndSlidesRatherThanArbitraryObjects() {
        val row = """{"kind":"tableRow","location":"block:1","text":"x","images":[],
            "truncated":false,"table":1,"row":1,"cells":[{"column":1,"text":"x"}]}"""

        fun blocks(item: String) = validate("read", output("docx", json("""{"blocks":[$item]}""")))
        assertEquals(Valid, blocks(row))
        assertNotEquals(Valid, blocks(row.replace("column", "unknown")))
        assertNotEquals(Valid, blocks(row.replace("\"x\"", "1")))
        assertNotEquals(Valid, validate("read", output("pptx", json("""{"slides":[{"text":"no location"}]}"""))))
    }
}
