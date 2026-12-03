package com.hilex.app.provider

import com.helix.core.agent.ModelStreamState
import com.helix.core.model.ArtifactRef
import com.helix.core.model.AssistantToolCall
import com.helix.core.model.ImageBinding
import com.helix.core.model.ImageReference
import com.helix.core.model.ImageReselectionRequiredException
import com.helix.core.model.ModelErrorCode
import com.helix.core.model.ModelEvent
import com.helix.core.model.ModelFailureDiagnostic
import com.helix.core.model.ModelMessage
import com.helix.core.model.ModelRequest
import com.helix.core.model.ModelRole
import com.helix.core.model.ModelToolSchema
import com.helix.core.model.NormalizedEndpoint
import com.helix.core.model.ProviderAuth
import com.helix.core.model.ProviderConnection
import com.helix.core.model.ProviderProtocol
import com.helix.core.model.ProviderProvisioningKind
import com.helix.core.model.ProviderTransport
import com.helix.core.model.ReasoningEffort
import com.helix.core.model.ToolCallId
import com.helix.core.model.ToolName
import com.helix.core.model.TurnState
import com.helix.feature.conversation.presentation.ChatStatusLabels
import com.helix.provider.api.ProviderConfig
import com.helix.provider.api.wire.OkHttpWireClient
import com.helix.provider.api.wire.WireClient
import com.helix.provider.api.wire.WireRequest
import com.helix.provider.api.wire.WireResponse
import com.hilex.app.account.BuiltInAccountWire
import com.hilex.app.account.testAccount
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import com.helix.feature.conversation.R as ConversationR

