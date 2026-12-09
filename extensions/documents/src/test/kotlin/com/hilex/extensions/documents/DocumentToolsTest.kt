package com.hilex.extensions.documents

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.VisualArtifact
import com.hilex.core.model.isReviewModeAdmitted
import com.hilex.core.workspace.FileScopePath
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.PublishedToolImage
import com.hilex.tools.framework.ToolBinding
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolImagePublication
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import com.hilex.tools.framework.VisualPreparationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class DocumentToolsTest {
    @Test fun documentModelSchemasShareExecutionFieldsAndDescribeTheirUnits() {
        for (name in DocumentTools.names) {
            val descriptor = DocumentTools.descriptor(name.removePrefix("documents_"))
            val model = descriptor.modelInputSchema
            val execution = descriptor.inputSchema
            assertEquals(execution["required"], model["required"])
            assertTrue(model.keys.all { it in setOf("type", "properties", "required") })
            val fields = model.getValue("properties").jsonObject
            val localFields = execution.getValue("properties").jsonObject
            assertEquals(localFields.keys, fields.keys)
            for ((field, value) in fields) {
                val definition = value.jsonObject
                assertEquals(localFields.getValue(field).jsonObject["type"], definition["type"])
                assertTrue(
                    definition
                        .getValue("description")
                        .jsonPrimitive.content
                        .isNotBlank(),
                )
                assertTrue(definition.keys.all { it in setOf("type", "description", "items") })
                definition["items"]?.let { assertEquals(buildJsonObject { put("type", "number") }, it) }
            }
        }
    }

    @Test fun officeEditAcceptsBothDestinationsAndCannotRunInPlanMode() {
        val descriptor = DocumentTools.descriptor("edit")
        assertEquals("documents_edit", descriptor.name.value)
        assertTrue(DocumentTools.owns(descriptor))
        assertFalse(descriptor.operationClass.isReviewModeAdmitted)
        assertEquals(Idempotency.NON_IDEMPOTENT, descriptor.idempotency)
        val edit =
            buildJsonObject {
                put("path", "scope:app:original.docx")
                put("sourceSha256", hash)
                put("location", 1)
                put("oldText", "draft")
                put("newText", "final")
            }
        val editCopy = JsonObject(edit + ("filename" to JsonPrimitive("copy.docx")))
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.inputSchema, edit))
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.inputSchema, editCopy))
        val directory = JsonObject(edit + ("filename" to JsonPrimitive("sibling/original.docx")))
        assertNotEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.inputSchema, directory))
        val result =
            buildJsonObject {
                put("path", "scope:app:original.docx")
                put("mediaType", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                put("sha256", hash)
                put("size", 123)
            }
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.outputSchema, result))
        val artifact = JsonObject(result + ("artifactRef" to JsonPrimitive("new-id")))
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.outputSchema, artifact))
    }

    @Test fun pagedNativeTextMatchesThePublicInputAndOutputSchemas() {
        val descriptor = DocumentTools.descriptor("read")
        val input =
            Json.parseToJsonElement(
                """{"documentRef":"ref","page":57,"offset":25000,"limit":1000}""",
            )
        assertEquals(
            com.hilex.tools.framework.ToolSchemaValidation.Valid,
            com.hilex.tools.framework.ToolSchemaValidator
                .validate(descriptor.inputSchema, input),
        )
        val output =
            buildJsonObject {
                put("documentRef", "ref")
                put("sourcePath", "scope:ws:paper.pdf")
                put("sourceSha256", "a".repeat(64))
                put("format", "pdf")
                put("text", "Tail evidence")
                put("offset", 25000)
                put("endOffset", 26000)
                put("nextOffset", 26000)
                put("totalCharacters", 30000)
                put("truncated", true)
            }
        assertEquals(
            com.hilex.tools.framework.ToolSchemaValidation.Valid,
            com.hilex.tools.framework.ToolSchemaValidator
                .validate(descriptor.outputSchema, output),
        )
    }

    @Test fun slideReadUsesTheSameSnapshotAndCannotRequestPdfArgumentsOrView() {
        for (format in listOf("ppt", "pptx")) {
            val deck = snapshot.copy(sourcePath = "scope:ws:deck.$format", format = format)
            val deckSnapshots =
                object : DocumentSnapshots by snapshots {
                    override fun resolve(
                        call: ExecutableToolCall,
                        reference: String,
                    ) = deck
                }
            val bindings =
                DocumentTools
                    .bindings(
                        deckSnapshots,
                        DocumentParser { bound, actual, op ->
                            assertEquals(deck, actual)
                            assertEquals("read", op)
                            assertEquals(
                                2,
                                bound.args
                                    .getValue("startSlide")
                                    .jsonPrimitive.int,
                            )
                            DocumentResult(
                                Json
                                    .parseToJsonElement(
                                        """{"slideCount":2,"slides":[{"slide":2,"text":"second"}]}""",
                                    ).jsonObject,
                            )
                        },
                        noImage,
                    ).associateBy { it.descriptor.name.value }
            val read = bindings.getValue("documents_read")
            val request = call("read", """{"documentRef":"ref","startSlide":2}""")
            val result = read.executor.execute(request) as ToolExecutorResult.Completed
            assertEquals(
                hash,
                result.output.jsonObject
                    .getValue("sourceSha256")
                    .jsonPrimitive.content,
            )
            for ((schema, data) in listOf(
                read.descriptor.inputSchema to request.args,
                read.descriptor.outputSchema to result.output,
            )) {
                assertEquals(
                    com.hilex.tools.framework.ToolSchemaValidation.Valid,
                    com.hilex.tools.framework.ToolSchemaValidator
                        .validate(schema, data),
                )
            }
            assertTrue(read.executor.execute(call("read")) is ToolExecutorResult.Failed)
            assertTrue(bindings.getValue("documents_view").executor.execute(call("view")) is ToolExecutorResult.Failed)
            assertTrue("powerpoint" in read.descriptor.discovery.keywords)
        }
    }

    private val hash = "a".repeat(64)
    private val snapshot = DocumentSnapshot("ref", "scope:ws:paper.pdf", hash, "pdf")

    private fun call(
        operation: String,
        args: String = """{"documentRef":"ref","page":2}""",
    ) = ExecutableToolCall(
        "c",
        "documents_$operation",
        "1",
        Json.parseToJsonElement(args).jsonObject,
        ExecutionTargetType.LOCAL_ANDROID,
        Instant.now().plusSeconds(30),
        NoCancellation,
        "s",
        "t",
    )

    private val snapshots =
        object : DocumentSnapshots {
            override fun create(
                call: ExecutableToolCall,
                path: String,
            ): DocumentSnapshot {
                FileScopePath.fromModelReference(path)
                return snapshot
            }

            override fun resolve(
                call: ExecutableToolCall,
                reference: String,
            ): DocumentSnapshot {
                if (reference != "ref" ||
                    call.sessionId != "s"
                ) {
                    throw DocumentException("REF_EXPIRED")
                }
                return snapshot
            }
        }
    private val noImage = ToolImagePublication { _, _, _ -> error("Text must not publish pixels") }

    private fun executor(
        operation: String,
        parser: DocumentParser,
        images: ToolImagePublication = noImage,
    ) = DocumentTools
        .bindings(snapshots, parser, images)
        .single {
            it.descriptor.name.value ==
                "documents_$operation"
        }.executor

    @Test fun textPaginationPreservesSnapshotSourceAndReadOnlyOrigin() {
        val parser =
            DocumentParser { _, bound, operation ->
                assertEquals(snapshot, bound)
                assertEquals("read", operation)
                DocumentResult(
                    buildJsonObject {
                        put("text", "actual page")
                        put("page", 2)
                        put("nextPage", 3)
                        put("truncated", true)
                    },
                )
            }
        val output = (executor("read", parser).execute(call("read")) as ToolExecutorResult.Completed).output.jsonObject
        assertEquals(hash, output["sourceSha256"]!!.jsonPrimitive.content)
        assertEquals("scope:ws:paper.pdf", output["sourcePath"]!!.jsonPrimitive.content)
        assertEquals("3", output["nextPage"]!!.jsonPrimitive.content)
        assertEquals("true", output["truncated"]!!.jsonPrimitive.content)
        listOf("inspect", "read", "view").forEach { operation ->
            assertEquals(
                ToolOperationClass.READ_ONLY,
                DocumentTools.descriptor(operation).operationClass,
            )
        }
    }

    @Test fun visualPublicationKeepsOriginalCallWithoutScreenAuthorization() {
        val visual = VisualArtifact("id", hash, "image/png", 3, 1, 1)
        val result =
            executor(
                "view",
                DocumentParser { _, _, _ -> DocumentResult(JsonObject(emptyMap()), byteArrayOf(1, 2, 3)) },
                ToolImagePublication { bound, bytes, scope ->
                    assertEquals("t", bound.turnId)
                    assertArrayEquals(byteArrayOf(1, 2, 3), bytes)
                    assertNull(scope)
                    PublishedToolImage("scope:ws:output/page.png", hash, 3, visual)
                },
            ).execute(call("view")) as ToolExecutorResult.Completed
        assertEquals(visual, result.visualArtifact)
        assertEquals(
            "true",
            result.output.jsonObject["imagePrepared"]!!
                .jsonPrimitive.content,
        )
    }

    @Test fun unavailableVisionNeverClaimsPixelsWereDelivered() {
        val result =
            executor(
                "view",
                DocumentParser {
                    _,
                    _,
                    _,
                    ->
                    DocumentResult(JsonObject(emptyMap()), byteArrayOf(1))
                },
                ToolImagePublication {
                    _,
                    _,
                    _,
                    ->
                    PublishedToolImage("scope:ws:image.png", hash, 1, null, "VISION_UNAVAILABLE")
                },
            ).execute(call("view")) as ToolExecutorResult.Completed
        assertNull(result.visualArtifact)
        assertEquals(
            "VISUAL_UNAVAILABLE",
            result.output.jsonObject["status"]!!
                .jsonPrimitive.content,
        )
        assertEquals(
            "false",
            result.output.jsonObject["imagePrepared"]!!
                .jsonPrimitive.content,
        )
    }

    @Test fun invalidPathsCancellationAndTimeoutNeverEnterParser() {
        val parser = DocumentParser { _, _, _ -> error("Must not parse") }
        val execute = executor("inspect", parser)
        for (path in listOf(
            "/sdcard/secret.pdf",
            "scope:ws:../secret.pdf",
        )) {
            assertTrue(execute.execute(call("inspect", """{"path":"$path"}""")) is ToolExecutorResult.Failed)
        }
        assertEquals(ToolExecutorResult.TimedOut, execute.execute(call("inspect").copy(deadline = Instant.EPOCH)))
        assertEquals(
            ToolExecutorResult.Cancelled,
            execute.execute(
                call("inspect").copy(
                    cancel =
                        object : CancelSignal {
                            override fun isCancelled() = true
                        },
                ),
            ),
        )
    }

    @Test fun crossSessionOrExpiredReferencesFailBeforeParsing() {
        val execute = executor("read", DocumentParser { _, _, _ -> error("Must not parse") })
        assertTrue(execute.execute(call("read").copy(sessionId = "other")) is ToolExecutorResult.Failed)
        assertTrue(execute.execute(call("read", """{"documentRef":"missing"}""")) is ToolExecutorResult.Failed)
    }

    @Test fun parserFailuresAndOversizedImagesAreNotSuccessfulReadings() {
        assertTrue(
            executor(
                "view",
                DocumentParser { _, _, _ ->
                    DocumentResult(
                        JsonObject(emptyMap()),
                        ByteArray(DocumentLimits.IMAGE_BYTES + 1),
                    )
                },
            ).execute(call("view")) is ToolExecutorResult.Failed,
        )
        for (reason in listOf(
            "MALFORMED_DOCUMENT",
            "ENCRYPTED_OR_UNSUPPORTED_SECURITY",
            "RANGE_OUT_OF_BOUNDS",
            "PARSER_DIED",
            "RESOURCE_LIMIT",
            "SCOPE_DENIED",
        )) {
            val result =
                executor(
                    "read",
                    DocumentParser {
                        _,
                        _,
                        _,
                        ->
                        throw DocumentException(reason)
                    },
                ).execute(call("read"))
            assertTrue(result is ToolExecutorResult.Failed)
            assertTrue(result.toString().contains(reason))
        }
    }

    @Test fun cancellationDuringPublicationDoesNotReportCompleted() {
        var cancelled = false
        val result =
            executor(
                "view",
                DocumentParser { _, _, _ -> DocumentResult(JsonObject(emptyMap()), byteArrayOf(1)) },
                ToolImagePublication { _, _, _ ->
                    cancelled = true
                    PublishedToolImage("scope:ws:image.png", hash, 1, null)
                },
            ).execute(
                call("view").copy(
                    cancel =
                        object : CancelSignal {
                            override fun isCancelled() = cancelled
                        },
                ),
            )
        assertEquals(ToolExecutorResult.Cancelled, result)
    }
}
