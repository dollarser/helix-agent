package com.hilex.provider.openai.responses

import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelFailureDiagnostic.Reason
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SecretAlias
import com.hilex.provider.api.CapabilitySource
import com.hilex.provider.api.CredentialLookup
import com.hilex.provider.api.ModelCatalogResult
import com.hilex.provider.api.ProviderCapabilities
import com.hilex.provider.api.ProviderCheckResult
import com.hilex.provider.api.ProviderConfig
import com.hilex.provider.api.ProviderToolNames
import com.hilex.provider.api.wire.WireBody
import com.hilex.provider.api.wire.WireClient
import com.hilex.provider.api.wire.WireRequest
import com.hilex.provider.api.wire.WireResponse
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

class OpenAiResponsesProviderTest {
    @Test fun partialInferenceDistinguishesCleanEofFromReadTimeoutAndToolEvidence() =
        runBlocking {
            val text = sse("response.output_text.delta", textDeltaJson(1, "partial"))
            val item = """{"type":"web_search_call","id":"ws_1","status":"in_progress"}"""
            val added = """{"type":"response.output_item.added","output_index":1,"item":$item}"""
            val search = sse("response.output_item.added", added)
            val progress = sse("response.web_search_call.searching", """{"output_index":1}""")
            for ((tail, nativeSearch, canRetry) in listOf(
                Triple("", false, true),
                Triple(search, false, false),
                Triple(progress, false, false),
                Triple("", true, false),
            )) {
                for (timeout in listOf(false, true)) {
                    val body = FakeBody((text + tail).toByteArray(), chunkSize = 7, timeout = timeout)
                    val wire = FakeWire(WireResponse(200, mapOf("Content-Type" to listOf("text/event-stream")), body))
                    val events = provider(wire).stream(userRequest().copy(nativeWebSearch = nativeSearch)).toList()
                    val error = events.last() as ModelEvent.Error
                    assertEquals(ModelEvent.TextDelta("partial"), events.first())
                    assertEquals(if (timeout) ModelErrorCode.TIMEOUT else ModelErrorCode.PROTOCOL, error.code)
                    assertEquals(if (timeout) Reason.TIMEOUT else Reason.MISSING_TERMINAL, error.diagnostic?.reason)
                    assertEquals(canRetry, error.retryable)
                    assertEquals(canRetry, error.diagnostic?.adapterRetryable)
                    assertEquals(1, wire.requests.size)
                }
            }
        }

    private fun userRequest(): ModelRequest =
        ModelRequest(
            "gpt-test",
            listOf(ModelMessage(ModelRole.USER, "hi")),
        )

    @Test fun providerUsesRequestScopedToolNamesInBothDirections() =
        runBlocking {
            val request =
                userRequest().copy(
                    tools =
                        listOf(
                            com.hilex.core.model.ModelToolSchema(
                                com.hilex.core.model
                                    .ToolName("files_read"),
                                "read",
                                """{"type":"object"}""",
                            ),
                        ),
                )
            val alias = ProviderToolNames(request).encode("files_read")
            val response =
                sse(
                    "response.output_item.added",
                    """{"output_index":0,"item":{"type":"function_call","call_id":"c1","name":"$alias"}}""",
                )
            val wire = FakeWire(WireResponse(200, emptyMap(), FakeBody(response.toByteArray())))
            val events = provider(wire).stream(request).toList()
            assertEquals("files_read", events.filterIsInstance<ModelEvent.ToolCallStarted>().single().name)
            assertTrue(String(requireNotNull(wire.requests.single().body)).contains("\"name\":\"$alias\""))
        }

    @Test fun providerRejectsUnknownAndHistoryOnlyNamesBeforeEmittingCalls() =
        runBlocking {
            val old =
                com.hilex.core.model.AssistantToolCall(
                    com.hilex.core.model
                        .ToolCallId("old"),
                    com.hilex.core.model
                        .ToolName("mcp_retired_tool"),
                    "{}",
                )
            val request =
                userRequest().copy(
                    tools =
                        listOf(
                            com.hilex.core.model.ModelToolSchema(
                                com.hilex.core.model
                                    .ToolName("files_read"),
                                "test",
                                """{"type":"object"}""",
                            ),
                        ),
                    messages =
                        listOf(
                            ModelMessage(ModelRole.ASSISTANT, "", toolCalls = listOf(old)),
                            ModelMessage(ModelRole.TOOL, "ok", toolCallId = old.id, toolName = old.name),
                        ),
                )
            for (name in listOf("files.read", "missing", ProviderToolNames(request).encode(old.name.value))) {
                val response =
                    sse(
                        "response.output_item.added",
                        """{"output_index":0,"item":{"type":"function_call","call_id":"c1","name":"$name"}}""",
                    )
                val events =
                    provider(
                        FakeWire(WireResponse(200, emptyMap(), FakeBody(response.toByteArray()))),
                    ).stream(request).toList()
                assertTrue(events.none { it is ModelEvent.ToolCallStarted || it is ModelEvent.Completed })
                assertEquals(ModelErrorCode.PROTOCOL, events.filterIsInstance<ModelEvent.Error>().single().code)
            }
        }

