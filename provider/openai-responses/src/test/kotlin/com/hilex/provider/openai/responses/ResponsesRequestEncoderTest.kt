package com.hilex.provider.openai.responses

import com.hilex.core.model.ArtifactRef
import com.hilex.core.model.AssistantToolCall
import com.hilex.core.model.ImageReference
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ModelToolSchema
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.ToolName
import com.hilex.provider.api.ProviderToolNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Test

class ResponsesRequestEncoderTest {
    @Test fun decimalSchemaAndHistoryNumbersSurviveWireEncodingExactly() {
        val schema =
            """{"type":"object","properties":{"value":{"type":"number"""" +
                ""","default":0.123456789012345678901""" +
                ""","minimum":-1.25e-3,"enum":[1e400,9223372036854775808]}}}"""
        val arguments = """{"value":0.123456789012345678901,"nested":[-1.25e-3,1e400,9223372036854775808]}"""
        val request =
            ModelRequest(
                model = "fixture",
                messages =
                    listOf(
                        ModelMessage(ModelRole.USER, "sample"),
                        ModelMessage(
                            ModelRole.ASSISTANT,
                            "",
                            toolCalls = listOf(AssistantToolCall(ToolCallId("call"), ToolName("sample"), arguments)),
                        ),
                        ModelMessage(
                            ModelRole.TOOL,
                            "done",
                            toolCallId = ToolCallId("call"),
                            toolName = ToolName("sample"),
                        ),
                    ),
                tools = listOf(ModelToolSchema(ToolName("sample"), "sample", schema)),
            )
        val body = parsed(encoder.encode(request))
        assertEquals(
            schema,
            body["tools"]!!
                .jsonArray
                .single()
                .jsonObject["parameters"]
                .toString(),
        )
        assertEquals(
            arguments,
            body["input"]!!
                .jsonArray[1]
                .jsonObject["arguments"]!!
                .jsonPrimitive.content,
        )
    }

    @Test fun functionToolsPreserveOptionalParametersWithoutServerStrictNormalization() {
        val schemas =
            listOf(
                """{"type":"object","properties":{"cursor":{"type":"string","minLength":1}},
                    "required":[],"additionalProperties":false}""",
                """{"type":"object","properties":{"target":{"type":"string"},"options":{"type":"object",
                    "properties":{"cursor":{"type":"string"}},"required":[],"additionalProperties":false}},
                    "required":["target"],"additionalProperties":false}""",
            )
        val request =
            ModelRequest(
                model = "fixture",
                messages = listOf(ModelMessage(ModelRole.USER, "List the first page")),
                tools =
                    schemas.mapIndexed { index, schema ->
                        ModelToolSchema(ToolName("sample$index"), "sample", schema)
                    },
                nativeWebSearch = true,
            )
        val tools = parsed(ResponsesRequestEncoder(resolver, true).encode(request))["tools"]!!.jsonArray
        assertEquals(parsed("""{"type":"web_search"}"""), tools.first())
        schemas.forEachIndexed { index, schema ->
            val tool = tools[index + 1].jsonObject
            assertEquals(JsonPrimitive(false), tool["strict"])
            assertEquals(parsed(schema), tool["parameters"])
        }
        val compatibilityTools = parsed(encoder.encode(request.copy(nativeWebSearch = false)))["tools"]!!.jsonArray
        assertEquals(tools.drop(1), compatibilityTools.toList())
    }

    private val resolver =
        ImageResolver { image ->
            when (image.ref.value) {
                "art.url" -> ImagePayload.Url("https://images.example.com/a.png")
                else -> ImagePayload.Base64("aW1hZ2U=")
            }
        }

    private val encoder = ResponsesRequestEncoder(resolver)

    private fun parsed(body: String): JsonObject = Json.parseToJsonElement(body).jsonObject

    private fun str(
        obj: JsonObject,
        key: String,
    ): String = obj[key]?.jsonPrimitive?.content ?: error("missing $key")

