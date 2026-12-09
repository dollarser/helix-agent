package com.hilex.extensions.documents

import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.PublishedToolImage
import com.hilex.tools.framework.ToolBinding
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolImagePublication
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.VisualPreparationException
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Duration.Companion.seconds

object DocumentTools {
    val origin = ToolOrigin.PluginOrigin("documents", "1", "documents")
    val names =
        setOf(
            "documents_inspect",
            "documents_read",
            "documents_view",
            HtmlPdfTool.NAME,
            OfficeTextTool.NAME,
        )

    fun owns(descriptor: ToolDescriptor): Boolean = descriptor.origin == origin && descriptor.name.value in names

    fun bindings(
        snapshots: DocumentSnapshots,
        parser: DocumentParser,
        images: ToolImagePublication,
    ): List<ToolBinding> =
        listOf("inspect", "read", "view").map { operation ->
            ToolBinding(
                descriptor(operation),
                object : ToolExecutor {
                    override fun execute(call: ExecutableToolCall): ToolExecutorResult =
                        try {
                            perform(call, operation, snapshots, parser, images)
                        } catch (failure: DocumentException) {
                            failureResult(failure.code)
                        } catch (failure: VisualPreparationException) {
                            failureResult(failure.code)
                        } catch (_: java.io.IOException) {
                            ToolExecutorResult.Failed("Document source or image unavailable", sideEffectFree = true)
                        } catch (_: IllegalArgumentException) {
                            ToolExecutorResult.Failed("Invalid document reference or range", sideEffectFree = true)
                        }
                },
            )
        }

    private fun failureResult(code: String): ToolExecutorResult =
        when (code) {
            "CANCELLED" -> {
                ToolExecutorResult.Cancelled
            }

            "TIMED_OUT" -> {
                ToolExecutorResult.TimedOut
            }

            else -> {
                ToolExecutorResult.Failed(
                    "Document unavailable: $code. " + failureHelp(code),
                    sideEffectFree = true,
                )
            }
        }

    private fun failureHelp(code: String): String =
        when (code) {
            "REF_EXPIRED" -> "Inspect the original source again under current authorization."
            "SCOPE_DENIED" -> "Ask the user to restore access to the original source."
            "UNSUPPORTED_FORMAT" -> "Provide a PDF, DOCX, PPT or PPTX; macro-enabled OOXML formats are unsupported."
            "ENCRYPTED_OR_UNSUPPORTED_SECURITY" -> "Provide an unlocked copy with supported document security."
            "RESOURCE_LIMIT", "IMAGE_LIMIT" -> "Split the document or use smaller images."
            "UNSUPPORTED_OBJECT" -> "Provide a PDF export; external and embedded executable objects are not rendered."
            "RANGE_OUT_OF_BOUNDS" -> "Use a page/block/slide/image location reported by inspect or read."
            else -> "Check source validity and parser availability before a bounded retry; do not assume empty content."
        }

    private fun perform(
        call: ExecutableToolCall,
        operation: String,
        snapshots: DocumentSnapshots,
        parser: DocumentParser,
        images: ToolImagePublication,
    ): ToolExecutorResult.Completed {
        DocumentLimits.checkActive(call)
        val snapshot =
            if (operation == "inspect") {
                snapshots.create(
                    call,
                    call.args
                        .getValue("path")
                        .jsonPrimitive.content,
                )
            } else {
                snapshots.resolve(
                    call,
                    call.args
                        .getValue("documentRef")
                        .jsonPrimitive.content,
                )
            }
        validateFormatArguments(call, snapshot.format, operation)
        val result = parser.parse(call, snapshot, operation)
        DocumentLimits.checkActive(call)
        require(snapshot.sha256.matches(Regex("[a-f0-9]{64}")))
        require(
            result.image == null ||
                (operation == "view" && result.image.size in 1..DocumentLimits.IMAGE_BYTES),
        )
        val published = result.image?.let { images.publish(call, it, null) }
        DocumentLimits.checkActive(call)
        val output =
            buildJsonObject {
                // PdfRenderer shares metadata plumbing with text reads. A preview did not extract text.
                val metadata =
                    if (operation == "view" && snapshot.format == "pdf") {
                        result.metadata - setOf("text", "offset", "endOffset", "totalCharacters")
                    } else {
                        result.metadata
                    }
                metadata.forEach { (key, value) -> put(key, value) }
                put("documentRef", snapshot.reference)
                put("sourcePath", snapshot.sourcePath)
                put("sourceSha256", snapshot.sha256)
                put("format", snapshot.format)
                if (operation == "view") {
                    val prepared = published?.visual != null
                    put("imagePrepared", prepared)
                    put("status", if (prepared) "IMAGE_PREPARED" else "VISUAL_UNAVAILABLE")
                    published?.let {
                        put("imagePath", it.reference)
                        put("note", it.note)
                    }
                }
            }
        return ToolExecutorResult.Completed(output, visualArtifact = published?.visual)
    }

