package com.hilex.extensions.documents

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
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
                "filename must be an unused .pdf leaf in scope:app:output/. Never overwrites. " +
                "Returns the verified PDF artifact and path.",
            inputSchema(includeFilenamePattern = true),
            setOf("create PDF", "export report", "convert HTML to PDF"),
        )

    // Some model services reject JVM Unicode categories when validating a function declaration.
    fun modelInputSchema() = inputSchema(includeFilenamePattern = false)

    private fun inputSchema(includeFilenamePattern: Boolean) =
        buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            put("minProperties", 2)
            put("maxProperties", 2)
            putJsonObject("properties") {
                putJsonObject("html") {
                    put("type", "string")
                    put("minLength", 1)
                    put("maxLength", HTML_BYTES)
                }
                putJsonObject("path") {
                    put("type", "string")
                    put("minLength", 1)
                    put("maxLength", 4096)
                }
                putJsonObject("filename") {
                    put("type", "string")
                    put("maxLength", 100)
                    if (includeFilenamePattern) put("pattern", FILENAME_PATTERN)
                }
            }
            putJsonArray("required") { add("filename") }
        }
}

internal fun documentExportDescriptor(
    name: String,
    description: String,
    input: kotlinx.serialization.json.JsonObject,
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
)