    private fun fullRequest(): ModelRequest =
        ModelRequest(
            model = "gpt-test",
            messages =
                listOf(
                    ModelMessage(ModelRole.SYSTEM, "be concise"),
                    ModelMessage(
                        ModelRole.USER,
                        "look",
                        images =
                            listOf(
                                ImageReference(ArtifactRef("art.data"), "image/png"),
                                ImageReference(ArtifactRef("art.url"), "image/jpeg"),
                            ),
                    ),
                    ModelMessage(ModelRole.ASSISTANT, "ok"),
                    ModelMessage(
                        ModelRole.TOOL,
                        "result",
                        toolCallId = ToolCallId("call_1"),
                        toolName = ToolName("read"),
                    ),
                ),
            tools =
                listOf(
                    ModelToolSchema(
                        ToolName("read"),
                        "read a file",
                        """{"type":"object","properties":{"path":{"type":"string"}}}""",
                    ),
                ),
            temperature = 0.5,
            maxOutputTokens = 100,
            seed = 7,
            stopSequences = listOf("END"),
            reasoning = ReasoningEffort.HIGH,
        )

    private fun input(body: JsonObject): JsonArray = body["input"]?.jsonArray ?: error("missing input")

    private fun assertEnvelope(body: JsonObject) {
        assertEquals("gpt-test", str(body, "model"))
        assertEquals(true, body["stream"]?.jsonPrimitive?.boolean)
        assertEquals(4, input(body).size)
    }

    private fun assertSystemItem(item: JsonObject) {
        assertEquals("message", str(item, "type"))
        assertEquals("system", str(item, "role"))
        val content = item["content"]?.jsonArray ?: error("missing content")
        assertEquals("input_text", str(content[0].jsonObject, "type"))
        assertEquals("be concise", str(content[0].jsonObject, "text"))
    }

    private fun assertUserItem(item: JsonObject) {
        val content = item["content"]?.jsonArray ?: error("missing user content")
        assertEquals(3, content.size)
        assertEquals("input_text", str(content[0].jsonObject, "type"))
        assertEquals("input_image", str(content[1].jsonObject, "type"))
        assertEquals("data:image/png;base64,aW1hZ2U=", str(content[1].jsonObject, "image_url"))
        assertEquals("input_image", str(content[2].jsonObject, "type"))
        assertEquals("https://images.example.com/a.png", str(content[2].jsonObject, "image_url"))
    }

    private fun assertAssistantItem(item: JsonObject) {
        val part = item["content"]?.jsonArray?.get(0)?.jsonObject ?: error("no assistant content")
        assertEquals("output_text", str(part, "type"))
    }

    private fun assertToolItem(item: JsonObject) {
        assertEquals("function_call_output", str(item, "type"))
        assertEquals("call_1", str(item, "call_id"))
        assertEquals("result", str(item, "output"))
    }

    private fun assertToolsSection(body: JsonObject) {
        val tools = body["tools"]?.jsonArray ?: error("missing tools")
        assertEquals(1, tools.size)
        val tool = tools[0].jsonObject
        assertEquals("function", str(tool, "type"))
        assertEquals("read", str(tool, "name"))
        assertEquals("read a file", str(tool, "description"))
        val parameters = tool["parameters"]?.jsonObject ?: error("missing parameters")
        assertEquals("object", str(parameters, "type"))
    }

    private fun assertSamplingSection(body: JsonObject) {
        assertEquals(0.5, body["temperature"]?.jsonPrimitive?.double)
        assertEquals(100L, body["max_output_tokens"]?.jsonPrimitive?.long)
        assertEquals(7L, body["seed"]?.jsonPrimitive?.long)
        val stop = body["stop"]?.jsonArray ?: error("missing stop")
        assertEquals(1, stop.size)
        assertEquals("END", stop[0].jsonPrimitive.content)
        val reasoning = body["reasoning"]?.jsonObject ?: error("missing reasoning")
        assertEquals("high", str(reasoning, "effort"))
    }

    @Test
    fun encodesFullRequest() {
        val body = parsed(encoder.encode(fullRequest()))
        assertEnvelope(body)
        val items = input(body)
        assertSystemItem(items[0].jsonObject)
        assertUserItem(items[1].jsonObject)
        assertAssistantItem(items[2].jsonObject)
        assertToolItem(items[3].jsonObject)
        assertToolsSection(body)
        assertSamplingSection(body)
    }

    @Test
    fun omitsOptionalFieldsWhenAbsent() {
        val request =
            ModelRequest(
                model = "m",
                messages = listOf(ModelMessage(ModelRole.USER, "hi")),
            )
        val body = parsed(encoder.encode(request))
        assertEquals(null, body["temperature"])
        assertEquals(null, body["max_output_tokens"])
        assertEquals(null, body["seed"])
        assertEquals(null, body["stop"])
        assertEquals(null, body["reasoning"])
        assertEquals(null, body["tools"])
        val input = body["input"]?.jsonArray ?: error("missing input")
        assertEquals("user", str(input[0].jsonObject, "role"))
        val content = input[0].jsonObject["content"]?.jsonArray ?: error("missing content")
        assertEquals(1, content.size)
    }

