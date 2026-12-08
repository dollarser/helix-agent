package com.hilex.app.provider

import com.hilex.core.model.ArtifactRef
import com.hilex.core.model.AssistantToolCall
import com.hilex.core.model.ImageReference
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ModelToolSchema
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.ToolName
import com.hilex.provider.api.wire.WireRequest
import com.hilex.provider.api.wire.WireRequestRejectedException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HilexLunaRequestContractTest {
    private fun request(
        body: String,
        url: String = BuiltInModel.GENERATION_URL,
    ) = WireRequest("POST", url, emptyMap(), body.toByteArray())

    @Test fun defaultsAndCapsDeploymentOutput() {
        val default = normalize("""{"model":"gpt-6-luna","messages":[]}""")
        assertEquals("4096", default["max_completion_tokens"]?.jsonPrimitive?.content)
        val capped = normalize("""{"model":"gpt-6-luna","messages":[],"max_tokens":99999}""")
        assertEquals("16384", capped["max_completion_tokens"]?.jsonPrimitive?.content)
        assertEquals(null, capped["max_tokens"])
    }

    @Test fun historicalToolsAlsoDisableChatReasoningButResponsesKeepIt() {
        val chat =
            normalize(
                """{"model":"gpt-6-luna","messages":[{"role":"tool","content":"ok"}],"reasoning_effort":"medium"}""",
            )
        assertEquals("none", chat["reasoning_effort"]?.jsonPrimitive?.content)
        val body = """{"model":"gpt-6-luna","input":[],"reasoning":{"effort":"medium"}}"""
        val response = HilexLunaRequestContract.normalize(request(body, BuiltInModel.RESPONSES_URL))
        val reasoning = Json.parseToJsonElement(response.body!!.toString(Charsets.UTF_8)).jsonObject["reasoning"]
        assertEquals(
            "medium",
            reasoning
                ?.jsonObject
                ?.get("effort")
                ?.jsonPrimitive
                ?.content,
        )
    }

    @Test fun otherEndpointsAndModelsAreUntouched() {
        val official = request("""{"model":"gpt-6-luna"}""", "https://api.openai.com/v1/chat/completions")
        assertSame(official, HilexLunaRequestContract.normalize(official))
        val other = request("""{"model":"other"}""")
        assertSame(other, HilexLunaRequestContract.normalize(other))
    }

    @Test fun provenImageFormatsPassBothProtocolShapesWithoutChangingContent() {
        for (mime in listOf("png", "jpeg", "webp")) {
            val url = "data:image/$mime;base64,aW1hZ2U="
            val chat = """{"model":"gpt-6-luna","messages":[{"role":"user","content":[
                {"type":"text","text":"inspect"},{"type":"image_url","image_url":{"url":"$url"}}]}]}"""
            val normalized = normalize(chat)
            assertEquals(Json.parseToJsonElement(chat).jsonObject["messages"], normalized["messages"])
            val response = """{"model":"gpt-6-luna","input":[{"role":"user","content":[
                {"type":"input_text","text":"inspect"},{"type":"input_image","image_url":"$url"}]}]}"""
            val encoded = HilexLunaRequestContract.normalize(request(response, BuiltInModel.RESPONSES_URL))
            assertEquals(
                Json.parseToJsonElement(response).jsonObject["input"],
                Json.parseToJsonElement(encoded.body!!.toString(Charsets.UTF_8)).jsonObject["input"],
            )
        }
    }

    @Test fun unsupportedMediaReferencesAndMalformedImagesRemainRejected() {
        val parts =
            listOf(
                """{"type":"input_audio"}""",
                """{"type":"file"}""",
                """{"type":"image_url"}""",
                """{"type":"image_url","image_url":{"url":"https://example.com/a.png"}}""",
                """{"type":"image_url","image_url":{"url":"data:image/svg+xml;base64,YQ=="}}""",
                """{"type":"image_url","image_url":{"url":"data:image/png;base64,"}}""",
                """{"type":"input_image","image_url":"data:image/png;base64,YQ=="}""",
            )
        for (part in parts) {
            val error =
                assertThrows(WireRequestRejectedException::class.java) {
                    normalize("""{"model":"gpt-6-luna","messages":[{"content":[$part]}]}""")
                }
            assertEquals(WireRequestRejectedException.Reason.UNSUPPORTED_MEDIA, error.reason)
        }
        assertThrows(WireRequestRejectedException::class.java) {
            HilexLunaRequestContract.normalize(
                request(
                    """{"model":"gpt-6-luna","input":[{"content":[{"type":"input_file","file_id":"file-x"}]}]}""",
                    BuiltInModel.RESPONSES_URL,
                ),
            )
        }
    }

    private fun imageRequest(
        responses: Boolean,
        data: String,
        history: Int = 1,
        text: String = "",
    ): WireRequest {
        val key = if (responses) "input" else "messages"
        val url = "data:image/png;base64,$data"
        val part =
            if (responses) {
                """{"type":"input_image","image_url":"$url"}"""
            } else {
                """{"type":"image_url","image_url":{"url":"$url"}}"""
            }
        val messages = List(history) { """{"role":"user","content":[$part]}""" }.joinToString(",")
        val body = """{"model":"gpt-6-luna","$key":[$messages,{"role":"user","content":"$text"}]}"""
        return request(body, if (responses) BuiltInModel.RESPONSES_URL else BuiltInModel.GENERATION_URL)
    }

    @Test fun completeWireBodyHasInclusiveTwelveMiBLimitOnBothProtocols() {
        for (responses in listOf(false, true)) {
            val overhead = HilexLunaRequestContract.normalize(imageRequest(responses, "AAAA")).body!!.size - 4
            val available = 12 * 1024 * 1024 - overhead
            val pixels = "A".repeat(available / 4 * 4)
            val text = "x".repeat(available % 4)
            val exact = HilexLunaRequestContract.normalize(imageRequest(responses, pixels, text = text))
            assertEquals(12 * 1024 * 1024, exact.body!!.size)
            assertThrows(WireRequestRejectedException::class.java) {
                HilexLunaRequestContract.normalize(imageRequest(responses, pixels, text = text + "x"))
            }
        }
    }

    @Test fun imageCountIncludesHistoryAndReservesTokensIndependentOfBase64Length() {
        for (responses in listOf(false, true)) {
            HilexLunaRequestContract.normalize(imageRequest(responses, "A".repeat(160_000), 8))
            val ninth = imageRequest(responses, "AAAA", 9)
            val textOverflow = imageRequest(responses, "AAAA", 8, "x".repeat(250_000))
            for (input in listOf(ninth, textOverflow)) {
                assertThrows(WireRequestRejectedException::class.java) { HilexLunaRequestContract.normalize(input) }
            }
        }
    }

    @Test fun searchAndRequestedOutputShareExactResponsesContextWindow() {
        for (search in listOf(false, true)) {
            val tool = if (search) ""","tools":[{"type":"web_search"}]""" else ""
            val base = """{"model":"gpt-6-luna","input":"","max_output_tokens":16384$tool}"""
            val searchDefaults = "\"web_search\",\"search_context_size\":\"low\"}"
            val forwarded =
                base.dropLast(1).replace("\"web_search\"}", searchDefaults) +
                    (if (search) ",\"max_tool_calls\":1" else "") + ""","store":false,"service_tier":"default"}"""
            val available = 1_050_000 - forwarded.toByteArray().size - 4096 - 64 - 16384 - (if (search) 128_000 else 0)

            fun sized(n: Int): WireRequest {
                val body = base.replace("\"input\":\"\"", "\"input\":\"${"x".repeat(n)}\"")
                return request(body, BuiltInModel.RESPONSES_URL)
            }
            HilexLunaRequestContract.normalize(sized(available))
            assertThrows(WireRequestRejectedException::class.java) {
                HilexLunaRequestContract.normalize(sized(available + 1))
            }
        }
    }

    @Test fun responsesToolTextIsNotMistakenForMedia() {
        val body = """{
            "model":"gpt-6-luna",
            "input":[{"type":"function_call_output","call_id":"call","output":"image_url is a string, not media"}],
            "tools":[{"type":"function","name":"read","parameters":{"type":"object"}}]}"""
        HilexLunaRequestContract.normalize(request(body, BuiltInModel.RESPONSES_URL))
    }

    @Test(expected = IllegalArgumentException::class)
    fun responsesToolSchemaAndHistoryCountTowardByteBound() {
        val body = """{
            "model":"gpt-6-luna",
            "input":[{"type":"function_call_output","call_id":"call","output":"${"a".repeat(520_000)}"}],
            "tools":[{"type":"function","name":"read","description":"${"b".repeat(530_000)}"}]}"""
        HilexLunaRequestContract.normalize(request(body, BuiltInModel.RESPONSES_URL))
    }

    @Test(expected = IllegalArgumentException::class)
    fun byteBoundCountsMultibyteTextNotCharacters() {
        normalize("""{"model":"gpt-6-luna","messages":[{"content":"${"中".repeat(350_000)}"}]}""")
    }

    @Test fun onlyConfiguredLunaScreenshotUsesTighterDerivativeBudget() {
        val provider = BuiltInModel.PROVIDER_ID
        val model = BuiltInModel.MODEL_ID
        assertEquals(1024 * 1024, HilexLunaRequestContract.screenshotByteTarget(provider, model))
        assertEquals(null, HilexLunaRequestContract.screenshotByteTarget("custom", model))
        assertEquals(null, HilexLunaRequestContract.screenshotByteTarget(provider, BuiltInModel.QWEN_MODEL_ID))
    }

    @Test fun imageProjectionUsesWholeRequestPreservingToolIdentityAndUserImages() {
        val image = ImageReference(ArtifactRef("pixels"), "image/png")
        val id = ToolCallId("capture")
        val tool = ToolName("ui_screenshot")
        val messages =
            listOf(
                ModelMessage(ModelRole.USER, "inspect", listOf(image)),
                ModelMessage(ModelRole.ASSISTANT, "", toolCalls = listOf(AssistantToolCall(id, tool, "{}"))),
                ModelMessage(ModelRole.TOOL, "saved", listOf(image), id, tool),
            )
        val request = ModelRequest(BuiltInModel.MODEL_ID, messages)
        val data = "A".repeat(120_000)
        val chat =
            com.hilex.provider.openai.chat.ChatCompletionsRequestEncoder {
                com.hilex.provider.openai.chat.ImagePayload
                    .Base64(data)
            }
        val responses =
            com.hilex.provider.openai.responses.ResponsesRequestEncoder {
                com.hilex.provider.openai.responses.ImagePayload
                    .Base64(data)
            }
        for ((encoder, useResponses) in listOf(chat to false, responses to true)) {
            val adapted = HilexLunaRequestContract.budgetToolHistory(encoder, useResponses)
            assertEquals(encoder.encode(request), adapted.encode(request))
            val longRequest =
                request.copy(
                    messages =
                        messages.toMutableList().apply {
                            this[0] = first().copy(text = "文".repeat(240_000))
                            add(0, ModelMessage(ModelRole.SYSTEM, "观".repeat(50_000)))
                        },
                )
            val observed = adapted.encodeObserved(longRequest)
            val body = observed.body
            assertEquals(
                emptyList<ImageReference>(),
                observed.projection.messages
                    .last()
                    .images,
            )
            assertEquals(
                com.hilex.core.model.ToolImageOmission.IMAGE_BUDGET_EXCEEDED,
                observed.projection.messages
                    .last()
                    .imageOmission,
            )
            assertTrue(body.contains("IMAGE_BUDGET_EXCEEDED"))
            assertTrue(body.contains("saved"))
            assertTrue(body.contains("capture"))
            assertEquals(1, "data:image/png;base64,".toRegex().findAll(body).count())
            val url = if (useResponses) BuiltInModel.RESPONSES_URL else BuiltInModel.GENERATION_URL
            HilexLunaRequestContract.normalize(request(body, url))
            assertEquals(listOf(image), longRequest.messages.last().images)
            val otherModel = longRequest.copy(model = BuiltInModel.QWEN_MODEL_ID)
            assertEquals(encoder.encode(otherModel), adapted.encode(otherModel))
        }
    }

    @Test fun longToolHistoryFitsBothProtocolsAfterAllToolImagesAreRemoved() {
        val image = ImageReference(ArtifactRef("pixels"), "image/png")
        for (images in listOf(emptyList(), listOf(image))) {
            val original = longToolHistory(images)
            val chat =
                com.hilex.provider.openai.chat.ChatCompletionsRequestEncoder {
                    com.hilex.provider.openai.chat.ImagePayload
                        .Base64("aW1hZ2U=")
                }
            val responses =
                com.hilex.provider.openai.responses.ResponsesRequestEncoder {
                    com.hilex.provider.openai.responses.ImagePayload
                        .Base64("aW1hZ2U=")
                }
            for ((encoder, useResponses) in listOf(chat to false, responses to true)) {
                val url = if (useResponses) BuiltInModel.RESPONSES_URL else BuiltInModel.GENERATION_URL
                val unadapted = encoder.encode(original)
                val rejection =
                    assertThrows(WireRequestRejectedException::class.java) {
                        HilexLunaRequestContract.normalize(request(unadapted, url))
                    }
                assertEquals(WireRequestRejectedException.Reason.INPUT_TOO_LARGE, rejection.reason)
                val encoded = HilexLunaRequestContract.budgetToolHistory(encoder, useResponses).encode(original)
                HilexLunaRequestContract.normalize(request(encoded, url))
                assertTrue(encoded.contains("Middle of historical tool output omitted"))
                assertEquals(7, "inspect-log".toRegex().findAll(encoded).count())
                assertTrue(encoded.contains("[DENIED] scope restriction"))
                assertTrue(encoded.contains("observe only in authorized scope"))
                assertTrue(encoded.contains("inspect the current task"))
                assertTrue(encoded.contains("Inspect the authorized scope"))
                for (n in 1..8) assertEquals(2, "\"inspect-$n\"".toRegex().findAll(encoded).count())
                assertTrue(encoded.contains("current result current-one"))
                assertTrue(encoded.contains("current result current-two"))
                assertEquals(images.size, "data:image/png;base64,".toRegex().findAll(encoded).count())
                assertEquals(unadapted, encoder.encode(original))
            }
        }
    }

    @Test fun irreducibleCurrentToolBatchStillFailsDeploymentAdmission() {
        val id = ToolCallId("latest")
        val name = ToolName("inspect")
        val messages =
            listOf(
                ModelMessage(ModelRole.USER, "查".repeat(110_000)),
                ModelMessage(ModelRole.ASSISTANT, "", toolCalls = listOf(AssistantToolCall(id, name, "{}"))),
                ModelMessage(ModelRole.TOOL, "现".repeat(250_000), toolCallId = id, toolName = name),
            )
        val original = ModelRequest(BuiltInModel.MODEL_ID, messages)
        val encoder =
            com.hilex.provider.openai.chat
                .ChatCompletionsRequestEncoder { error("No images expected") }
        val encoded = HilexLunaRequestContract.budgetToolHistory(encoder, false).encode(original)
        assertEquals(encoder.encode(original), encoded)
        val failure =
            assertThrows(WireRequestRejectedException::class.java) {
                HilexLunaRequestContract.normalize(request(encoded))
            }
        assertEquals(WireRequestRejectedException.Reason.INPUT_TOO_LARGE, failure.reason)
        val followUp = original.copy(messages = messages + ModelMessage(ModelRole.USER, "Continue"))
        val projected = HilexLunaRequestContract.budgetToolHistory(encoder, false).encode(followUp)
        HilexLunaRequestContract.normalize(request(projected))
        assertTrue(projected.contains("Middle of historical tool output omitted"))
    }

    private fun longToolHistory(images: List<ImageReference>): ModelRequest {
        val tool = ToolName("inspect")
        val payload = "历史\"\n".repeat(22_000)
        val delivery = "\nDelivery facts: {\"requiresReview\":false,\"callRef\":\"inspect-log\"}"
        val messages =
            buildList {
                add(ModelMessage(ModelRole.SYSTEM, "observe only in authorized scope"))
                add(ModelMessage(ModelRole.USER, "inspect the current task", images))
                for (n in 1..8) {
                    val id = ToolCallId("inspect-$n")
                    val call = AssistantToolCall(id, tool, "{}")
                    add(ModelMessage(ModelRole.ASSISTANT, "", toolCalls = listOf(call)))
                    val text = if (n == 7) "[DENIED] scope restriction" else "[SUCCEEDED] $payload$delivery"
                    val observation = if (n == 1) images else emptyList()
                    add(ModelMessage(ModelRole.TOOL, text, observation, id, tool, isToolError = n == 7))
                }
                val calls =
                    listOf("current-one", "current-two").map { name ->
                        AssistantToolCall(ToolCallId(name), tool, "{}")
                    }
                add(ModelMessage(ModelRole.ASSISTANT, "", toolCalls = calls))
                calls.forEach {
                    val text = "current result ${it.id.value}"
                    add(ModelMessage(ModelRole.TOOL, text, toolCallId = it.id, toolName = tool))
                }
            }
        val schema = ModelToolSchema(tool, "Inspect the authorized scope", """{"type":"object"}""")
        return ModelRequest(BuiltInModel.MODEL_ID, messages, tools = listOf(schema))
    }

    private fun normalize(body: String) =
        Json
            .parseToJsonElement(
                HilexLunaRequestContract.normalize(request(body)).body!!.toString(Charsets.UTF_8),
            ).jsonObject
}