/** Real local HTTP sockets behind the production pinned wire; no external service or credentials. */
class BuiltInModelTransportTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val originalUrls = CopyOnWriteArrayList<String>()
    private val requests = CopyOnWriteArrayList<Pair<Map<String, List<String>>, String>>()
    private val release = CountDownLatch(1)
    private var reply: (HttpExchange) -> Unit = { respond(it, 200, TEXT_STREAM) }
    private var allowCatalog = false
    private val http = OkHttpWireClient(followRedirects = false, readTimeoutMillis = 2_000)
    private val local =
        object : WireClient {
            override suspend fun open(request: WireRequest): WireResponse {
                require(
                    request.url == BuiltInModel.GENERATION_URL || request.url == BuiltInModel.RESPONSES_URL ||
                        (allowCatalog && request.url == BuiltInModel.CATALOG_URL),
                )
                originalUrls += request.url
                // Test-only route substitution after production origin/header checks, never shipped to the app.
                val url = "http://127.0.0.1:${server.address.port}/v1/chat/completions"
                return http.open(WireRequest(request.method, url, request.headers, request.body))
            }
        }
    private val forbidden =
        object : WireClient {
            override suspend fun open(request: WireRequest): WireResponse = error("No fallback to custom provider")
        }
    private var fixturePixels = ArtifactVisionImageSource.PROBE_IMAGE
    private val factory =
        ProviderFactory(
            { error("No secret lookup") },
            forbidden,
            {
                object : VisionImageSource {
                    override fun load(
                        image: ImageReference,
                        config: com.helix.provider.api.ProviderConfig,
                    ): LoadedImage {
                        assertEquals(BuiltInModel.PROVIDER_ID, config.id)
                        assertEquals("fixture-image", image.ref.value)
                        return fixturePixels
                    }
                }
            },
            builtInWire = BuiltInAccountWire(testAccount(), local),
            additionalFactory = { error("No alternate adapter") },
        )
    private val provider = factory.create(builtInConfig())
    private val request = ModelRequest(BuiltInModel.MODEL_ID, listOf(ModelMessage(ModelRole.USER, "hello")))

    init {
        server.createContext("/") { exchange ->
            requests += exchange.requestHeaders.toMap() to exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            reply(exchange)
        }
        server.start()
    }

    @After fun stop() {
        release.countDown()
        server.stop(0)
    }

    @Test fun lunaOffIsExplicitNoneAndReasoningUsesResponsesWithoutFallback() =
        runBlocking {
            provider.stream(request).toList()
            assertTrue(requests.single().second.contains("\"reasoning_effort\":\"none\""))
            reply = { respond(it, 400, "{\"error\":{\"message\":\"Responses unavailable\"}}") }
            val events = provider.stream(request.copy(reasoning = com.helix.core.model.ReasoningEffort.MEDIUM)).toList()
            assertTrue(events.any { it is ModelEvent.Error })
            assertEquals(2, requests.size)
            assertEquals(listOf(BuiltInModel.GENERATION_URL, BuiltInModel.RESPONSES_URL), originalUrls)
            assertTrue(requests.last().second.contains("\"reasoning\":{\"effort\":\"medium\"}"))
            assertFalse(requests.last().second.contains("reasoning_effort"))
        }

    @Test fun lunaSearchWithReasoningOffUsesResponsesEvenOnQuotaRejection() =
        runBlocking {
            reply = { respond(it, 429, """{"error":{"code":"web_search_daily_limit"}}""") }
            val events = provider.stream(request.copy(nativeWebSearch = true)).toList()
            assertTrue(events.any { it is ModelEvent.Error })
            assertEquals(listOf(BuiltInModel.RESPONSES_URL), originalUrls)
            assertTrue(requests.single().second.contains("\"type\":\"web_search\""))
        }

    @Test fun lunaResponsesStreamsToolsAndBackfillsResultsWithAccountAuthentication() =
        runBlocking {
            val schema = ModelToolSchema(ToolName("echo"), "Echo fixture", """{"type":"object","properties":{}}""")
            reply = { respond(it, 200, LUNA_RESPONSE_TOOL_STREAM) }
            val input = request.copy(reasoning = com.helix.core.model.ReasoningEffort.MEDIUM, tools = listOf(schema))
            val events = provider.stream(input).toList()
            assertTrue(events.any { it is ModelEvent.ToolCallStarted })
            assertTrue(events.any { it is ModelEvent.ToolCallFinished })
            assertTrue(events.any { it is ModelEvent.Completed })
            val result =
                ModelMessage(
                    ModelRole.TOOL,
                    "fixture-result",
                    toolCallId =
                        com.helix.core.model
                            .ToolCallId("c1"),
                    toolName = ToolName("echo"),
                )
            val assistant =
                ModelMessage(
                    ModelRole.ASSISTANT,
                    "",
                    toolCalls =
                        listOf(
                            com.helix.core.model
                                .AssistantToolCall(
                                    com.helix.core.model
                                        .ToolCallId("c1"),
                                    ToolName("echo"),
                                    "{}",
                                ),
                        ),
                )
            provider.stream(input.copy(messages = input.messages + assistant + result)).toList()
            assertTrue(originalUrls.all { it == BuiltInModel.RESPONSES_URL })
            assertMatchingResponseToolHistory()
            assertTrue(requests.last().second.contains("function_call_output"))
            assertTrue(requests.last().second.contains("fixture-result"))
            assertTrue(requests.all { it.first.keys.any { key -> key.equals("X-Client-ID", true) } })
            assertTrue(requests.all { it.first.keys.none { key -> key.equals("X-Inference-Provider", true) } })
        }

    private fun assertMatchingResponseToolHistory() {
        val encoded =
            kotlinx.serialization.json.Json.parseToJsonElement(
                requests.last().second,
            ) as kotlinx.serialization.json.JsonObject
        val items = encoded["input"] as kotlinx.serialization.json.JsonArray
        val calls =
            items.filterIsInstance<kotlinx.serialization.json.JsonObject>().filter {
                it["call_id"] ==
                    kotlinx.serialization.json.JsonPrimitive("c1")
            }
        assertEquals(2, calls.size)
        assertEquals(
            setOf(
                kotlinx.serialization.json.JsonPrimitive("function_call"),
                kotlinx.serialization.json.JsonPrimitive("function_call_output"),
            ),
            calls
                .map {
                    it["type"]
                }.toSet(),
        )
    }

    @Test fun selfHostedHeaderFollowsExactInvocationAndNeverLeaksIntoCloudDiscovery() =
        runBlocking {
            provider.stream(request.copy(model = BuiltInModel.QWEN_MODEL_ID)).toList()
            provider.stream(request).toList()
            assertEquals(
                listOf("local"),
                requests[0]
                    .first.entries
                    .single {
                        it.key.equals("X-Inference-Provider", true)
                    }.value,
            )
            assertFalse(requests[1].first.keys.any { it.equals("X-Inference-Provider", true) })
            allowCatalog = true
            reply = { respond(it, 200, """{"data":[]}""") }
            provider.contextWindow(BuiltInModel.QWEN_MODEL_ID)
            provider.contextWindow(BuiltInModel.MODEL_ID)
            provider.listModels()
            assertEquals(
                listOf("local"),
                requests[2]
                    .first.entries
                    .single {
                        it.key.equals("X-Inference-Provider", true)
                    }.value,
            )
            assertTrue(
                requests.drop(3).all { (headers, _) ->
                    headers.keys.none { it.equals("X-Inference-Provider", true) }
                },
            )
            assertEquals(5, requests.size)
        }

    @Test fun officialQwenEffortsUseExactWireValuesAndDefaultOmitsTheParameter() =
        runBlocking {
            val efforts = com.helix.core.model.ReasoningEffort.FALLBACK
            for (effort in efforts) {
                val events =
                    provider
                        .stream(
                            request.copy(model = BuiltInModel.QWEN_MODEL_ID, reasoning = effort),
                        ).toList()
                assertTrue(events.any { it is ModelEvent.Completed })
                val body =
                    kotlinx.serialization.json.Json
                        .parseToJsonElement(requests.last().second)
                val encoded = (body as kotlinx.serialization.json.JsonObject)["reasoning_effort"]
                val expected =
                    when (effort) {
                        com.helix.core.model.ReasoningEffort.OFF -> null
                        com.helix.core.model.ReasoningEffort.HIGH -> "xhigh"
                        else -> effort.name.lowercase()
                    }
                assertEquals(expected, (encoded as? kotlinx.serialization.json.JsonPrimitive)?.content)
            }
            assertEquals(efforts.size, requests.size)
        }

    @Test fun textImagesAndFragmentedToolCallsUseExistingAdapterAndAccountHeader() =
        runBlocking {
            reply = { respond(it, 200, TOOL_STREAM) }
            val image = ImageReference(ArtifactRef("fixture-image"), "image/png")
            val schema = "{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"}}}"
            val events =
                provider
                    .stream(
                        request.copy(
                            model = BuiltInModel.QWEN_MODEL_ID,
                            messages = listOf(ModelMessage(ModelRole.USER, "inspect", listOf(image))),
                            tools = listOf(ModelToolSchema(ToolName("read"), "Read fixture", schema)),
                        ),
                    ).toList()
            assertTrue(events.any { it is ModelEvent.ToolCallStarted })
            assertTrue(events.any { it is ModelEvent.ToolCallFinished })
            val fragments = events.filterIsInstance<ModelEvent.ToolArgumentsDelta>()
            val arguments = fragments.joinToString("") { it.jsonFragment }
            assertEquals("{\"path\":\"fixture\"}", arguments)
            assertTrue(events.any { it is ModelEvent.Completed })
            val (headers, body) = requests.single()
            val identity = headers.entries.single { it.key.equals("Authorization", true) }.value
            assertEquals(listOf("Bearer fixture-access"), identity)
            assertEquals(
                listOf(BuiltInModel.CLIENT_ID),
                headers.entries.single { it.key.equals("X-Client-Id", true) }.value,
            )
            assertFalse(headers.keys.any { it.equals("Cookie", true) })
            assertTrue(body.contains("\"model\":\"${BuiltInModel.QWEN_MODEL_ID}\""))
            assertTrue(body.contains("\"stream\":true"))
            assertTrue(body.contains("data:image/png;base64,${ArtifactVisionImageSource.PROBE_IMAGE.base64}"))
            assertTrue(body.contains("\"tools\""))
        }

    @Test fun lunaImageUsesVerifiedImageSourceAndExistingAccountTransport() =
        runBlocking {
            val image = ImageReference(ArtifactRef("fixture-image"), "image/png")
            fixturePixels = LoadedImage("image/png", "A".repeat(3_000_000))
            val messages = List(3) { ModelMessage(ModelRole.USER, "inspect", listOf(image)) }
            for (effort in listOf(ReasoningEffort.OFF, ReasoningEffort.MEDIUM)) {
                val chat = effort == ReasoningEffort.OFF
                reply = { respond(it, 200, if (chat) TEXT_STREAM else RESPONSE_COMPLETED) }
                val events = provider.stream(request.copy(messages = messages, reasoning = effort)).toList()
                assertTrue(events.any { it is ModelEvent.Completed })
                assertFalse(events.any { it is ModelEvent.Error })
                val body = requests.last().second
                assertEquals(3, "data:image/png;base64,".toRegex().findAll(body).count())
                assertTrue(body.length > 8 * 1024 * 1024)
            }
            assertEquals(listOf(BuiltInModel.GENERATION_URL, BuiltInModel.RESPONSES_URL), originalUrls.toList())
        }

    @Test fun oversizedLunaInputReturnsActionableErrorWithoutSending() =
        runBlocking {
            val events =
                provider
                    .stream(
                        request.copy(messages = List(2) { ModelMessage(ModelRole.USER, "文".repeat(180_000)) }),
                    ).toList()
            val error = events.single() as ModelEvent.Error
            assertEquals(ModelErrorCode.PROTOCOL, error.code)
            assertFalse(error.retryable)
            assertTrue(
                error.diagnostic
                    ?.serverMessage
                    .orEmpty()
                    .contains("compact the conversation"),
            )
            assertTrue(requests.isEmpty())
        }

    @Test fun emptyInterruptedCloudStreamIsNeverAutomaticallyRetried() =
        runBlocking {
            reply = { respond(it, 200, "") }
            val events = provider.stream(request).toList()
            val error = events.single() as ModelEvent.Error
            assertFalse(error.retryable)
            assertEquals(false, error.diagnostic?.adapterRetryable)
            assertEquals(1, requests.size)
        }

    @Test fun errorsKeepClassificationAndRetryEligibilityWithoutAdapterReplay() =
        runBlocking {
            val cases =
                listOf(
                    401 to ModelErrorCode.AUTH,
                    404 to ModelErrorCode.PROTOCOL,
                    429 to ModelErrorCode.RATE_LIMITED,
                    502 to ModelErrorCode.SERVER_ERROR,
                    503 to ModelErrorCode.SERVER_ERROR,
                    504 to ModelErrorCode.TIMEOUT,
                )
            for ((status, expected) in cases) {
                reply = {
                    it.responseHeaders.add("Retry-After", "0")
                    respond(it, status, "private server diagnostic")
                }
                val before = requests.size
                val fresh =
                    ProviderFactory({
                        error("No key")
                    }, forbidden, {
                        error("No image")
                    }, builtInWire = BuiltInAccountWire(testAccount(), local)).create(builtInConfig())
                val event = fresh.stream(request).toList().single() as ModelEvent.Error
                assertEquals(expected, event.code)
                assertEquals(status in listOf(429, 502, 503, 504), event.retryable)
                assertEquals(status, event.diagnostic?.httpStatus)
                assertFalse(event.diagnostic.toString().contains("private server diagnostic"))
                // Submitted inference is never replayed, including an authentication rejection.
                assertEquals(before + 1, requests.size)
            }
        }

    @Test fun stoppedBackendReportsTransportFailureWithoutFallbackOrCompletion() =
        runBlocking {
            server.stop(0)
            val event = provider.stream(request).toList().single() as ModelEvent.Error
            assertEquals(ModelErrorCode.TRANSPORT, event.code)
            // The transport cannot prove upstream acceptance; automatic replay is disabled.
            assertFalse(event.retryable)
            assertEquals(com.hilex.app.R.string.builtin_model_service_error, BuiltInModel.errorLabel(event.code.name))
            assertTrue(requests.isEmpty())
        }

    @Test fun allProtocolsKeepImageReselectionTypedThroughStreamAndVisibleLabelsWithoutOpeningWire() =
        runBlocking {
            val image =
                ImageReference(
                    ArtifactRef("fixture-image"),
                    "image/jpeg",
                    ImageBinding("fixture-session", "fixture-message", "a".repeat(64)),
                )
            val privateDetail = "/private/fixture/normalized.jpg synthetic-private-diagnostic"
            for (protocol in ProviderProtocol.entries) {
                val config = imageFixtureConfig(protocol)
                val loads = AtomicInteger()
                val opens = AtomicInteger()
                val rejected =
                    VisionImageSource { actualImage, destination ->
                        assertEquals(image, actualImage)
                        assertEquals(config, destination)
                        loads.incrementAndGet()
                        throw ImageReselectionRequiredException().apply {
                            initCause(IllegalStateException(privateDetail))
                        }
                    }
                val noWire =
                    object : WireClient {
                        override suspend fun open(request: WireRequest): WireResponse {
                            opens.incrementAndGet()
                            error("Image rejection must finish before transport")
                        }
                    }
                val adapter = ProviderFactory({ error("No secret lookup") }, noWire, { rejected }).create(config)
                val events =
                    adapter
                        .stream(
                            ModelRequest(config.model, listOf(ModelMessage(ModelRole.USER, "inspect", listOf(image)))),
                        ).toList()
                val error = events.single() as ModelEvent.Error
                assertEquals("protocol=$protocol", ModelErrorCode.IMAGE_RESELECT_REQUIRED, error.code)
                assertFalse(error.retryable)
                assertEquals(1, loads.get())
                assertEquals(0, opens.get())
                assertFalse(error.toString().contains(privateDetail))
                assertFalse(error.toString().contains("IllegalStateException"))
                assertImageReselectionLabels(error)
            }
            assertTrue("no image rejection may reach the HTTP fixture", requests.isEmpty())
        }

    private fun assertImageReselectionLabels(error: ModelEvent.Error) {
        val state = ModelStreamState()
        state.apply(error)
        val terminal = state.terminal(cancelled = false)
        assertEquals(TurnState.FAILED, terminal.state)
        assertEquals(ModelErrorCode.IMAGE_RESELECT_REQUIRED.name, terminal.errorCode)
        val expectedResource = ConversationR.string.image_reselect_required
        val localizedLabel = "Fixture localized image reselection guidance"
        val labels =
            ChatStatusLabels { resource, arguments ->
                assertEquals(expectedResource, resource)
                assertTrue(arguments.isEmpty())
                localizedLabel
            }
        assertEquals(expectedResource, labels.modelTerminalCodeRes(terminal.errorCode))
        assertEquals(localizedLabel, labels.terminalLabel(terminal.state, terminal.errorCode))
        val connection = ConnectionTestStatus.Failed(1L, 5, error.code, error.retryable)
        assertEquals(expectedResource, ConnectionTestMapping.codeLabel(connection.code))
        assertFalse(connection.retryable)
    }

    private fun imageFixtureConfig(protocol: ProviderProtocol) =
        ProviderConfig(
            "fixture-${protocol.name.lowercase()}",
            "Synthetic image fixture",
            ProviderConnection(
                ProviderProvisioningKind.USER_CONFIGURED,
                ProviderTransport.Network(protocol, NormalizedEndpoint.parse("https://example.invalid/v1")),
                ProviderAuth.None,
            ),
            "fixture-image-model",
            emptyMap(),
            "{}",
        )

    @Test fun redirectsCannotForwardIdentityOrReplayPost() =
        runBlocking {
            val target = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            var hits = 0
            target.createContext("/") {
                hits++
                respond(it, 200, TEXT_STREAM)
            }
            target.start()
            try {
                for (status in listOf(301, 302, 307, 308)) {
                    reply = {
                        it.responseHeaders.add("Location", "http://127.0.0.1:${target.address.port}/leak")
                        respond(it, status, "redirect")
                    }
                    assertTrue(provider.stream(request).toList().single() is ModelEvent.Error)
                }
                assertEquals(4, requests.size)
                assertEquals(0, hits)
            } finally {
                target.stop(0)
            }
        }

    @Test fun unpermittedDirectoryFailsClosedWithoutAnInferenceProbe() =
        runBlocking {
            assertTrue(runCatching { provider.listModels() }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(null, provider.contextWindow(BuiltInModel.MODEL_ID))
            assertTrue(requests.isEmpty())
            assertTrue(runCatching { provider.validateConfiguration() }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(requests.isEmpty())
            val events = provider.stream(request).toList()
            val answer = events.filterIsInstance<ModelEvent.TextDelta>().joinToString("") { it.text }
            assertEquals("OK", answer)
        }

    @Test fun contextWindowUsesOnlyTheAuthenticatedFilteredDirectory() =
        runBlocking {
            allowCatalog = true
            reply =
                {
                    respond(
                        it,
                        200,
                        """{"data":[
                            {"id":"gpt-6-luna","context_length":32768},
                            {"id":"other","context_length":262144}]}""",
                    )
                }
            assertEquals(32768L, provider.contextWindow(BuiltInModel.MODEL_ID))
            assertEquals(1, requests.size)
        }

    @Test fun newlyListedModelUsesTheSamePinnedGatewayWithoutFallback() =
        runBlocking {
            val dynamic = factory.create(builtInConfig().copy(model = "future-model"))
            assertTrue(dynamic.stream(request.copy(model = "future-model")).toList().any { it is ModelEvent.Completed })
            assertTrue(requests.single().second.contains("\"model\":\"future-model\""))
        }

    @Test fun toolResultBackfillRetainsCallIdentityAndUsesSameModel() =
        runBlocking {
            reply = { respond(it, 200, TOOL_STREAM) }
            val input = toolRequest()
            val events = provider.stream(input).toList()
            val started = events.filterIsInstance<ModelEvent.ToolCallStarted>().single()
            assertEquals("read", started.name)
            val fragments = events.filterIsInstance<ModelEvent.ToolArgumentsDelta>()
            val name = ToolName(started.name)
            val call =
                com.helix.core.model.AssistantToolCall(
                    started.id,
                    name,
                    fragments.joinToString("") { it.jsonFragment },
                )
            val assistant = ModelMessage(ModelRole.ASSISTANT, "", toolCalls = listOf(call))
            val result = ModelMessage(ModelRole.TOOL, "fixture-result", toolCallId = started.id, toolName = name)
            reply = { respond(it, 200, TEXT_STREAM) }
            val final = provider.stream(input.copy(messages = input.messages + assistant + result)).toList()
            assertTrue(final.any { it is ModelEvent.Completed })
            val body = requests.last().second
            assertTrue(body.contains("\"tool_call_id\":\"${started.id.value}\""))
            assertTrue(body.contains("fixture-result"))
            assertEquals(2, requests.size)
        }

    @Test fun incompleteToolStreamIsNotCompletedOrReplayed() =
        runBlocking {
            reply = { respond(it, 200, TOOL_STREAM.substringBefore("\"finish_reason\"")) }
            val events = provider.stream(toolRequest()).toList()
            assertTrue(events.any { it is ModelEvent.ToolCallStarted })
            assertFalse(events.any { it is ModelEvent.Completed })
            assertFalse(events.any { it is ModelEvent.ToolCallFinished })
            val stream =
                com.helix.core.agent
                    .ModelStreamState()
            events.forEach { stream.apply(it) }
            org.junit.Assert.assertNull(
                com.helix.core.agent.ModelRecoveryPolicy.retryDelayMillis(
                    provider.allowsEmptyInferenceRetry,
                    0,
                    stream,
                ),
            )
            assertEquals(1, requests.size)
        }

    @Test fun undeclaredLegalToolNameFailsWithoutCallCompletionOrReplay() =
        runBlocking {
            reply = { respond(it, 200, TOOL_STREAM) }
            val events = provider.stream(request).toList()
            assertEquals(ModelErrorCode.PROTOCOL, events.filterIsInstance<ModelEvent.Error>().single().code)
            assertFalse(events.any { it is ModelEvent.ToolCallStarted })
            assertFalse(events.any { it is ModelEvent.ToolCallFinished })
            assertFalse(events.any { it is ModelEvent.Completed })
            assertEquals(1, requests.size)
        }

    private fun toolRequest(): ModelRequest =
        request.copy(
            tools =
                listOf(
                    ModelToolSchema(
                        ToolName("read"),
                        "Read fixture",
                        """{"type":"object","properties":{"path":{"type":"string"}},
                            "required":["path"],"additionalProperties":false}""",
                    ),
                ),
        )

    @Test fun cancellationAfterPartialStreamExitsWithoutCompletionOrRetry() =
        runBlocking {
            reply = {
                it.responseHeaders.add("Content-Type", "text/event-stream")
                it.sendResponseHeaders(200, 0)
                val chunk = "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"partial\"}}]}\n\n"
                it.responseBody.write(chunk.toByteArray())
                it.responseBody.flush()
                release.await(10, TimeUnit.SECONDS)
                it.close()
            }
            val partial = CompletableDeferred<Unit>()
            val events = mutableListOf<ModelEvent>()
            val job =
                launch {
                    provider.stream(request).collect {
                        events += it
                        if (it is ModelEvent.TextDelta) partial.complete(Unit)
                    }
                }
            withTimeout(5_000) {
                partial.await()
                job.cancelAndJoin()
            }
            assertTrue(job.isCancelled)
            assertFalse(events.any { it is ModelEvent.Completed })
            assertEquals(1, requests.size)
        }

    private fun loopbackConfig(): ProviderConfig =
        ProviderConfig(
            "custom",
            "test",
            ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
            NormalizedEndpoint.parse("http://127.0.0.1:${server.address.port}/original"),
            "bound-model",
            mapOf("x-org" to "original-organization"),
            com.helix.core.model
                .SecretAlias("original-alias"),
            "{}",
        )

    @Test fun boundSnapshotRoundTripsControlCharactersInTheDisplayName() {
        val config = loopbackConfig().copy(displayName = "Source\u000cName")
        ProviderTurnSnapshot.requireTarget(ProviderTurnSnapshot.encode(config, config.model), config)
    }

    @Test fun boundApiSendsOnlyToAdmittedPathAndRejectsRevokedConfiguration() =
        runBlocking {
            val original = loopbackConfig()
            val replacement =
                original.copy(
                    connection =
                        original.connection.copy(
                            transport =
                                original.network.copy(
                                    endpoint =
                                        NormalizedEndpoint.parse(
                                            "http://127.0.0.1:${server.address.port}/replacement",
                                        ),
                                ),
                        ),
                )
            val snapshot = ProviderTurnSnapshot.encode(original, original.model)
            var current = original
            val paths = CopyOnWriteArrayList<String>()
            reply = {
                paths += it.requestURI.path
                respond(it, 200, TEXT_STREAM)
            }
            val input = ModelRequest(original.model, request.messages)

            fun bind(config: ProviderConfig): BoundModelProvider {
                ProviderTurnSnapshot.requireTarget(snapshot, config)
                val adapter =
                    com.helix.provider.openai.chat.OpenAiChatProvider(
                        config,
                        { "fixture" },
                        http,
                    ) { error("no image") }
                return BoundModelProvider(adapter, config.model, configurationCurrent = {
                    config.permitsBoundSend(current, true, true)
                }) { null }
            }
            val bound = bind(original)
            assertTrue(bound.stream(input).toList().any { it is ModelEvent.Completed })
            current = replacement
            assertTrue(bound.stream(input).toList().any { it is ModelEvent.Completed })

            suspend fun assertConfigurationFailure(candidate: BoundModelProvider) {
                val error = candidate.stream(input).toList().single() as ModelEvent.Error
                assertEquals(ModelErrorCode.PROTOCOL, error.code)
                assertEquals(ModelFailureDiagnostic.Stage.CONFIGURATION, error.diagnostic?.stage)
                assertEquals(ModelFailureDiagnostic.Reason.INVALID_CONFIGURATION, error.diagnostic?.reason)
                assertFalse(error.retryable)
            }
            org.junit.Assert.assertThrows(
                com.helix.core.agent.ProviderBindingChangedException::class.java,
            ) { bind(replacement) }
            current = replacement.copy(headers = emptyMap())
            assertConfigurationFailure(bound)
            current = replacement.copy(connection = replacement.connection.copy(auth = ProviderAuth.None))
            assertConfigurationFailure(bound)
            assertEquals(List(2) { "/original/chat/completions" }, paths)
            assertTrue(requests.all { it.second.contains("bound-model") })
        }

    @Test fun sizeRecoveryRechecksBoundHeaderAuthorizationBeforeSending() =
        runBlocking {
            val config = loopbackConfig()
            var current = config
            val adapter =
                com.helix.provider.openai.chat.OpenAiChatProvider(
                    config,
                    { "fixture" },
                    http,
                ) { error("no image") }
            val bound =
                BoundModelProvider(adapter, config.model, configurationCurrent = {
                    config.permitsBoundSend(current, true, true)
                }) { null }
            reply = {
                current = config.copy(headers = emptyMap())
                respond(it, 413, "too large")
            }
            val input = historicalAction(5_000, ReasoningEffort.OFF).copy(model = config.model)
            val failure = bound.stream(input).toList().single() as ModelEvent.Error
            assertEquals(ModelFailureDiagnostic.Stage.CONFIGURATION, failure.diagnostic?.stage)
            assertEquals(1, requests.size)
        }

    private fun historicalAction(
        chars: Int,
        reasoning: ReasoningEffort,
    ): ModelRequest {
        val call = AssistantToolCall(ToolCallId("already-done"), ToolName("echo"), "{}")
        return request.copy(
            reasoning = reasoning,
            messages =
                request.messages.map { if (chars == 250_000) it.copy(text = "文".repeat(110_000)) else it } +
                    listOf(
                        ModelMessage(ModelRole.ASSISTANT, "", toolCalls = listOf(call)),
                        ModelMessage(
                            ModelRole.TOOL,
                            "已".repeat(chars) + "\nDelivery facts: completed",
                            toolCallId = call.id,
                            toolName = call.name,
                        ),
                        ModelMessage(ModelRole.USER, "verify without repeating"),
                    ),
        )
    }

    @Test fun localAndHttpSizeRejectionsRecoverOnBothAuthenticatedProtocols() =
        runBlocking {
            for (effort in listOf(ReasoningEffort.OFF, ReasoningEffort.MEDIUM)) {
                val chat = effort == ReasoningEffort.OFF
                val url = if (chat) BuiltInModel.GENERATION_URL else BuiltInModel.RESPONSES_URL
                val success = if (chat) TEXT_STREAM else RESPONSE_COMPLETED
                for (localRejection in listOf(true, false)) {
                    requests.clear()
                    originalUrls.clear()
                    val input = historicalAction(if (localRejection) 250_000 else 5_000, effort)
                    reply = { exchange ->
                        if (!localRejection &&
                            requests.size == 1
                        ) {
                            respond(exchange, 413, "too large")
                        } else {
                            respond(exchange, 200, success)
                        }
                    }
                    val events = provider.stream(input).toList()
                    assertEquals(events.toString(), 1, events.filterIsInstance<ModelEvent.Completed>().size)
                    assertFalse(events.any { it is ModelEvent.Error })
                    assertFalse(events.any { it is ModelEvent.ToolCallStarted || it is ModelEvent.ToolCallFinished })
                    assertEquals(List(if (localRejection) 1 else 2) { url }, originalUrls)
                    if (!localRejection) {
                        val sizes = requests.map { it.second.toByteArray().size }
                        assertTrue(sizes.last() < sizes.first())
                    }
                    assertTrue(requests.all { (headers, _) -> headers.keys.any { it.equals("Authorization", true) } })
                    val body = requests.last().second
                    assertEquals(2, "already-done".toRegex().findAll(body).count())
                    assertTrue(body.contains("Do not replay effects"))
                    assertTrue(body.contains("Delivery facts: completed"))
                    assertTrue(body.contains("verify without repeating"))
                    assertFalse(input.messages[2].text.contains("omitted"))
                }
            }
        }

    @Test fun second413AndIrreducible413KeepServerEvidence() =
        runBlocking {
            for ((input, attempts) in listOf(historicalAction(5_000, ReasoningEffort.OFF) to 2, request to 1)) {
                requests.clear()
                reply = {
                    it.responseHeaders.add("X-Request-Id", "size-${requests.size}")
                    respond(it, 413, "too large")
                }
                val failure = provider.stream(input).toList().single() as ModelEvent.Error
                assertEquals(attempts, requests.size)
                assertEquals(413, failure.diagnostic?.httpStatus)
                assertEquals("size-$attempts", failure.diagnostic?.requestId)
                assertFalse(failure.retryable)
            }
        }

    @Test fun irreducibleLocalRejectionProtectsLatestToolResultOnBothProtocols() =
        runBlocking {
            for (effort in listOf(ReasoningEffort.OFF, ReasoningEffort.MEDIUM)) {
                val history = historicalAction(250_000, effort)
                val input = history.copy(messages = history.messages.dropLast(1))
                val failure = provider.stream(input).toList().single() as ModelEvent.Error
                assertEquals(ModelFailureDiagnostic.Reason.DEPLOYMENT_INPUT_TOO_LARGE, failure.diagnostic?.reason)
                assertEquals(null, failure.diagnostic?.httpStatus)
                assertFalse(failure.retryable)
                assertTrue(requests.isEmpty())
            }
        }

    @Test fun permissionFailureOnReducedSendRemainsTerminal() =
        runBlocking {
            reply = { respond(it, if (requests.size == 1) 413 else 403, "denied") }
            val result = provider.stream(historicalAction(5_000, ReasoningEffort.MEDIUM)).toList()
            val failure = result.single() as ModelEvent.Error
            assertEquals(ModelErrorCode.AUTH, failure.code)
            assertEquals(403, failure.diagnostic?.httpStatus)
            assertFalse(failure.retryable)
            assertEquals(2, requests.size)
        }

    private fun respond(
        exchange: HttpExchange,
        status: Int,
        body: String,
    ) {
        exchange.responseHeaders.add("Content-Type", "text/event-stream")
        exchange.sendResponseHeaders(status, 0)
        exchange.responseBody.use { output ->
            body.chunked(17).forEach {
                output.write(it.toByteArray())
                output.flush()
            }
        }
    }

    private companion object {
        const val RESPONSE_COMPLETED =
            "event: response.completed\n" +
                "data: {\"response\":{\"status\":\"completed\",\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}}\n\n"

        const val LUNA_RESPONSE_TOOL_STREAM =
            """event: response.output_item.added
data: {"output_index":0,"item":{"type":"function_call","call_id":"c1","name":"echo"}}

event: response.function_call_arguments.delta
data: {"output_index":0,"delta":"{}"}

event: response.function_call_arguments.done
data: {"output_index":0,"arguments":"{}"}

event: response.completed
data: {"response":{"status":"completed","usage":{"input_tokens":1,"output_tokens":1}}}

"""

        const val TEXT_STREAM =
            "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"OK\"}}]}\n\n" +
                "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
                "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1}}\n\n" +
                "data: [DONE]\n\n"
        const val TOOL_STREAM =
            "data: {\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{" +
                "\"index\":0,\"id\":\"call_1\",\"type\":\"function\",\"function\":{" +
                "\"name\":\"read\",\"arguments\":\"{\\\"path\\\":\"}}]}}]}\n\n" +
                "data: {\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{\"index\":0," +
                "\"function\":{\"arguments\":\"\\\"fixture\\\"}\"}}]}}]}\n\n" +
                "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n" +
                "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1}}\n\n" +
                "data: [DONE]\n\n"
    }
}