    @Test
    fun reasoningOffOmitsReasoningBlock() {
        val body =
            parsed(
                encoder.encode(
                    ModelRequest(
                        model = "m",
                        messages = listOf(ModelMessage(ModelRole.USER, "hi")),
                        reasoning = ReasoningEffort.OFF,
                    ),
                ),
            )
        assertEquals(null, body["reasoning"])
    }

    @Test
    fun inputOrderIsPreserved() {
        val request =
            ModelRequest(
                model = "m",
                messages =
                    listOf(
                        ModelMessage(ModelRole.SYSTEM, "s"),
                        ModelMessage(ModelRole.USER, "u1"),
                        ModelMessage(ModelRole.ASSISTANT, "a"),
                        ModelMessage(ModelRole.USER, "u2"),
                    ),
            )
        val input = parsed(encoder.encode(request))["input"]?.jsonArray ?: error("missing input")
        val roles =
            input.map { item ->
                val obj = item.jsonObject
                if (str(obj, "type") == "function_call_output") "tool" else str(obj, "role")
            }
        assertEquals(listOf("system", "user", "assistant", "user"), roles)
        val texts =
            input.map { item ->
                item.jsonObject["content"]
                    ?.jsonArray
                    ?.firstOrNull()
                    ?.jsonObject
                    ?.get("text")
                    ?.jsonPrimitive
                    ?.content
            }
        assertEquals(listOf("s", "u1", "a", "u2"), texts)
    }

    @Test
    fun toolSchemaIsEmbeddedVerbatim() {
        val schema =
            """{"type":"object","required":["rows"],"properties":{"rows":{"type":"array","items":{"type":"object",
                "properties":{"pattern":{"type":"string"},"additionalProperties":{"type":"boolean"}},
                "required":["pattern"],"additionalProperties":false}}}}"""
        val request =
            ModelRequest(
                model = "m",
                messages = listOf(ModelMessage(ModelRole.USER, "hi")),
                tools = listOf(ModelToolSchema(ToolName("t_a"), "d", schema)),
            )
        val tool = parsed(encoder.encode(request))["tools"]?.jsonArray?.get(0)?.jsonObject ?: error("no tool")
        val parameters = tool["parameters"]?.jsonObject ?: error("no parameters")
        // The canonical schema text round-trips structurally (same object shape).
        assertEquals(
            parsed(schema),
            parameters,
        )
        assertEquals(ProviderToolNames(request).encode("t_a"), str(tool, "name"))
    }