    private fun validateFormatArguments(
        call: ExecutableToolCall,
        format: String,
        operation: String,
    ) {
        if (format in setOf("ppt", "pptx") && operation == "view") throw DocumentException("UNSUPPORTED_OBJECT")
        val keys = call.args.keys - setOf("path", "documentRef")
        val allowed =
            when (format) {
                "pdf" -> {
                    setOf("page", "region", "offset", "limit")
                }

                "docx" -> {
                    setOf("startBlock", "imageId")
                }

                "ppt", "pptx" -> {
                    setOf("startSlide")
                }

                else -> {
                    null
                }
            }
        when {
            allowed == null -> "UNSUPPORTED_FORMAT"
            !allowed.containsAll(keys) -> "INVALID_ARGUMENT"
            else -> null
        }?.let { throw DocumentException(it) }
    }

    fun descriptor(operation: String): ToolDescriptor =
        when (operation) {
            "html_to_pdf" -> HtmlPdfTool.descriptor()
            "edit" -> OfficeTextTool.descriptor()
            else -> readingDescriptor(operation)
        }

    private fun readingDescriptor(operation: String): ToolDescriptor =
        ToolDescriptor(
            name = ToolName("documents_$operation"),
            version = ToolVersion(1),
            description =
                when (operation) {
                    "inspect" -> (
                        "Inspect an authorized PDF, DOCX, PPT or PPTX (maximum 20 MiB) and create an immutable " +
                            "session-bound documentRef. Reports capabilities and counts, not document " +
                            "prose. Select this plugin explicitly; refresh with inspect when the source " +
                            "changes."
                    )

                    "read" -> (
                        "Read one PDF page (1-based page; offset/limit paginate text using nextOffset) " +
                            "or DOCX body blocks (startBlock) or PPT/PPTX slide text (startSlide). " +
                            "Follow nextCursor as the next 1-based block or slide. Cite sourceSha256 and " +
                            "page/block/slide locations; disclose truncated or unread content. " +
                            "Slide text is not a visual rendering."
                    )

                    "view" -> (
                        "Observe one PDF page, optionally region [left,top,right,bottom] normalized " +
                            "0..1, or one DOCX imageId returned by read. PPT/PPTX cannot be rendered. " +
                            "Prepared pixels do not prove model observation. Does not fetch external images, OCR, " +
                            "edit or upload the original document."
                    )

                    else -> error("Unknown document operation")
                },
            inputSchema = inputSchema(operation),
            outputSchema = outputSchema(operation),
            operationClass = ToolOperationClass.READ_ONLY,
            timeout = 20.seconds,
            maxOutputBytes = 350_000,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = origin,
            discovery =
                ToolDiscoveryHints(
                    category = "documents",
                    keywords =
                        if (operation ==
                            "view"
                        ) {
                            emptySet()
                        } else {
                            setOf("powerpoint", "ppt", "pptx", "slides")
                        },
                ),
            discoveryCompanions = names.filter { it != "documents_$operation" }.map(::ToolName).toSet(),
        ).withModelInputShape(fieldDescriptions = true)

    private fun outputSchema(operation: String): JsonObject {
        val required = mutableListOf("documentRef", "sourcePath", "sourceSha256", "format")
        if (operation != "read") required += listOf("status", "coverage", "partial", "truncated", "warnings")
        if (operation == "view") required += "imagePrepared"
        return readingObject(required) {
            listOf("documentRef", "sourcePath", "coverage").forEach { put(it, readingType("string")) }
            putJsonObject("sourceSha256") {
                put("type", "string")
                put("pattern", "^[a-f0-9]{64}$")
            }
            put(
                "format",
                if (operation ==
                    "view"
                ) {
                    readingEnum("pdf", "docx")
                } else {
                    readingEnum("pdf", "docx", "ppt", "pptx")
                },
            )
            put("partial", readingType("boolean"))
            put("truncated", readingType("boolean"))
            put("warnings", readingArray(readingType("string"), 128))
            put("textExtractionSupported", readingType("boolean"))
            listOf("pageCount", "blockCount", "imageCount").forEach { put(it, readingInteger(0)) }
            if (operation != "view") put("slideCount", readingInteger(0))
            if (operation != "inspect") {
                listOf("page", "nextPage").forEach { put(it, readingInteger(1)) }
                put("eof", readingType("boolean"))
            }
            when (operation) {
                "inspect" -> {
                    put("status", readingEnum("INSPECTED"))
                }

                "read" -> {
                    put("status", readingEnum("CONTENT_READ", "CONTENT_UNAVAILABLE"))
                    put("text", readingType("string"))
                    listOf(
                        "offset",
                        "endOffset",
                        "nextOffset",
                        "totalCharacters",
                    ).forEach { put(it, readingInteger(0)) }
                    put("nextCursor", readingInteger(1))
                    put("blocks", readingArray(blockSchema(), DocumentLimits.BLOCKS))
                    put("slides", readingArray(slideSchema(), DocumentLimits.BLOCKS))
                }

                "view" -> {
                    put("status", readingEnum("IMAGE_PREPARED", "VISUAL_UNAVAILABLE"))
                    put("imagePrepared", readingType("boolean"))
                    listOf("imageId", "imagePath", "note").forEach { put(it, readingType("string")) }
                    put("region", regionSchema())
                }
            }
        }
    }

