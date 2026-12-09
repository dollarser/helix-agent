package com.hilex.extensions.documents

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Duration.Companion.seconds

object HtmlPdfTool {
    const val NAME = "documents_html_to_pdf"
    const val HTML_BYTES = 2 * 1024 * 1024
    const val PDF_BYTES = 20 * 1024 * 1024
    private const val FILENAME_PATTERN = "^[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N} _().-]{0,95}\\.pdf$"
    private val filenamePattern = Regex(FILENAME_PATTERN)

    fun outputLeaf(filename: String): String {
        require(filenamePattern.matches(filename)) { "Expected an unused PDF filename, not a path" }
        return filename
    }

    fun descriptor() =
        documentExportDescriptor(
            NAME,
            "Create a PDF from exactly one of inline html or a scoped UTF-8 HTML file path. " +
                "Render static report content locally, without scripts or external resources. " +
                "Omit filename to generate a new name, or supply an unused .pdf leaf in scope:app:output/. " +
                "Returns the verified PDF artifact and path.",
            inputSchema(),
            setOf("create PDF", "export report", "convert HTML to PDF"),
        )

    private fun inputSchema() =
        buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            put("minProperties", 1)
            put("maxProperties", 2)
            putJsonObject("properties") {
                putJsonObject("html") {
                    put("description", "Inline static HTML. Supply exactly one of html and path.")
                    put("type", "string")
                    put("minLength", 1)
                    put("maxLength", HTML_BYTES)
                }
                putJsonObject("path") {
                    put("description", "Authorized UTF-8 HTML file. Supply exactly one of path and html.")
                    put("type", "string")
                    put("minLength", 1)
                    put("maxLength", 4096)
                }
                putJsonObject("filename") {
                    put("description", "Unused .pdf filename in the output directory. Omit to generate a name.")
                    put("type", "string")
                    put("maxLength", 100)
                    put("pattern", FILENAME_PATTERN)
                }
            }
        }
}

internal fun documentExportDescriptor(
    name: String,
    description: String,
    input: JsonObject,
    hints: Set<String>,
    requiresArtifact: Boolean = true,
) = ToolDescriptor(
    name = ToolName(name),
    version = ToolVersion(1),
    description = description,
    inputSchema = input,
    outputSchema =
        buildJsonObject {
            val strings = listOf("path", "mediaType", "sha256")
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                for (key in strings + "artifactRef") {
                    putJsonObject(key) { put("type", "string") }
                }
                putJsonObject("size") {
                    put("type", "integer")
                    put("minimum", 1)
                    put("maximum", DocumentLimits.SOURCE_BYTES)
                }
            }
            putJsonArray("required") {
                (strings + "size").forEach(::add)
                if (requiresArtifact) add("artifactRef")
            }
        },
    operationClass = ToolOperationClass.LOCAL_MUTATION,
    timeout = 60.seconds,
    maxOutputBytes = 4096,
    requiredCapabilities = emptySet(),
    idempotency = Idempotency.NON_IDEMPOTENT,
    executionTarget = ExecutionTargetType.LOCAL_ANDROID,
    origin = DocumentTools.origin,
    discovery = ToolDiscoveryHints("documents", hints),
    discoveryCompanions =
        DocumentTools.names
            .filterNot { it == name }
            .map(::ToolName)
            .toSet(),
).withModelInputShape(fieldDescriptions = true)