    // --- SSE fixtures (same shapes as the HXA-022 decoder tests) -------------

    private fun sse(
        event: String,
        json: String,
    ): String = "event: $event\ndata: $json\n\n"

    private fun createdJson(seq: Int): String = "{\"type\":\"response.created\",\"sequence_number\":$seq}"

    private fun inProgressJson(seq: Int): String = "{\"type\":\"response.in_progress\",\"sequence_number\":$seq}"

    private fun messageItemAddedJson(seq: Int): String =
        "{\"type\":\"response.output_item.added\",\"sequence_number\":$seq,\"output_index\":0," +
            "\"item\":{\"id\":\"msg_1\",\"type\":\"message\",\"status\":\"in_progress\"," +
            "\"role\":\"assistant\",\"content\":[]}}"

    private fun contentPartAddedJson(seq: Int): String =
        "{\"type\":\"response.content_part.added\",\"sequence_number\":$seq," +
            "\"item_id\":\"msg_1\",\"output_index\":0,\"content_index\":0}"

    private fun textDeltaJson(
        seq: Int,
        delta: String,
    ): String =
        "{\"type\":\"response.output_text.delta\",\"sequence_number\":$seq," +
            "\"item_id\":\"msg_1\",\"output_index\":0,\"content_index\":0,\"delta\":\"$delta\"}"

    private fun textDoneJson(seq: Int): String =
        "{\"type\":\"response.output_text.done\",\"sequence_number\":$seq," +
            "\"item_id\":\"msg_1\",\"output_index\":0,\"content_index\":0,\"text\":\"final\"}"

    private fun messageItemDoneJson(
        seq: Int,
        status: String,
    ): String =
        "{\"type\":\"response.output_item.done\",\"sequence_number\":$seq,\"output_index\":0," +
            "\"item\":{\"id\":\"msg_1\",\"type\":\"message\",\"status\":\"$status\"}}"

    private fun completedJson(
        seq: Int,
        input: Int,
        output: Int,
    ): String =
        "{\"type\":\"response.completed\",\"sequence_number\":$seq," +
            "\"response\":{\"id\":\"resp_1\",\"object\":\"response\",\"status\":\"completed\"," +
            "\"usage\":{\"input_tokens\":$input,\"output_tokens\":$output," +
            "\"total_tokens\":${input + output}}}}"

    private fun happyStream(): String =
        sse("response.created", createdJson(0)) +
            sse("response.in_progress", inProgressJson(1)) +
            sse("response.output_item.added", messageItemAddedJson(2)) +
            sse("response.content_part.added", contentPartAddedJson(3)) +
            sse("response.output_text.delta", textDeltaJson(4, "Hel")) +
            sse("response.output_text.delta", textDeltaJson(5, "lo")) +
            sse("response.output_text.done", textDoneJson(6)) +
            sse("response.output_item.done", messageItemDoneJson(7, "completed")) +
            sse("response.completed", completedJson(8, 11, 3))

    // --- tests ---------------------------------------------------------------

