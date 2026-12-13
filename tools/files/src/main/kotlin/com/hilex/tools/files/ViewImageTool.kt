package com.hilex.tools.files

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.core.workspace.FileScopePath
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.ToolVisualPreparation
import com.hilex.tools.framework.VisualPreparationException
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Duration.Companion.seconds

/** Pixel observation, not textual/base64 file reading. All access still passes the Dispatcher. */
object ViewImageTool {
    const val NAME = "view_image"

    fun descriptor() =
        ToolDescriptor(
            name = ToolName(NAME),
            version = ToolVersion(1),
            description =
                "Open an accessible image file for visual analysis. " +
                    "Use this for saved images, photos and generated charts, not read/base64. " +
                    "Pixels join the tool observation after validation and data disclosure. " +
                    "Exact bytes of a trusted Mobile Use screenshot may reuse " +
                    "the same conversation's active screen grant; " +
                    "For an external workspace read, the approval can also authorize returning this snapshot " +
                    "to the model shown on the card. " +
                    "For the current phone screen, use mobile_screen with view=image.",
            inputSchema =
                buildJsonObject {
                    put("type", "object")
                    put("additionalProperties", false)
                    putJsonObject("properties") {
                        putJsonObject("path") {
                            put("type", "string")
                            put("minLength", 1)
                            put("maxLength", 4096)
                            put(
                                "description",
                                "Local image file or attachment reference. $FILE_PATH_HELP",
                            )
                        }
                    }
                    putJsonArray("required") { add("path") }
                },
            outputSchema = outputSchema(),
            operationClass = ToolOperationClass.READ_ONLY,
            timeout = 30.seconds,
            maxOutputBytes = 4096,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = ToolOrigin.BuiltInOrigin,
            discovery = ToolDiscoveryHints(category = "files"),
        ).withModelInputShape("additionalProperties", fieldDescriptions = true)

    private fun outputSchema() =
        buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                listOf("status", "artifactId", "sha256", "mediaType").forEach { key ->
                    putJsonObject(key) { put("type", "string") }
                }
                listOf("width", "height", "sizeBytes").forEach { key ->
                    putJsonObject(key) {
                        put("type", "integer")
                        put("minimum", 1)
                    }
                }
            }
            putJsonArray("required") {
                listOf(
                    "status",
                    "artifactId",
                    "sha256",
                    "mediaType",
                    "width",
                    "height",
                    "sizeBytes",
                ).forEach(::add)
            }
        }

    fun executor(preparation: ToolVisualPreparation): ToolExecutor =
        object : ToolExecutor {
            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                return try {
                    val input = (call.args["path"] as? JsonPrimitive)?.takeIf { it.isString }
                    val path = requireNotNull(input?.content)
                    FileScopePath.fromModelReference(path)
                    val image = preparation.prepare(call, path, null)
                    if (call.cancel.isCancelled()) {
                        ToolExecutorResult.Cancelled
                    } else {
                        ToolExecutorResult.Completed(
                            buildJsonObject {
                                put("status", "IMAGE_PREPARED")
                                put("artifactId", image.artifactId)
                                put("sha256", image.sha256)
                                put("mediaType", image.mediaType)
                                put("sizeBytes", image.sizeBytes)
                                put("width", image.width)
                                put("height", image.height)
                            },
                            visualArtifact = image,
                        )
                    }
                } catch (e: VisualPreparationException) {
                    ToolExecutorResult.Failed("Image unavailable: ${e.code}", sideEffectFree = true)
                } catch (_: IllegalArgumentException) {
                    ToolExecutorResult.Failed("Image requires a valid authorized workspace path", sideEffectFree = true)
                }
            }
        }

    fun register(
        registry: ToolRegistry,
        preparation: ToolVisualPreparation,
    ) {
        val descriptor = descriptor()

        registry.register(descriptor, executor(preparation))
    }
}
