package com.hilex.extensions.mcp

import com.hilex.core.model.ToolMediaOmission
import com.hilex.core.model.VisualArtifact
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolVisualPreparation
import com.hilex.tools.framework.VisualPreparationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.MessageDigest

/** Host callbacks only. Remote URIs and names never select a file or trigger a resource read. */
internal data class CapturedMcpResult(
    val output: JsonObject,
    val visuals: List<VisualArtifact>,
    val omissions: Set<ToolMediaOmission>,
)

class McpResultMedia(
    private val publish: ((ExecutableToolCall, McpResourceBlob, Int) -> JsonObject)? = null,
    private val prepareImage: ToolVisualPreparation? = null,
) {
    internal fun capture(
        call: ExecutableToolCall,
        result: McpToolResult,
    ): CapturedMcpResult {
        val visuals = mutableListOf<VisualArtifact>()
        val omissions = mutableSetOf<ToolMediaOmission>()
        val output =
            buildJsonObject {
                put("isError", result.isError)
                put(
                    "blocks",
                    buildJsonArray {
                        result.blocks.forEachIndexed { index, block ->
                            add(
                                block.toJson { kind, uri, type, bytes ->
                                    val hash =
                                        MessageDigest
                                            .getInstance(
                                                "SHA-256",
                                            ).digest(bytes)
                                            .joinToString("") { "%02x".format(it) }
                                    val blob = McpResourceBlob(uri.orEmpty(), type, bytes, hash)
                                    capturedBlock(call, index, kind, blob, visuals, omissions)
                                },
                            )
                        }
                    },
                )
                result.structuredContent?.let { put("structuredContent", it) }
            }
        return CapturedMcpResult(output, visuals, omissions)
    }

    private fun capturedBlock(
        call: ExecutableToolCall,
        index: Int,
        kind: String,
        blob: McpResourceBlob,
        visuals: MutableList<VisualArtifact>,
        omissions: MutableSet<ToolMediaOmission>,
    ): JsonObject =
        buildJsonObject {
            put("sizeBytes", blob.bytes.size)
            put("sha256", blob.contentHash)
            val saved = localCapture { publish?.invoke(call, blob, index) }
            if (saved != null) put("artifact", saved)
            val reason =
                when {
                    saved?.get("status")?.jsonPrimitive?.content != "REGISTERED" -> {
                        ToolMediaOmission.ARTIFACT_UNAVAILABLE
                    }

                    kind == "audio" -> {
                        ToolMediaOmission.AUDIO_NOT_SUPPORTED
                    }

                    kind != "image" -> {
                        ToolMediaOmission.BLOB_NOT_INLINE
                    }

                    blob.mimeType != saved["mediaType"]?.jsonPrimitive?.content -> {
                        ToolMediaOmission.MIME_MISMATCH
                    }

                    else -> {
                        val image =
                            localCapture {
                                val path = saved.getValue("path").jsonPrimitive.content
                                prepareImage?.prepare(call, path, blob.contentHash)
                            }
                        if (image != null) {
                            visuals.add(image)
                            put("visualArtifact", image.toJson())
                            null
                        } else {
                            ToolMediaOmission.IMAGE_UNAVAILABLE
                        }
                    }
                }
            reason?.let {
                omissions.add(it)
                put("omissionReason", it.name)
            }
        }
}

// A local storage/decode failure omits that block, not the rest of a received remote result.
@Suppress("TooGenericExceptionCaught")
private inline fun <T> localCapture(capture: () -> T?): T? =
    try {
        capture()
    } catch (cancel: java.util.concurrent.CancellationException) {
        throw cancel
    } catch (interrupted: InterruptedException) {
        throw interrupted
    } catch (failed: VisualPreparationException) {
        if (failed.code == "CANCELLED" || failed.code == "PREPARATION_DEADLINE") {
            throw java.util.concurrent
                .CancellationException(failed.code)
                .also { it.initCause(failed) }
        }
        null
    } catch (_: Exception) {
        null
    }

private fun VisualArtifact.toJson() =
    buildJsonObject {
        put("artifactId", artifactId)
        put("sha256", sha256)
        put("mediaType", mediaType)
        put("sizeBytes", sizeBytes)
        put("width", width)
        put("height", height)
    }

private fun McpResultBlock.toJson(capture: (String, String?, String?, ByteArray) -> JsonObject): JsonObject =
    buildJsonObject {
        when (this@toJson) {
            is McpResultBlock.Text -> {
                put("kind", "text")
                put("text", text)
            }

            is McpResultBlock.Image -> {
                put("kind", "image")
                put("mimeType", mimeType)
                capture("image", null, mimeType, bytes).forEach { (key, value) -> put(key, value) }
            }

            is McpResultBlock.Audio -> {
                put("kind", "audio")
                put("mimeType", mimeType)
                capture("audio", null, mimeType, bytes).forEach { (key, value) -> put(key, value) }
            }

            is McpResultBlock.ResourceLink -> {
                linkContent().forEach { (key, value) -> put(key, value) }
            }

            is McpResultBlock.EmbeddedText -> {
                put("kind", "embedded_text")
                put("uri", uri)
                mimeType?.let { put("mimeType", it) }
                put("text", text)
            }

            is McpResultBlock.EmbeddedBlob -> {
                put("kind", "embedded_blob")
                put("uri", uri)
                mimeType?.let { put("mimeType", it) }
                capture("embedded_blob", uri, mimeType, bytes).forEach { (key, value) -> put(key, value) }
            }
        }
    }

private fun McpResultBlock.ResourceLink.linkContent() =
    buildJsonObject {
        put("kind", "resource_link")
        put("uri", uri)
        put("name", name)
        title?.let { put("title", it) }
        description?.let { put("description", it) }
        mimeType?.let { put("mimeType", it) }
        size?.let { put("size", it) }
    }
