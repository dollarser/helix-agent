package com.hilex.provider.anthropic

import com.hilex.core.model.AssistantToolCall
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ModelToolSchema
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.ToolName
import com.hilex.provider.api.ProviderToolNames
import com.hilex.provider.api.wire.WireResponse
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnthropicToolNamesTest {
    @Test fun declarationsAndHistorySharePortableNamesWithoutAuthorizingRetiredTools() {
        val retired = AssistantToolCall(ToolCallId("old"), ToolName("mcp_retired_tool"), "{}")
        val request =
            request().copy(
                messages =
                    listOf(
                        ModelMessage(ModelRole.USER, "test"),
                        ModelMessage(ModelRole.ASSISTANT, "", toolCalls = listOf(retired)),
                        ModelMessage(ModelRole.TOOL, "ok", toolCallId = retired.id, toolName = retired.name),
                    ),
            )
        val names = ProviderToolNames(request)
        val wire = FakeWire(WireResponse(200, emptyMap(), FakeBody(toolCallStream(names.encode(retired.name.value)))))
        val events = runBlocking { provider(wire).stream(request).toList() }
        val body = Json.parseToJsonElement(requireNotNull(wire.requests.single().body).decodeToString()).jsonObject
        assertEquals(
            names.encode("tools_search"),
            body
                .getValue("tools")
                .jsonArray
                .first()
                .jsonObject
                .getValue("name")
                .jsonPrimitive.content,
        )
        val oldCall =
            body
                .getValue("messages")
                .jsonArray[1]
                .jsonObject
                .getValue("content")
                .jsonArray
                .last()
                .jsonObject
        assertEquals(names.encode(retired.name.value), oldCall.getValue("name").jsonPrimitive.content)
        assertTrue(events.single() is ModelEvent.Error)
        assertEquals(
            "tools_search",
            request.tools
                .first()
                .name.value,
        )
    }

    @Test fun byteChunkedCallsDecodeCanonicalNamesAndRejectUnknownTools() {
        val request = request()
        val names = ProviderToolNames(request)
        for (size in listOf(1, 3, 64, 4096)) {
            val events = decode(request, names.encode("tools_search"), size)
            assertTrue(events.last() is ModelEvent.Completed)
            assertEquals("tools_search", events.filterIsInstance<ModelEvent.ToolCallStarted>().single().name)
        }
        for (name in listOf("tools.search", "unknown", "files_read")) {
            val events = decode(request, name, 1)
            assertTrue(events.single() is ModelEvent.Error)
        }
    }

    private fun request() =
        ModelRequest(
            model = "synthetic",
            messages = listOf(ModelMessage(ModelRole.USER, "test")),
            tools = listOf(ModelToolSchema(ToolName("tools_search"), "search", """{"type":"object"}""")),
        )

    private fun decode(
        request: ModelRequest,
        name: String,
        chunkSize: Int,
    ): List<ModelEvent> {
        val wire = FakeWire(WireResponse(200, emptyMap(), FakeBody(toolCallStream(name), chunkSize)))
        return runBlocking { provider(wire).stream(request).toList() }
    }

    private fun toolCallStream(name: String) =
        (
            "event: content_block_start\n" +
                "data: {\"type\":\"content_block_start\",\"index\":0," +
                "\"content_block\":{\"type\":\"tool_use\",\"id\":\"call1\",\"name\":\"$name\",\"input\":{}}}\n\n" +
                "event: content_block_stop\ndata: {\"type\":\"content_block_stop\",\"index\":0}\n\n" +
                "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"}}\n\n"
        ).toByteArray()
}