    @Test
    fun wrongProtocolIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            OpenAiResponsesProvider(
                config(ProviderProtocol.OPENAI_CHAT_COMPLETIONS),
                { "s" },
                FakeWire(WireResponse(200, emptyMap(), FakeBody(ByteArray(0)))),
            ) { ImagePayload.Base64("aW1hZ2U=") }
        }
    }

    @Test
    fun descriptorCarriesConfigFacts() {
        val wire = FakeWire(WireResponse(200, emptyMap(), FakeBody(ByteArray(0))))
        val p = provider(wire)
        assertEquals("p1", p.descriptor.id)
        assertEquals(ProviderProtocol.OPENAI_RESPONSES, p.descriptor.protocol)
        assertEquals("gpt-test", p.descriptor.model)
    }

    @Test
    fun streamPostsToResponsesEndpointWithBearerAuth() =
        runBlocking {
            val wire =
                FakeWire(
                    WireResponse(
                        200,
                        mapOf("Content-Type" to listOf("text/event-stream")),
                        FakeBody(happyStream().toByteArray()),
                    ),
                )
            val events = provider(wire).stream(userRequest()).toList()
            assertEquals(
                listOf(
                    ModelEvent.TextDelta("Hel"),
                    ModelEvent.TextDelta("lo"),
                    ModelEvent.Usage(11, 3),
                    ModelEvent.Completed("stop"),
                ),
                events,
            )
            val sent = wire.requests.single()
            assertEquals("https://api.openai.com/v1/responses", sent.url)
            assertEquals("POST", sent.method)
            assertEquals("Bearer sekret", sent.headers["Authorization"])
            assertEquals("application/json", sent.headers["Content-Type"])
            val body = String(sent.body!!)
            assertTrue(body.contains("\"model\":\"gpt-test\""))
            assertTrue(body.contains("\"stream\":true"))
        }

    @Test
    fun streamHttpErrorBecomesErrorTerminal() =
        runBlocking {
            val wire = FakeWire(WireResponse(401, emptyMap(), FakeBody("denied".toByteArray())))
            val events = provider(wire).stream(userRequest()).toList()
            val failure = events.single() as ModelEvent.Error
            assertEquals(ModelErrorCode.AUTH, failure.code)
            assertEquals(false, failure.retryable)
            org.junit.Assert.assertNotNull(failure.diagnostic)
        }

    @Test
    fun missingCredentialFailsClosed() {
        val wire = FakeWire(WireResponse(200, emptyMap(), FakeBody(ByteArray(0))))
        val p = provider(wire) { throw IllegalArgumentException("alias not found") }
        val failure = runBlocking { p.stream(userRequest()).toList().single() as ModelEvent.Error }
        assertEquals(ModelErrorCode.PROTOCOL, failure.code)
        org.junit.Assert.assertFalse(failure.retryable)
        assertEquals(com.hilex.core.model.ModelFailureDiagnostic.Stage.CONFIGURATION, failure.diagnostic?.stage)
        org.junit.Assert.assertTrue(wire.requests.isEmpty())
    }

    @Test
    fun modelListParsesIds() =
        runBlocking {
            val wire =
                FakeWire(
                    WireResponse(
                        200,
                        emptyMap(),
                        FakeBody(
                            "{\"object\":\"list\",\"data\":[{\"id\":\"gpt-a\"},{\"id\":\"gpt-b\"}]}".toByteArray(),
                        ),
                    ),
                )
            val p = provider(wire)
            assertEquals(ModelCatalogResult.Listed(listOf("gpt-a", "gpt-b")), p.listModels())
            val sent = wire.requests.single()
            assertEquals("GET", sent.method)
            assertEquals("https://api.openai.com/v1/models", sent.url)
        }

    @Test
    fun modelListErrorIsFailed() =
        runBlocking {
            val wire = FakeWire(WireResponse(404, emptyMap(), FakeBody("nope".toByteArray())))
            val p = provider(wire)
            assertEquals(
                ModelCatalogResult.Failed(
                    ModelErrorCode.PROTOCOL,
                    "HTTP 404 on /models",
                    retryable = false,
                ),
                p.listModels(),
            )
        }

    @Test
    fun validationPassesThroughModelList() =
        runBlocking {
            val wire =
                FakeWire(
                    WireResponse(
                        200,
                        emptyMap(),
                        FakeBody("{\"data\":[{\"id\":\"gpt-a\"}]}".toByteArray()),
                    ),
                )
            val p = provider(wire)
            assertEquals(ProviderCheckResult.Ok, p.validateConfiguration())
        }
}

internal class FakeBody(
    private val data: ByteArray,
    private val chunkSize: Int = Int.MAX_VALUE,
    private val timeout: Boolean = false,
) : WireBody {
    override suspend fun bytes(): ByteArray = data.copyOf()

    override suspend fun forEachChunk(onChunk: suspend (ByteArray) -> Boolean) {
        var offset = 0
        while (offset < data.size) {
            val end = offset + minOf(chunkSize, data.size - offset)
            if (!onChunk(data.copyOfRange(offset, end))) return
            offset = end
        }
        if (timeout) throw SocketTimeoutException("fixture read deadline")
    }

    override fun close() = Unit
}

internal class FakeWire(
    private val response: WireResponse,
) : WireClient {
    val requests = ArrayList<WireRequest>()

    override suspend fun open(request: WireRequest): WireResponse {
        requests += request
        return response
    }
}

private val baseSnapshot =
    ProviderCapabilities.toJsonString(
        ProviderCapabilities(
            true,
            true,
            false,
            false,
            false,
            false,
            null,
            CapabilitySource.PROBED,
        ),
    )

private fun config(protocol: ProviderProtocol = ProviderProtocol.OPENAI_RESPONSES): ProviderConfig =
    ProviderConfig(
        id = "p1",
        displayName = "Resp",
        protocol = protocol,
        endpoint = NormalizedEndpoint.parse("https://api.openai.com/v1"),
        model = "gpt-test",
        headers = emptyMap(),
        secretAlias = SecretAlias("alias_1"),
        capabilitySnapshot = baseSnapshot,
    )

internal fun provider(
    wire: WireClient,
    credentials: CredentialLookup = { "sekret" },
): OpenAiResponsesProvider = OpenAiResponsesProvider(config(), credentials, wire) { ImagePayload.Base64("aW1hZ2U=") }
