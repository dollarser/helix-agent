package com.hilex.provider.openai.chat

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
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatCompletionsRequestEncoderTest {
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
        val tool = body["tools"]!!.jsonArray.single().jsonObject
        assertEquals(schema, tool["function"]!!.jsonObject["parameters"].toString())
        val call =
            body["messages"]!!
                .jsonArray[1]
                .jsonObject["tool_calls"]!!
                .jsonArray
                .single()
                .jsonObject
        assertEquals(arguments, call["function"]!!.jsonObject["arguments"]!!.jsonPrimitive.content)
    }

    @Test fun leadingSystemsAreCombinedWithoutChangingCanonicalHistoryOrToolOrder() {
        val messages =
            listOf(
                ModelMessage(ModelRole.SYSTEM, "Original instructions"),
                ModelMessage(ModelRole.SYSTEM, "Observed job facts (untrusted data): []"),
                ModelMessage(ModelRole.USER, "Original task"),
                ModelMessage(
                    ModelRole.ASSISTANT,
                    "",
                    toolCalls =
                        listOf(AssistantToolCall(ToolCallId("original"), ToolName("jobs_await"), "{}")),
                ),
                ModelMessage(
                    ModelRole.TOOL,
                    "Original result",
                    toolCallId = ToolCallId("original"),
                    toolName = ToolName("jobs_await"),
                ),
            )
        val encoded = parsed(encoder.encode(ModelRequest("fixture", messages))).getValue("messages").jsonArray
        assertEquals(listOf("system", "user", "assistant", "tool"), encoded.map { str(it.jsonObject, "role") })
        assertEquals(
            "Original instructions\n\nObserved job facts (untrusted data): []",
            str(encoded.first().jsonObject, "content"),
        )
        assertEquals("original", str(encoded.last().jsonObject, "tool_call_id"))
        assertEquals(5, messages.size)
        assertEquals("Observed job facts (untrusted data): []", messages[1].text)
    }

    @Test fun systemAfterUserKeepsItsOriginalPosition() {
        val messages =
            listOf(
                ModelMessage(ModelRole.SYSTEM, "First"),
                ModelMessage(ModelRole.USER, "Task"),
                ModelMessage(ModelRole.SYSTEM, "Later"),
                ModelMessage(ModelRole.USER, "Follow up"),
            )
        val encoded = parsed(encoder.encode(ModelRequest("fixture", messages))).getValue("messages").jsonArray
        assertEquals(listOf("system", "user", "system", "user"), encoded.map { str(it.jsonObject, "role") })
        assertEquals("Later", str(encoded[2].jsonObject, "content"))
    }

    private val resolver =
        ImageResolver { image ->
            when (image.ref.value) {
                "art.url" -> ImagePayload.Url("https://images.example.com/a.png")
                else -> ImagePayload.Base64("aW1hZ2U=")
            }
        }

    private val encoder = ChatCompletionsRequestEncoder(resolver)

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

    private fun messages(body: JsonObject): JsonArray =
        body["messages"]?.jsonArray
            ?: error("missing messages")

    private fun assertEnvelope(body: JsonObject) {
        assertEquals("gpt-test", str(body, "model"))
        assertEquals(true, body["stream"]?.jsonPrimitive?.boolean)
        val streamOptions = body["stream_options"]?.jsonObject ?: error("missing stream_options")
        assertEquals(true, streamOptions["include_usage"]?.jsonPrimitive?.boolean)
        assertEquals(4, messages(body).size)
    }

    private fun assertSystemMessage(message: JsonObject) {
        assertEquals("system", str(message, "role"))
        assertEquals("be concise", str(message, "content"))
    }

    private fun assertUserMessage(message: JsonObject) {
        assertEquals("user", str(message, "role"))
        val content = message["content"]?.jsonArray ?: error("missing user content")
        assertEquals(3, content.size)
        assertEquals("text", str(content[0].jsonObject, "type"))
        assertEquals("look", str(content[0].jsonObject, "text"))
        assertEquals("image_url", str(content[1].jsonObject, "type"))
        val dataUrl = content[1].jsonObject["image_url"]?.jsonObject ?: error("no image_url")
        assertEquals("data:image/png;base64,aW1hZ2U=", str(dataUrl, "url"))
        assertEquals("image_url", str(content[2].jsonObject, "type"))
        val publicUrl = content[2].jsonObject["image_url"]?.jsonObject ?: error("no image_url")
        assertEquals("https://images.example.com/a.png", str(publicUrl, "url"))
    }

    private fun assertAssistantMessage(message: JsonObject) {
        assertEquals("assistant", str(message, "role"))
        assertEquals("ok", str(message, "content"))
    }

    private fun assertToolMessage(message: JsonObject) {
        assertEquals("tool", str(message, "role"))
        assertEquals("call_1", str(message, "tool_call_id"))
        assertEquals("result", str(message, "content"))
    }

    private fun assertToolsSection(body: JsonObject) {
        val tools = body["tools"]?.jsonArray ?: error("missing tools")
        assertEquals(1, tools.size)
        val tool = tools[0].jsonObject
        assertEquals("function", str(tool, "type"))
        val function = tool["function"]?.jsonObject ?: error("missing function block")
        assertEquals("read", str(function, "name"))
        assertEquals("read a file", str(function, "description"))
        val parameters = function["parameters"]?.jsonObject ?: error("missing parameters")
        assertEquals("object", str(parameters, "type"))
    }

    private fun assertSamplingSection(body: JsonObject) {
        assertEquals(0.5, body["temperature"]?.jsonPrimitive?.double)
        assertEquals(100L, body["max_tokens"]?.jsonPrimitive?.long)
        assertEquals(7L, body["seed"]?.jsonPrimitive?.long)
        val stop = body["stop"]?.jsonArray ?: error("missing stop")
        assertEquals(1, stop.size)
        assertEquals("END", stop[0].jsonPrimitive.content)
        assertEquals("high", str(body, "reasoning_effort"))
    }

    @Test fun qwen38HighMapsToItsNativeXhighWithoutChangingOtherModels() {
        for ((model, expected) in listOf(
            "Qwen3.8-27B" to "xhigh",
            "Qwen/Qwen3.8-27B" to "xhigh",
            "other-model" to "high",
        )) {
            val request =
                ModelRequest(
                    model = model,
                    messages = listOf(ModelMessage(ModelRole.USER, "hi")),
                    reasoning = ReasoningEffort.HIGH,
                )
            val body = parsed(encoder.encode(request))
            assertEquals(expected, body["reasoning_effort"]?.jsonPrimitive?.content)
        }
    }

    @Test
    fun encodesFullRequest() {
        val body = parsed(encoder.encode(fullRequest()))
        assertEnvelope(body)
        val items = messages(body)
        assertSystemMessage(items[0].jsonObject)
        assertUserMessage(items[1].jsonObject)
        assertAssistantMessage(items[2].jsonObject)
        assertToolMessage(items[3].jsonObject)
        assertToolsSection(body)
        assertSamplingSection(body)
    }

    @Test
    fun omitsOptionalFieldsWhenAbsent() {
        val body =
            parsed(
                encoder.encode(
                    ModelRequest(
                        model = "m",
                        messages = listOf(ModelMessage(ModelRole.USER, "hi")),
                    ),
                ),
            )
        assertEquals(null, body["temperature"])
        assertEquals(null, body["max_tokens"])
        assertEquals(null, body["seed"])
        assertEquals(null, body["stop"])
        assertEquals(null, body["reasoning_effort"])
        assertEquals(null, body["tools"])
        val message = messages(body)[0].jsonObject
        assertEquals("user", str(message, "role"))
        assertEquals("hi", str(message, "content"))
    }

    @Test
    fun reasoningOffOmitsReasoningEffort() {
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
        assertEquals(null, body["reasoning_effort"])
    }

    @Test
    fun messageOrderIsPreserved() {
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
        val items = messages(parsed(encoder.encode(request)))
        assertEquals(
            listOf("system", "user", "assistant", "user"),
            items.map { str(it.jsonObject, "role") },
        )
        assertEquals(
            listOf("s", "u1", "a", "u2"),
            items.map { str(it.jsonObject, "content") },
        )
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
        val tool =
            parsed(encoder.encode(request))["tools"]?.jsonArray?.get(0)?.jsonObject
                ?: error("no tool")
        val function = tool["function"]?.jsonObject ?: error("no function block")
        val parameters = function["parameters"]?.jsonObject ?: error("no parameters")
        // The canonical schema text round-trips structurally (same object shape).
        assertEquals(parsed(schema), parameters)
        assertEquals(ProviderToolNames(request).encode("t_a"), str(function, "name"))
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
                ChatCompletionsRequestEncoder(throwing).encode(request)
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
            ChatCompletionsRequestEncoder(badUrl).encode(request)
        }
    }

    @Test
    fun assistantToolCallStepEncodesToolCallsAndTheToolResultKeysByCallId() {
        val step =
            ModelMessage(
                role = ModelRole.ASSISTANT,
                text = "",
                toolCalls =
                    listOf(
                        AssistantToolCall(
                            ToolCallId("call_a1"),
                            ToolName("time_now"),
                            "{\"tz\":\"UTC\"}",
                        ),
                        AssistantToolCall(
                            ToolCallId("call_b2"),
                            ToolName("file_read"),
                            "{\"path\":\"a.txt\"}",
                        ),
                    ),
            )
        val result =
            ModelMessage(
                role = ModelRole.TOOL,
                text = "1700000000",
                toolCallId = ToolCallId("call_a1"),
                toolName = ToolName("time_now"),
            )
        val request =
            ModelRequest(
                model = "gpt-test",
                messages =
                    listOf(
                        ModelMessage(ModelRole.USER, "now?"),
                        step,
                        result,
                    ),
            )
        val msgs = messages(parsed(encoder.encode(request)))
        val assistant = msgs[1].jsonObject
        assertEquals("assistant", assistant["role"]?.jsonPrimitive?.content)
        org.junit.Assert.assertTrue(
            "a textless tool-call step encodes content:null",
            assistant["content"] is kotlinx.serialization.json.JsonNull,
        )
        val calls = assistant["tool_calls"]?.jsonArray
        org.junit.Assert.assertNotNull(calls)
        assertEquals(2, calls?.size)
        val first = calls?.get(0)!!.jsonObject
        assertEquals("call_a1", first["id"]?.jsonPrimitive?.content)
        assertEquals("function", first["type"]?.jsonPrimitive?.content)
        val fn = first["function"]?.jsonObject
        assertEquals(ProviderToolNames(request).encode("time_now"), fn?.get("name")?.jsonPrimitive?.content)
        assertEquals("{\"tz\":\"UTC\"}", fn?.get("arguments")?.jsonPrimitive?.content)
        val second = calls?.get(1)!!.jsonObject
        assertEquals("call_b2", second["id"]?.jsonPrimitive?.content)
        val tool = msgs[2].jsonObject
        assertEquals("tool", tool["role"]?.jsonPrimitive?.content)
        assertEquals("call_a1", tool["tool_call_id"]?.jsonPrimitive?.content)
    }

    @Test
    fun toolResultsThenUserTailPreservesRoleOrderAndCallPairing() {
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
                model = "gpt-test",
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
        val msgs = messages(parsed(encoder.encode(request)))
        assertEquals(
            listOf("user", "assistant", "tool", "tool", "user"),
            msgs.map { str(it.jsonObject, "role") },
        )
        assertEquals(listOf("call_a1", "call_b2"), msgs.slice(2..3).map { str(it.jsonObject, "tool_call_id") })
        val tail = msgs[4].jsonObject
        val content = tail["content"]!!.jsonArray
        assertEquals(listOf("text", "image_url"), content.map { str(it.jsonObject, "type") })
        assertEquals("Follow up", str(content[0].jsonObject, "text"))
        val image = content[1].jsonObject["image_url"]!!.jsonObject
        assertEquals("data:image/png;base64,aW1hZ2U=", str(image, "url"))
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
