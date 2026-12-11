package com.hilex.provider.openai.chat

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
import com.hilex.provider.api.ModelCatalogResult
import com.hilex.provider.api.ProviderCapabilities
import com.hilex.provider.api.ProviderCheckResult
import com.hilex.provider.api.ProviderConfig
import com.hilex.provider.api.wire.OkHttpWireClient
import com.hilex.provider.api.wire.WireBody
import com.hilex.provider.api.wire.WireClient
import com.hilex.provider.api.wire.WireRequest
import com.hilex.provider.api.wire.WireResponse
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class OpenAiChatProviderTest {
    @Test fun providerBindsConcurrentWireAliasesToEachRequestAndRejectsUnknownNames() =
        runBlocking {
            var forgedName: String? = null
            val wire =
                object : WireClient {
                    override suspend fun open(request: WireRequest): WireResponse {
                        val body =
                            kotlinx.serialization.json.Json
                                .parseToJsonElement(
                                    String(requireNotNull(request.body)),
                                ).jsonObject
                        val alias =
                            body
                                .getValue("tools")
                                .jsonArray
                                .single()
                                .jsonObject
                                .getValue("function")
                                .jsonObject
                                .getValue("name")
                                .jsonPrimitive.content
                        assertTrue(Regex("[A-Za-z0-9_-]{1,64}").matches(alias))
                        val name = forgedName ?: alias
                        val stream =
                            """data: {"choices":[{"index":0,"delta":{"tool_calls":[""" +
                                """{"index":0,"id":"c1","function":{"name":"$name","arguments":"{}"}}]}}]}""" +
                                "\n\n" + """data: {"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""" +
                                "\n\ndata: [DONE]\n\n"
                        return WireResponse(200, emptyMap(), FakeBody(stream.toByteArray()))
                    }
                }
            val provider = provider(wire)

            fun request(name: String) =
                userRequest().copy(
                    tools =
                        listOf(
                            com.hilex.core.model.ModelToolSchema(
                                com.hilex.core.model
                                    .ToolName(name),
                                "test",
                                """{"type":"object"}""",
                            ),
                        ),
                )
            val jobs =
                listOf("files_read", "browser_click").map { name ->
                    async { name to provider.stream(request(name)).toList() }
                }
            for (job in jobs) {
                val (name, events) = job.await()
                assertEquals(name, events.filterIsInstance<ModelEvent.ToolCallStarted>().single().name)
                assertEquals(ModelEvent.Completed("tool_calls"), events.last())
            }
            for (unknown in listOf("files.read", "missing", "helix_tool_999")) {
                forgedName = unknown
                val events = provider.stream(request("files_read")).toList()
                assertTrue(events.none { it is ModelEvent.ToolCallStarted || it is ModelEvent.Completed })
                assertEquals(ModelErrorCode.PROTOCOL, events.filterIsInstance<ModelEvent.Error>().single().code)
            }
        }

    @Test
    fun keylessNetworkDoesNotResolveOrSendCredentials() =
        runBlocking {
            val body = FakeBody("{\"data\":[{\"id\":\"model\"}]}".toByteArray())
            val wire = FakeWire(WireResponse(200, emptyMap(), body))
            val initial = config()
            val connection = initial.connection.copy(auth = com.hilex.core.model.ProviderAuth.None)
            val configured = initial.copy(connection = connection)
            val provider =
                OpenAiChatProvider(configured, { error("No credential lookup permitted") }, wire) {
                    error("No images in catalog request")
                }
            provider.listModels()
            assertTrue(
                wire.requests
                    .single()
                    .headers.keys
                    .none { it.equals("authorization", ignoreCase = true) },
            )
        }

    @Test
    fun protocolDoneClosesAnOpenTransportAfterTrailingUsage() =
        runBlocking {
            var closed = false
            var waitedForEof = false
            val body =
                object : WireBody {
                    override suspend fun bytes(): ByteArray = error("stream only")

                    override suspend fun forEachChunk(onChunk: suspend (ByteArray) -> Boolean) {
                        val chunks =
                            listOf(
                                "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n",
                                "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":3," +
                                    "\"completion_tokens\":2,\"total_tokens\":5}}\n\n",
                                "data: [DO",
                                "NE]\n\n",
                            )
                        for (chunk in chunks) if (!onChunk(chunk.toByteArray())) return
                        waitedForEof = true
                        awaitCancellation()
                    }

                    override fun close() {
                        closed = true
                    }
                }
            val events =
                withTimeout(5_000) {
                    provider(FakeWire(WireResponse(200, emptyMap(), body))).stream(userRequest()).toList()
                }
            assertTrue(events.any { it is ModelEvent.Completed })
            assertTrue(events.any { it is ModelEvent.Usage })
            assertEquals(false, waitedForEof)
            assertTrue(closed)
        }

    @Test fun partialInferenceDistinguishesCleanEofFromReadTimeoutAndToolEvidence() =
        runBlocking {
            val text = chunk("""{"choices":[{"delta":{"content":"partial"}}]}""")
            val name = """{"index":0,"id":"call_1","type":"function","function":{"name":"frag"}}"""
            val tool = chunk("""{"choices":[{"delta":{"tool_calls":[$name]}}]}""")
            for ((tail, canRetry) in listOf("" to true, tool to false)) {
                for (timeout in listOf(false, true)) {
                    val events = interruptedChat(text + tail, stall = timeout)
                    val error = events.last() as ModelEvent.Error
                    assertEquals(listOf(ModelEvent.TextDelta("partial")), events.dropLast(1))
                    assertEquals(if (timeout) ModelErrorCode.TIMEOUT else ModelErrorCode.PROTOCOL, error.code)
                    assertEquals(if (timeout) Reason.TIMEOUT else Reason.MISSING_TERMINAL, error.diagnostic?.reason)
                    assertEquals(canRetry, error.retryable)
                    assertEquals(canRetry, error.diagnostic?.adapterRetryable)
                }
            }
        }

    @Test fun optionalTailTimeoutAfterAValidatedFinishDoesNotInventUsageOrFailure() =
        runBlocking {
            val text = chunk("""{"choices":[{"delta":{"content":"answer"}}]}""")
            val stop = chunk("""{"choices":[{"delta":{},"finish_reason":"stop"}]}""")
            assertEquals(
                listOf(ModelEvent.TextDelta("answer"), ModelEvent.Completed("stop")),
                interruptedChat(text + stop, stall = true),
            )
        }

    private suspend fun interruptedChat(
        prefix: String,
        stall: Boolean,
    ): List<ModelEvent> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val release = CountDownLatch(1)
        val requests = AtomicInteger()
        server.createContext("/v1/chat/completions") { exchange ->
            exchange.use {
                requests.incrementAndGet()
                it.requestBody.readBytes()
                it.responseHeaders.add("Content-Type", "text/event-stream")
                it.sendResponseHeaders(200, 0)
                it.responseBody.write(prefix.toByteArray())
                it.responseBody.flush()
                if (stall) release.await(5, TimeUnit.SECONDS)
            }
        }
        server.start()
        return try {
            val endpoint = "http://127.0.0.1:${server.address.port}/v1"
            provider(OkHttpWireClient(readTimeoutMillis = 500), config(endpoint = endpoint))
                .stream(userRequest())
                .toList()
                .also { assertEquals(1, requests.get()) }
        } finally {
            release.countDown()
            server.stop(0)
        }
    }

    private fun userRequest(): ModelRequest =
        ModelRequest(
            "llama-test",
            listOf(ModelMessage(ModelRole.USER, "hi")),
            maxOutputTokens = 128L,
        )

    // --- SSE fixtures (same shapes as the HXA-023 decoder tests) -------------

    private fun chunk(json: String): String = "data: $json\n\n"

    private fun happyStream(): String =
        chunk(
            "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\"," +
                "\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":null}," +
                "\"finish_reason\":null}]}",
        ) +
            chunk(
                "{\"id\":\"chatcmpl-1\",\"choices\":[{\"index\":0," +
                    "\"delta\":{\"content\":\"Hel\"},\"finish_reason\":null}]}",
            ) +
            chunk(
                "{\"id\":\"chatcmpl-1\",\"choices\":[{\"index\":0," +
                    "\"delta\":{\"content\":\"lo\"},\"finish_reason\":null}]}",
            ) +
            chunk(
                "{\"id\":\"chatcmpl-1\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}",
            ) +
            chunk(
                "{\"id\":\"chatcmpl-1\",\"choices\":[]," +
                    "\"usage\":{\"prompt_tokens\":11,\"completion_tokens\":3,\"total_tokens\":14}}",
            ) +
            "data: [DONE]\n\n"

    @Test
    fun wrongProtocolIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            OpenAiChatProvider(
                config(protocol = ProviderProtocol.OPENAI_RESPONSES),
                { "s" },
                FakeWire(WireResponse(200, emptyMap(), FakeBody(ByteArray(0)))),
            ) { ImagePayload.Base64("aW1hZ2U=") }
        }
    }

    @Test
    fun streamPostsToChatCompletionsWithBearerAuth() =
        runBlocking {
            val wire = FakeWire(WireResponse(200, emptyMap(), FakeBody(happyStream().toByteArray())))
            val events = provider(wire).stream(userRequest()).toList()
            // Chat Completions: the usage chunk is vendor-documented to arrive
            // after the finish chunk, so Completed precedes Usage here (unlike
            // the other two protocols).
            assertEquals(
                listOf(
                    ModelEvent.TextDelta("Hel"),
                    ModelEvent.TextDelta("lo"),
                    ModelEvent.Completed("stop"),
                    ModelEvent.Usage(11, 3),
                ),
                events,
            )
            val sent = wire.requests.single()
            assertEquals("http://127.0.0.1:11434/v1/chat/completions", sent.url)
            assertEquals("Bearer sekret", sent.headers["Authorization"])
            val body = String(sent.body!!)
            assertTrue(body.contains("\"model\":\"llama-test\""))
            assertTrue(body.contains("\"stream\":true"))
            assertTrue(body.contains("\"max_tokens\":128"))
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
    fun ollamaStyleEndpointKeepsThePort() =
        runBlocking {
            val wire = FakeWire(WireResponse(200, emptyMap(), FakeBody(happyStream().toByteArray())))
            provider(wire).stream(userRequest()).toList()
            assertEquals("http://127.0.0.1:11434/v1/chat/completions", wire.requests.single().url)
        }

    @Test
    fun modelListParsesIds() =
        runBlocking {
            val wire =
                FakeWire(
                    WireResponse(
                        200,
                        emptyMap(),
                        FakeBody("{\"data\":[{\"id\":\"llama-a\"},{\"id\":\"llama-b\"}]}".toByteArray()),
                    ),
                )
            assertEquals(
                ModelCatalogResult.Listed(listOf("llama-a", "llama-b")),
                provider(wire).listModels(),
            )
            assertEquals("http://127.0.0.1:11434/v1/models", wire.requests.single().url)
        }

    @Test
    fun validationPassesThroughModelList() =
        runBlocking {
            val wire =
                FakeWire(
                    WireResponse(
                        200,
                        emptyMap(),
                        FakeBody("{\"data\":[{\"id\":\"llama-a\"}]}".toByteArray()),
                    ),
                )
            assertEquals(ProviderCheckResult.Ok, provider(wire).validateConfiguration())
        }

    @Test
    fun validationWithoutModelsListUsesStream() {
        // The chat provider always has a /models endpoint; the stream fallback is
        // covered in WireModelProviderTest. Here: a 503 on /models must surface.
        val wire = FakeWire(WireResponse(503, emptyMap(), FakeBody("busy".toByteArray())))
        val result = runBlocking { provider(wire).validateConfiguration() }
        assertEquals(ProviderCheckResult.Failed::class, result::class)
        val failed = result as ProviderCheckResult.Failed
        assertEquals(ModelErrorCode.SERVER_ERROR, failed.code)
        assertEquals(true, failed.retryable)
    }
}

internal class FakeBody(
    private val data: ByteArray,
    private val chunkSize: Int = Int.MAX_VALUE,
) : WireBody {
    override suspend fun bytes(): ByteArray = data.copyOf()

    override suspend fun forEachChunk(onChunk: suspend (ByteArray) -> Boolean) {
        var offset = 0
        while (offset < data.size) {
            val end = offset + minOf(chunkSize, data.size - offset)
            if (!onChunk(data.copyOfRange(offset, end))) return
            offset = end
        }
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

private fun config(
    protocol: ProviderProtocol = ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
    endpoint: String = "http://127.0.0.1:11434/v1",
): ProviderConfig =
    ProviderConfig(
        id = "p1",
        displayName = "Chat",
        protocol = protocol,
        endpoint = NormalizedEndpoint.parse(endpoint),
        model = "llama-test",
        headers = emptyMap(),
        secretAlias = SecretAlias("alias_1"),
        capabilitySnapshot = baseSnapshot,
    )

internal fun provider(
    wire: WireClient,
    config: ProviderConfig = config(),
): OpenAiChatProvider = OpenAiChatProvider(config, { "sekret" }, wire) { ImagePayload.Base64("aW1hZ2U=") }