    @Test
    fun unresolvedImageFailsClosed() {
        val throwing =
            ImageResolver {
                throw IllegalArgumentException("content store miss")
            }
        val request =
            ModelRequest(
                model = "m",
                messages =
                    listOf(
                        ModelMessage(
                            ModelRole.USER,
                            "look",
                            images = listOf(ImageReference(ArtifactRef("art.gone"), "image/png")),
                        ),
                    ),
            )
        val ex =
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                ResponsesRequestEncoder(throwing).encode(request)
            }
        assertEquals("content store miss", ex.message)
    }

    @Test
    fun imageUrlWithControlCharacterIsRejected() {
        val badUrl =
            ImageResolver { ImagePayload.Url("https://x\u0001example.com/a.png") }
        val request =
            ModelRequest(
                model = "m",
                messages =
                    listOf(
                        ModelMessage(
                            ModelRole.USER,
                            "look",
                            images = listOf(ImageReference(ArtifactRef("art.u"), "image/png")),
                        ),
                    ),
            )
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            ResponsesRequestEncoder(badUrl).encode(request)
        }
    }

    @Test
    fun assistantToolCallStepBecomesFunctionCallItems() {
        val step =
            ModelMessage(
                role = ModelRole.ASSISTANT,
                text = "checking",
                toolCalls =
                    listOf(
                        AssistantToolCall(
                            ToolCallId("call_a1"),
                            ToolName("time_now"),
                            "{\"tz\":\"UTC\"}",
                        ),
                    ),
            )
        val request =
            ModelRequest(
                model = "m",
                messages =
                    listOf(
                        ModelMessage(ModelRole.USER, "now?"),
                        step,
                        ModelMessage(
                            ModelRole.TOOL,
                            "1700000000",
                            emptyList(),
                            ToolCallId("call_a1"),
                            ToolName("time_now"),
                        ),
                    ),
            )
        val items = input(parsed(encoder.encode(request)))
        // The assistant step expands to: message item + function_call items, then the
        // function_call_output answering by call id.
        assertEquals(4, items.size)
        val assistantMsg = items[1].jsonObject
        assertEquals("message", assistantMsg["type"]?.jsonPrimitive?.content)
        assertEquals("assistant", assistantMsg["role"]?.jsonPrimitive?.content)
        val fn = items[2].jsonObject
        assertEquals("function_call", fn["type"]?.jsonPrimitive?.content)
        assertEquals("call_a1", fn["call_id"]?.jsonPrimitive?.content)
        assertEquals(ProviderToolNames(request).encode("time_now"), fn["name"]?.jsonPrimitive?.content)
        assertEquals("{\"tz\":\"UTC\"}", fn["arguments"]?.jsonPrimitive?.content)
        val out = items[3].jsonObject
        assertEquals("function_call_output", out["type"]?.jsonPrimitive?.content)
        assertEquals("call_a1", out["call_id"]?.jsonPrimitive?.content)
    }

    @Test
    fun toolResultsThenUserTailPreservesItemOrderAndCallPairing() {
        val step =
            ModelMessage(
                role = ModelRole.ASSISTANT,
                text = "checking",
                toolCalls =
                    listOf(
                        AssistantToolCall(ToolCallId("call_a1"), ToolName("time_now"), "{\"tz\":\"UTC\"}"),
                        AssistantToolCall(ToolCallId("call_b2"), ToolName("file_read"), "{\"path\":\"a.txt\"}"),
                    ),
            )
        val request =
            ModelRequest(
                model = "m",
                messages =
                    listOf(
                        ModelMessage(ModelRole.USER, "now?"),
                        step,
                        ModelMessage(
                            ModelRole.TOOL,
                            "1700000000",
                            toolCallId = ToolCallId("call_a1"),
                            toolName = ToolName("time_now"),
                        ),
                        ModelMessage(
                            ModelRole.TOOL,
                            "content",
                            toolCallId = ToolCallId("call_b2"),
                            toolName = ToolName("file_read"),
                        ),
                        ModelMessage(
                            ModelRole.USER,
                            "Follow up",
                            images = listOf(ImageReference(ArtifactRef("art.data"), "image/png")),
                        ),
                    ),
            )
        val items = input(parsed(encoder.encode(request)))
        assertEquals(
            listOf(
                "message",
                "message",
                "function_call",
                "function_call",
                "function_call_output",
                "function_call_output",
                "message",
            ),
            items.map { str(it.jsonObject, "type") },
        )
        assertEquals(listOf("call_a1", "call_b2"), items.slice(2..3).map { str(it.jsonObject, "call_id") })
        assertEquals(listOf("call_a1", "call_b2"), items.slice(4..5).map { str(it.jsonObject, "call_id") })
        val tail = items[6].jsonObject
        assertEquals("user", str(tail, "role"))
        val content = tail["content"]!!.jsonArray
        assertEquals(listOf("input_text", "input_image"), content.map { str(it.jsonObject, "type") })
        assertEquals("Follow up", str(content[0].jsonObject, "text"))
        assertEquals("data:image/png;base64,aW1hZ2U=", str(content[1].jsonObject, "image_url"))
    }

    @Test fun hostBindingIdentityNeverLeaksOntoProviderWire() {
        val request =
            ModelRequest(
                model = "model-test",
                messages = listOf(ModelMessage(ModelRole.USER, "read")),
                tools = listOf(ModelToolSchema(ToolName("read"), "read", """{"type":"object"}""")),
                maxOutputTokens = 128,
            )
        val bound =
            request.copy(
                tools =
                    request.tools.map { schema ->
                        schema.copy(
                            bindingRef =
                                com.hilex.core.model.ToolBindingRef(
                                    schema.name,
                                    com.hilex.core.model
                                        .ToolVersion(1),
                                    "a".repeat(64),
                                    "private-owner",
                                    "implementation-revision",
                                    "incarnation",
                                ),
                        )
                    },
            )
        assertEquals(encoder.encode(request), encoder.encode(bound))
    }
}
