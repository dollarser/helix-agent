package com.hilex.provider.openai.responses

import com.hilex.core.model.AssistantToolCall
import com.hilex.core.model.ModelErrorCode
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

class ResponsesToolNamesTest {
    @Test fun namesAreLegalUniqueAndReversibleIncludingLiteralAliases() {
        val names =
            listOf(
                "files_read",
                "files_read_extra",
                "files-read",
                "helix_tool_0",
                "mcp_server_tool",
                "a".repeat(64),
            )
        val mapping = ProviderToolNames(request(names))
        val encoded = names.map(mapping::encode)
        assertTrue(encoded.all { Regex("[a-zA-Z0-9_-]{1,64}").matches(it) })
        assertEquals(names.size, encoded.toSet().size)
        assertEquals(names, encoded.map(mapping::decode))
        assertEquals("files_read", mapping.encode("files_read"))
        assertEquals("helix_tool_0", mapping.encode("helix_tool_0"))
        assertEquals(null, mapping.decode("unknown"))
        assertEquals(encoded, names.map(ProviderToolNames(request(names.reversed()))::encode))
    }

    @Test fun schemaAndHistoricalCallsUseSameNamesAndStreamRestoresDomainIdentity() {
        val historical = AssistantToolCall(ToolCallId("previous"), ToolName("files_read"), "{}")
        val request =
            request(listOf("files_read", "files_read_extra")).copy(
                messages =
                    listOf(
                        ModelMessage(ModelRole.ASSISTANT, "", toolCalls = listOf(historical)),
                        ModelMessage(ModelRole.TOOL, "ok", toolCallId = historical.id, toolName = historical.name),
                    ),
            )
        val wire = FakeWire(WireResponse(200, emptyMap(), FakeBody(toolCallStream("files_read"))))
        val events = runBlocking { provider(wire).stream(request).toList() }
        val json = Json.parseToJsonElement(requireNotNull(wire.requests.single().body).decodeToString()).jsonObject
        val alias =
            json
                .getValue("tools")
                .jsonArray[0]
                .jsonObject
                .getValue("name")
                .jsonPrimitive.content
        assertEquals("files_read", alias)
        assertEquals(
            alias,
            json
                .getValue("input")
                .jsonArray[0]
                .jsonObject
                .getValue("name")
                .jsonPrimitive.content,
        )
        assertEquals(
            "previous",
            json
                .getValue("input")
                .jsonArray[1]
                .jsonObject
                .getValue("call_id")
                .jsonPrimitive.content,
        )
        assertTrue(events.last() is ModelEvent.Completed)
        val event = events.filterIsInstance<ModelEvent.ToolCallStarted>().single()
        assertEquals("files_read", event.name)
    }

    @Test fun historicalOnlyToolsAreEncodedAndIndependentRequestsDoNotLeakNames() {
        val first = request(listOf("files_read"))
        val second = request(listOf("browser_click"))
        val wire = FakeWire(WireResponse(200, emptyMap(), FakeBody(toolCallStream("files_read"))))
        val provider = provider(wire)
        val accepted = runBlocking { provider.stream(first).toList() }
        val rejected = runBlocking { provider.stream(second).toList() }
        assertEquals("files_read", accepted.filterIsInstance<ModelEvent.ToolCallStarted>().single().name)
        assertEquals(ModelErrorCode.PROTOCOL, (rejected.single() as ModelEvent.Error).code)
        val historyOnly =
            first.copy(
                tools = emptyList(),
                messages =
                    listOf(
                        ModelMessage(
                            ModelRole.ASSISTANT,
                            "",
                            toolCalls = listOf(AssistantToolCall(ToolCallId("old"), ToolName("mcp_old_tool"), "{}")),
                        ),
                        ModelMessage(
                            ModelRole.TOOL,
                            "old result",
                            toolCallId = ToolCallId("old"),
                            toolName = ToolName("mcp_old_tool"),
                        ),
                    ),
            )
        val map = ProviderToolNames(historyOnly)
        assertEquals(null, map.decode(map.encode("mcp_old_tool")))
        runBlocking { provider.stream(historyOnly).toList() }
        val json = Json.parseToJsonElement(requireNotNull(wire.requests.last().body).decodeToString()).jsonObject
        assertEquals(
            map.encode("mcp_old_tool"),
            json
                .getValue("input")
                .jsonArray[0]
                .jsonObject
                .getValue("name")
                .jsonPrimitive.content,
        )
    }

    @Test fun unknownCanonicalAndHistoricalOnlyNamesFailClosedAcrossByteChunks() {
        val old = AssistantToolCall(ToolCallId("old"), ToolName("mcp_retired_tool"), "{}")
        val request =
            request(listOf("files_read")).copy(
                messages =
                    listOf(
                        ModelMessage(ModelRole.ASSISTANT, "", toolCalls = listOf(old)),
                        ModelMessage(ModelRole.TOOL, "ok", toolCallId = old.id, toolName = old.name),
                    ),
            )
        val map = ProviderToolNames(request)
        for (name in listOf("unknown", "files.read", "helix_tool_999", map.encode(old.name.value), "a".repeat(65))) {
            val events = decode(request, name)
            val error = events.single() as ModelEvent.Error
            assertEquals(ModelErrorCode.PROTOCOL, error.code)
            assertEquals(false, error.retryable)
        }
        val events = decode(request, map.encode("files_read"))
        assertTrue(events.last() is ModelEvent.Completed)
        assertEquals("files_read", events.filterIsInstance<ModelEvent.ToolCallStarted>().single().name)
    }

    private fun decode(
        request: ModelRequest,
        name: String,
    ): List<ModelEvent> {
        val wire = FakeWire(WireResponse(200, emptyMap(), FakeBody(toolCallStream(name), 1)))
        return runBlocking { provider(wire).stream(request).toList() }
    }

    private fun request(names: List<String>) =
        ModelRequest(
            model = "synthetic",
            messages = listOf(ModelMessage(ModelRole.USER, "test")),
            tools = names.map { ModelToolSchema(ToolName(it), "test", """{"type":"object","properties":{}}""") },
        )

    private fun toolCallStream(name: String): ByteArray =
        (
            "event: response.output_item.added\n" +
                "data: {\"output_index\":0,\"item\":{\"type\":\"function_call\"," +
                "\"call_id\":\"call1\",\"name\":\"$name\"}}\n\n" +
                "event: response.function_call_arguments.done\ndata: {\"output_index\":0,\"arguments\":\"{}\"}\n\n" +
                "event: response.completed\ndata: {\"response\":{\"status\":\"completed\"}}\n\n"
        ).toByteArray()
}
