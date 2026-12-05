package com.hilex.extensions.mcp

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.ToolMediaOmission
import com.hilex.core.model.VisualArtifact
import com.hilex.tools.framework.ExecutableToolCall
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant

class McpResultMediaTest {
    private val call =
        ExecutableToolCall(
            "local",
            "mcp_test",
            "1",
            buildJsonObject {
            },
            ExecutionTargetType.LOCAL_ANDROID,
            Instant.MAX,
            NoCancellation,
            "session",
            "turn",
        )
    private val bytes = "opaque-content".toByteArray()

    @Test fun mixedFailurePreservesOrderedBlocksStructuredNamesAndOnlyHostCreatedVisuals() {
        val published = mutableListOf<Int>()
        val media = fixtureMedia(published)
        val structured =
            buildJsonObject {
                put("connectionClosed", "business value")
                put("visualArtifact", "not authority")
            }
        val captured = media.capture(call, McpToolResult(true, mixedBlocks(), structured))
        val output = captured.output
        assertEquals(setOf("isError", "blocks", "structuredContent"), output.keys)
        assertEquals("true", output.getValue("isError").jsonPrimitive.content)
        assertEquals(structured, output["structuredContent"])
        val ordered = output.getValue("blocks").jsonArray.map { it.jsonObject }
        assertEquals(
            listOf(
                "text",
                "image",
                "resource_link",
                "audio",
                "embedded_blob",
                "image",
                "image",
                "image",
            ),
            ordered.map {
                it.getValue("kind").jsonPrimitive.content
            },
        )
        assertEquals(listOf(1, 3, 4, 5, 6, 7), published)
        assertEquals(listOf("fixture-1", "fixture-6"), captured.visuals.map { it.artifactId })
        assertEquals(
            setOf(
                ToolMediaOmission.ARTIFACT_UNAVAILABLE,
                ToolMediaOmission.AUDIO_NOT_SUPPORTED,
                ToolMediaOmission.BLOB_NOT_INLINE,
                ToolMediaOmission.MIME_MISMATCH,
            ),
            captured.omissions,
        )
        assertFalse(
            output.toString().contains(
                java.util.Base64
                    .getEncoder()
                    .encodeToString(bytes),
            ),
        )
        assertFalse(ordered.any { "data" in it })
    }

    private fun mixedBlocks() =
        listOf(
            McpResultBlock.Text("Fix the request"),
            McpResultBlock.Image("image/png", bytes),
            McpResultBlock.ResourceLink("https://fixture.invalid", "remote", null, null, null, null),
            McpResultBlock.Audio("audio/wav", bytes),
            McpResultBlock.EmbeddedBlob("file:///untrusted", "application/octet-stream", bytes),
            McpResultBlock.Image("image/png", bytes),
            McpResultBlock.Image("image/png", bytes),
            McpResultBlock.Image("image/png", bytes),
        )

    private fun fixtureMedia(published: MutableList<Int>) =
        McpResultMedia(
            publish = { original, blob, index ->
                assertEquals(call, original)
                assertArrayEquals(bytes, blob.bytes)
                published.add(index)
                if (index == 5) throw java.io.IOException("fixture write failure")
                buildJsonObject {
                    put("status", "REGISTERED")
                    put("path", "fixture-$index")
                    put("mediaType", if (index == 7) "text/plain" else blob.mimeType!!)
                }
            },
            prepareImage = {
                _,
                path,
                hash,
                ->
                VisualArtifact(path, hash!!, "image/png", bytes.size.toLong(), 2, 2)
            },
        )

    @Test fun structuredAndOrderedBlockBytesShareTheOriginalCaptureLimit() {
        val structured = buildJsonObject { put("business", "value") }
        val result =
            io.modelcontextprotocol.kotlin.sdk.types.CallToolResult(
                content =
                    listOf(
                        io.modelcontextprotocol.kotlin.sdk.types
                            .TextContent("你好"),
                    ),
                structuredContent = structured,
            )
        val total = structured.toString().toByteArray().size + 6
        assertThrows(IllegalArgumentException::class.java) {
            result.toBoundedResult(
                McpToolResultLimits(
                    maxTotalBytes =
                        total - 1,
                ),
            )
        }
        assertEquals(structured, result.toBoundedResult(McpToolResultLimits(maxTotalBytes = total)).structuredContent)
    }

    @Test fun rejectsOversizedDecodedAndNoncanonicalBinary() {
        assertArrayEquals(byteArrayOf(1), "AQ==".requireBase64Bytes("image", 1))
        assertThrows(IllegalArgumentException::class.java) { "AQID".requireBase64Bytes("image", 1) }
        assertThrows(IllegalArgumentException::class.java) { "Af==".requireBase64Bytes("image", 1) }
        assertThrows(IllegalArgumentException::class.java) { "AQ".requireBase64Bytes("image", 1) }
    }
}