    private fun inputSchema(operation: String): JsonObject {
        val key = if (operation == "inspect") "path" else "documentRef"
        return readingObject(listOf(key)) {
            putJsonObject(key) {
                put(
                    "description",
                    if (key ==
                        "path"
                    ) {
                        "Authorized source path."
                    } else {
                        "Session-bound reference from inspect."
                    },
                )
                put("type", "string")
                put("minLength", 1)
                put("maxLength", 4096)
            }
            if (operation != "inspect") put("page", inputInteger("PDF only: 1-based page (default 1)."))
            if (operation == "read") {
                put("offset", inputInteger("PDF only: Unicode code-point offset within the page (default 0).", 0))
                put(
                    "limit",
                    inputInteger(
                        "PDF only: maximum code points (default ${DocumentLimits.TEXT}).",
                        1,
                        DocumentLimits.TEXT,
                    ),
                )
                put("startBlock", inputInteger("DOCX only: 1-based body block (default 1)."))
                put("startSlide", inputInteger("PPT/PPTX only: 1-based slide (default 1)."))
            }
            if (operation == "view") {
                putJsonObject("imageId") {
                    put("description", "DOCX only, required: an embedded image ID from read block images.")
                    put("type", "string")
                    put("minLength", 1)
                    put("maxLength", 128)
                }
                put("region", regionSchema())
            }
        }
    }
}

private fun inputInteger(
    description: String,
    minimum: Int = 1,
    maximum: Int = Int.MAX_VALUE,
) = buildJsonObject {
    put("type", "integer")
    put("description", description)
    put("minimum", minimum)
    put("maximum", maximum)
}

private fun readingObject(
    required: List<String>,
    properties: JsonObjectBuilder.() -> Unit,
) = buildJsonObject {
    put("type", "object")
    put("additionalProperties", false)
    putJsonArray("required") { required.forEach(::add) }
    putJsonObject("properties", properties)
}

private fun readingType(type: String) = buildJsonObject { put("type", type) }

private fun readingInteger(minimum: Int) =
    buildJsonObject {
        put("type", "integer")
        put("minimum", minimum)
    }

private fun readingEnum(vararg values: String) =
    buildJsonObject {
        put("type", "string")
        putJsonArray("enum") { values.forEach(::add) }
    }

private fun readingArray(
    items: JsonObject,
    maximum: Int,
) = buildJsonObject {
    put("type", "array")
    put("items", items)
    put("maxItems", maximum)
}

private fun blockSchema() =
    readingObject(listOf("location", "kind", "text", "truncated", "images")) {
        put("location", readingType("string"))
        put("kind", readingEnum("paragraph", "tableRow"))
        put("text", readingType("string"))
        put("truncated", readingType("boolean"))
        put("images", readingArray(readingType("string"), 16))
        put("style", readingType("string"))
        listOf("table", "row").forEach { put(it, readingInteger(1)) }
        val cell =
            readingObject(listOf("column", "text")) {
                put("column", readingInteger(1))
                put("text", readingType("string"))
            }
        put("cells", readingArray(cell, 256))
    }

private fun slideSchema() =
    readingObject(listOf("slide", "text")) {
        put("slide", readingInteger(1))
        put("text", readingType("string"))
        put("notes", readingType("string"))
        put("truncated", readingType("boolean"))
    }

private fun regionSchema() =
    buildJsonObject {
        put("description", "PDF only: normalized [left, top, right, bottom] with left < right and top < bottom.")
        put("type", "array")
        put("minItems", 4)
        put("maxItems", 4)
        putJsonObject("items") {
            put("type", "number")
            put("minimum", 0)
            put("maximum", 1)
        }
    }
