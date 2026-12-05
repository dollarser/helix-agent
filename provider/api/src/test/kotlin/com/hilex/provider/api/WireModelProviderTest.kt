package com.hilex.provider.api

import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.RunLogScope
import com.hilex.core.model.SecretAlias
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.ToolName
import com.hilex.provider.api.wire.WireBody
import com.hilex.provider.api.wire.WireClient
import com.hilex.provider.api.wire.WireRequest
import com.hilex.provider.api.wire.WireResponse
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class WireModelProviderTest {
    // --- fakes -------------------------------------------------------------

    private class FakeBody(
        bytes: ByteArray,
        chunkSize: Int = 64,
        val closed: BooleanArray = BooleanArray(1),
    ) : WireBody {
        private val data = bytes
        private val chunk = chunkSize

        override suspend fun bytes(): ByteArray = data.copyOf()

        override suspend fun forEachChunk(onChunk: suspend (ByteArray) -> Boolean) {
            var i = 0
            while (i < data.size) {
                val end = minOf(i + chunk, data.size)
                if (!onChunk(data.copyOfRange(i, end))) break
                i = end
            }
        }

        override fun close() {
            closed[0] = true
        }
    }

    /** Delivers [chunks] then throws [failure] mid-stream (no clean EOF). */
    private class FailingBody(
        private val chunks: List<ByteArray>,
        private val failure: IOException,
        val closed: BooleanArray = BooleanArray(1),
    ) : WireBody {
        override suspend fun bytes(): ByteArray = ByteArray(0)

        override suspend fun forEachChunk(onChunk: suspend (ByteArray) -> Boolean) {
            for (c in chunks) {
                if (!onChunk(c)) break
            }
            throw failure
        }

        override fun close() {
            closed[0] = true
        }
    }

    private class FakeWire(
        private val handler: suspend (WireRequest) -> WireResponse,
    ) : WireClient {
        val requests = ArrayList<WireRequest>()
        var ioFailure: IOException? = null

        override suspend fun open(request: WireRequest): WireResponse {
            requests += request
            ioFailure?.let { throw it }
            return handler(request)
        }
    }

    /** Emits the script exactly once: on the first non-empty chunk, or at finish. */
    private class ScriptedDecoder(
        private val perStream: List<ModelEvent> =
            listOf(
                ModelEvent.TextDelta("ok"),
                ModelEvent.Completed("stop"),
            ),
    ) : StreamDecoder {
        private var emitted = false

        override fun feed(chunk: ByteArray): List<ModelEvent> =
            if (chunk.isEmpty() || emitted) {
                emptyList()
            } else {
                emitted = true
                perStream
            }

        override fun finish(): List<ModelEvent> {
            if (emitted) return emptyList()
            emitted = true
            return perStream
        }
    }

    private class TestProvider(
        config: ProviderConfig,
        credentials: CredentialLookup,
        wire: WireClient,
        requestEncoder: RequestEncoder = RequestEncoder { "{}" },
        private val streamResource: String = "chat/completions",
        private val modelsResource: String? = "models",
        private val newTestDecoder: () -> StreamDecoder = { ScriptedDecoder() },
        private val authOf: (String) -> Map<String, String> =
            { value -> mapOf("Authorization" to "Bearer $value") },
    ) : WireModelProvider(
            descriptor =
                ProviderDescriptor(
                    id = config.id,
                    displayName = config.displayName,
                    protocol = config.protocol,
                    model = config.model,
                    endpoint = config.endpoint,
                ),
            credentials = credentials,
            wire = wire,
            encoder = requestEncoder,
            newDecoder = newTestDecoder,
            secretAlias = config.secretAlias,
            extraHeaders = config.headers,
        ) {
        override fun streamPath(): String = streamResource

        override fun modelsPath(): String? = modelsResource

        override fun authHeaders(): Map<String, String> =
            authOf(resolveCredential(credentials, requireNotNull(secretAlias)))
    }

    private fun config(
        endpoint: String = "https://example.test:443/v1",
        headers: Map<String, String> = emptyMap(),
    ): ProviderConfig =
        ProviderConfig(
            id = "p1",
            displayName = "Test",
            protocol = ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
            endpoint = NormalizedEndpoint.parse(endpoint),
            model = "test-model",
            headers = headers,
            secretAlias = SecretAlias("alias_1"),
            capabilitySnapshot = ProviderCapabilities.toJsonString(DEFAULTS),
        )

    private fun okJson(body: String) = WireResponse(200, emptyMap(), FakeBody(body.toByteArray()))

    private fun userMsg() = ModelMessage(ModelRole.USER, "hi")

    private fun request() = ModelRequest("m", listOf(userMsg()))

    private companion object {
        val DEFAULTS =
            ProviderCapabilities(
                streaming = true,
                toolCalls = true,
                parallelToolCalls = false,
                vision = false,
                reasoning = false,
                jsonSchemaOutput = false,
                maxContextTokens = null,
                source = CapabilitySource.PROBED,
            )
    }

    // --- stream ------------------------------------------------------------

    @Test
    fun sizeRetryLogsOnlyAuthorizedExchangesWithinOneAttempt() =
        runBlocking {
            val scope = RunLogScope("session", "turn", "call", attempt = 3)
            val history =
                ModelMessage(
                    ModelRole.TOOL,
                    "private".repeat(300),
                    toolCallId = ToolCallId("tool"),
                    toolName = ToolName("read"),
                )
            val request = request().copy(messages = listOf(history, userMsg()))
            for (allow in listOf(true, false)) {
                val events = mutableListOf<String>()
                val statuses = mutableListOf<Int>()
                val observer =
                    WireExchangeObservation(scope) { actual, event, fields, _ ->
                        assertEquals(scope, actual)
                        assertFalse(fields.toString().contains("private"))
                        events += "$event/${fields.getValue("exchange")}"
                        fields["httpStatus"]?.let { statuses += it.toString().toInt() }
                    }
                val wire =
                    FakeWire { submitted ->
                        if (requireNotNull(submitted.body).size > 1000) {
                            WireResponse(413, emptyMap(), FakeBody(ByteArray(0)))
                        } else {
                            okJson("ok")
                        }
                    }
                val provider = TestProvider(config(), { "x" }, wire, RequestEncoder { it.messages.first().text })
                val authorization =
                    SizeRetryAuthorization { if (allow) null else ModelEvent.Error(ModelErrorCode.PROTOCOL, false) }
                val terminal =
                    kotlinx.coroutines.withContext(
                        observer + authorization,
                    ) { provider.stream(request).toList().last() }
                val first = listOf("model.exchange_started/1", "model.exchange_finished/1")
                if (allow) {
                    assertTrue(terminal is ModelEvent.Completed)
                    assertEquals(
                        first +
                            listOf(
                                "model.exchange_retry_scheduled/1",
                                "model.exchange_started/2",
                                "model.exchange_finished/2",
                            ),
                        events,
                    )
                    assertEquals(listOf(413, 200), statuses)
                } else {
                    assertTrue(terminal is ModelEvent.Error)
                    assertEquals(first, events)
                    assertEquals(listOf(413), statuses)
                }
                assertEquals(statuses.size, wire.requests.size)
            }
        }

    @Test
    fun imageReselectionFailureDoesNotOpenWireOrLoseItsActionableCode() =
        runBlocking {
            val wire = FakeWire { error("An unverified image must not leave the device") }
            val provider =
                TestProvider(
                    config(),
                    { "x" },
                    wire,
                    requestEncoder = {
                        throw com.hilex.core.model
                            .ImageReselectionRequiredException()
                    },
                )
            assertEquals(
                listOf(ModelEvent.Error(ModelErrorCode.IMAGE_RESELECT_REQUIRED, false)),
                provider.stream(request()).toList(),
            )
            assertTrue(wire.requests.isEmpty())
        }

    @Test
    fun streamEmitsDecoderEventsAndClosesBody() =
        runBlocking {
            val closed = BooleanArray(1)
            val wire =
                FakeWire {
                    WireResponse(
                        200,
                        emptyMap(),
                        FakeBody("payload".toByteArray(), closed = closed),
                    )
                }
            val provider = TestProvider(config(), { "x" }, wire)
            val events = provider.stream(request()).toList()
            assertEquals(
                listOf<ModelEvent>(ModelEvent.TextDelta("ok"), ModelEvent.Completed("stop")),
                events,
            )
            assertTrue(closed[0])
            val sent = wire.requests.single()
            assertEquals("https://example.test/v1/chat/completions", sent.url)
            assertEquals("POST", sent.method)
            assertEquals("application/json", sent.headers["Content-Type"])
            assertEquals("Bearer x", sent.headers["Authorization"])
            assertEquals("{}", String(sent.body!!))
        }

    @Test
    fun non2xxMapsToErrorTerminal() =
        runBlocking {
            val wire = FakeWire { WireResponse(401, emptyMap(), FakeBody("denied".toByteArray())) }
            val provider = TestProvider(config(), { "x" }, wire)
            val events = provider.stream(request()).toList()
            val failure = events.single() as ModelEvent.Error
            assertEquals(ModelErrorCode.AUTH, failure.code)
            assertEquals(false, failure.retryable)
            org.junit.Assert.assertNotNull(failure.diagnostic)
        }

    @Test
    fun throttledMapsToRetryableError() =
        runBlocking {
            val wire = FakeWire { WireResponse(429, emptyMap(), FakeBody(ByteArray(0))) }
            val provider = TestProvider(config(), { "x" }, wire)
            val events = provider.stream(request()).toList()
            val failure = events.single() as ModelEvent.Error
            assertEquals(ModelErrorCode.RATE_LIMITED, failure.code)
            assertEquals(true, failure.retryable)
            org.junit.Assert.assertNotNull(failure.diagnostic)
        }

    @Test
    fun ioFailureMapsToTransport() =
        runBlocking {
            val wire = FakeWire { error("unused") }
            wire.ioFailure = IOException("dns")
            val provider = TestProvider(config(), { "x" }, wire)
            val events = provider.stream(request()).toList()
            val failure = events.single() as ModelEvent.Error
            assertEquals(ModelErrorCode.TRANSPORT, failure.code)
            assertEquals(false, failure.retryable)
            org.junit.Assert.assertNotNull(failure.diagnostic)
        }

    @Test
    fun timeoutFailureMapsToTimeout() =
        runBlocking {
            val wire = FakeWire { error("unused") }
            wire.ioFailure = SocketTimeoutException("stalled")
            val provider = TestProvider(config(), { "x" }, wire)
            val events = provider.stream(request()).toList()
            val failure = events.single() as ModelEvent.Error
            assertEquals(ModelErrorCode.TIMEOUT, failure.code)
            assertEquals(false, failure.retryable)
            org.junit.Assert.assertNotNull(failure.diagnostic)
        }

    @Test
    fun midStreamTimeoutBeforeTerminalMapsToTimeoutTerminal() =
        runBlocking {
            val closed = BooleanArray(1)
            val wire =
                FakeWire {
                    WireResponse(
                        200,
                        emptyMap(),
                        FailingBody(emptyList(), SocketTimeoutException("stalled"), closed),
                    )
                }
            val provider = TestProvider(config(), { "x" }, wire)
            val events = provider.stream(request()).toList()
            val failure = events.single() as ModelEvent.Error
            assertEquals(ModelErrorCode.TIMEOUT, failure.code)
            assertEquals(false, failure.retryable)
            org.junit.Assert.assertNotNull(failure.diagnostic)
            assertTrue(closed[0])
        }

    @Test
    fun midStreamFailureAfterTerminalIsNotADoubleTerminal() =
        runBlocking {
            val wire =
                FakeWire {
                    WireResponse(
                        200,
                        emptyMap(),
                        FailingBody(listOf("x".toByteArray()), SocketTimeoutException("stalled")),
                    )
                }
            val provider = TestProvider(config(), { "x" }, wire)
            val events = provider.stream(request()).toList()
            assertEquals(
                listOf<ModelEvent>(ModelEvent.TextDelta("ok"), ModelEvent.Completed("stop")),
                events,
            )
        }

    @Test fun hilexUnknownSubmissionAndInterruptedBodyNeverReplay() =
        runBlocking {
            for (resource in listOf("chat/completions", "responses")) {
                for (problem in listOf(IOException("unknown submit"), SocketTimeoutException("unknown submit"))) {
                    val openWire = FakeWire { error("No response was received") }
                    openWire.ioFailure = problem
                    val openProvider =
                        TestProvider(
                            config("https://api.hilex.me/v1"),
                            { "x" },
                            openWire,
                            streamResource = resource,
                        )
                    val openError = openProvider.stream(request()).toList().single() as ModelEvent.Error
                    assertEquals(false, openError.retryable)
                    assertEquals(false, openError.diagnostic?.adapterRetryable)
                    assertEquals(1, openWire.requests.size)
                    val closed = BooleanArray(1)
                    val bodyWire =
                        FakeWire {
                            WireResponse(200, emptyMap(), FailingBody(listOf("x".toByteArray()), problem, closed))
                        }
                    val bodyProvider =
                        TestProvider(
                            config("https://api.hilex.me/v1"),
                            { "x" },
                            bodyWire,
                            streamResource = resource,
                            newTestDecoder = { ScriptedDecoder(listOf(ModelEvent.TextDelta("partial"))) },
                        )
                    val bodyEvents = bodyProvider.stream(request()).toList()
                    val bodyError = bodyEvents.last() as ModelEvent.Error
                    assertEquals(false, bodyError.retryable)
                    assertEquals(false, bodyError.diagnostic?.adapterRetryable)
                    assertEquals(1, bodyWire.requests.size)
                    assertTrue(closed[0])
                    assertTrue(bodyEvents.none { it is ModelEvent.Completed })
                }
            }
        }

    @Test
    fun malformedDecoderStructureHasEvidenceAndStopsReading() =
        runBlocking {
            val body = FakeBody("x".repeat(1000).toByteArray())
            val wire = FakeWire { WireResponse(200, emptyMap(), body) }
            val provider =
                TestProvider(config(), { "x" }, wire, newTestDecoder = {
                    object : StreamDecoder {
                        override fun feed(chunk: ByteArray): List<ModelEvent> =
                            throw IllegalArgumentException("PRIVATE_PAYLOAD")

                        override fun finish(): List<ModelEvent> = error("Failed decoder must not finish twice")
                    }
                })
            val failure = provider.stream(request()).toList().single() as ModelEvent.Error
            assertEquals(ModelErrorCode.PROTOCOL, failure.code)
            assertFalse(failure.retryable)
            assertEquals(com.hilex.core.model.ModelFailureDiagnostic.Reason.INVALID_SCHEMA, failure.diagnostic?.reason)
            assertEquals(1L, failure.diagnostic?.receivedChunks)
            assertTrue(body.closed[0])
            assertFalse(failure.toString().contains("PRIVATE_PAYLOAD"))
        }

    @Test
    fun deploymentRejectionsAreDistinguishableWithoutServerTextOrAnHttpStatus() {
        runBlocking {
            for (reason in com.hilex.provider.api.wire.WireRequestRejectedException.Reason.entries) {
                val wire =
                    FakeWire {
                        throw com.hilex.provider.api.wire
                            .WireRequestRejectedException(reason)
                    }
                val provider = TestProvider(config(), { "x" }, wire)
                val failure = provider.stream(request()).toList().single() as ModelEvent.Error
                val diagnostic = requireNotNull(failure.diagnostic)
                assertEquals(ModelErrorCode.PROTOCOL, failure.code)
                assertFalse(failure.retryable)
                assertEquals(com.hilex.core.model.ModelFailureDiagnostic.Stage.CONFIGURATION, diagnostic.stage)
                val expected = if (reason.name == "INVALID_REQUEST") "INVALID_CONFIGURATION" else "DEPLOYMENT_$reason"
                assertEquals(expected, diagnostic.reason.name)
                assertEquals(null, diagnostic.httpStatus)
            }
        }
    }

    @Test
    fun headerCollisionIsAConfigurationError() {
        runBlocking {
            val wire = FakeWire { okJson("") }
            // `anthropic-version` is allowed by the user-header allowlist (no
            // credential-looking part) but is owned by the protocol auth layer:
            // a case-insensitive collision is a configuration error.
            val provider =
                TestProvider(
                    config(headers = mapOf("anthropic-version" to "2099-01-01")),
                    { "x" },
                    wire,
                    authOf =
                        { value ->
                            mapOf(
                                "Authorization" to "Bearer $value",
                                "anthropic-version" to "2023-06-01",
                            )
                        },
                )
            val failure = provider.stream(request()).toList().single() as ModelEvent.Error
            assertFalse(failure.retryable)
            assertEquals(com.hilex.core.model.ModelFailureDiagnostic.Stage.CONFIGURATION, failure.diagnostic?.stage)
            assertEquals(
                com.hilex.core.model.ModelFailureDiagnostic.Reason.INVALID_CONFIGURATION,
                failure.diagnostic?.reason,
            )
            assertTrue(wire.requests.isEmpty())
        }
    }

    @Test
    fun missingCredentialFailsClosed() {
        runBlocking {
            val wire = FakeWire { okJson("") }
            val provider =
                TestProvider(
                    config(),
                    { throw IOException("alias not found") },
                    wire,
                )
            assertThrows(IOException::class.java) {
                runBlocking { provider.stream(request()).toList() }
            }
        }
    }

    // --- listModels ----------------------------------------------------------

    @Test
    fun modelListBodyReadFailureIsMappedAndClosed() =
        runBlocking {
            var closed = false
            val body =
                object : WireBody {
                    override suspend fun bytes(): ByteArray = throw IOException("body read failed")

                    override suspend fun forEachChunk(onChunk: suspend (ByteArray) -> Boolean) = error("unused")

                    override fun close() {
                        closed = true
                    }
                }
            val provider = TestProvider(config(), { "x" }, FakeWire { WireResponse(200, emptyMap(), body) })
            val result = provider.listModels() as ModelCatalogResult.Failed
            assertEquals(ModelErrorCode.TRANSPORT, result.code)
            assertTrue(closed)
        }

    @Test
    fun modelListParsesOpenAiShape() =
        runBlocking {
            val wire = FakeWire { okJson("{\"data\":[{\"id\":\"a\"},{\"id\":\"b\"}]}") }
            val provider = TestProvider(config(), { "x" }, wire)
            val result = provider.listModels()
            assertEquals(ModelCatalogResult.Listed(listOf("a", "b")), result)
            val sent = wire.requests.single()
            assertEquals("GET", sent.method)
            assertEquals("https://example.test/v1/models", sent.url)
            assertEquals("Bearer x", sent.headers["Authorization"])
        }

    @Test
    fun successfulEmptyDirectoryIsListedButDoesNotValidateAGeneratingSource() =
        runBlocking {
            val wire = FakeWire { okJson("""{"data":[]}""") }
            val provider = TestProvider(config(), { "x" }, wire)
            assertEquals(ModelCatalogResult.Listed(emptyList()), provider.listModels())
            assertTrue(provider.validateConfiguration() is ProviderCheckResult.Failed)
            assertTrue(wire.requests.all { it.method == "GET" })
        }

    @Test
    fun modelListClosesBodyOnFailure() =
        runBlocking {
            val closed = BooleanArray(1)
            val wire =
                FakeWire {
                    WireResponse(
                        404,
                        emptyMap(),
                        FakeBody("missing".toByteArray(), closed = closed),
                    )
                }
            val provider = TestProvider(config(), { "x" }, wire)
            val result = provider.listModels()
            assertTrue(closed[0])
            assertEquals(
                ModelCatalogResult.Failed(ModelErrorCode.PROTOCOL, "HTTP 404 on /models", false),
                result,
            )
        }

    @Test
    fun modelListMalformedJsonFailsClosed() =
        runBlocking {
            val wire = FakeWire { okJson("not json") }
            val provider = TestProvider(config(), { "x" }, wire)
            val result = provider.listModels()
            assertTrue(result is ModelCatalogResult.Failed)
            assertEquals(ModelErrorCode.PROTOCOL, (result as ModelCatalogResult.Failed).code)
        }

    @Test
    fun modelListIoFailureIsRetryableTransport() =
        runBlocking {
            val wire = FakeWire { error("unused") }
            wire.ioFailure = IOException("refused")
            val provider = TestProvider(config(), { "x" }, wire)
            val result = provider.listModels()
            assertEquals(
                ModelCatalogResult.Failed(ModelErrorCode.TRANSPORT, "Model directory transport: IO", true),
                result,
            )
        }

    @Test
    fun modelListTransportDiagnosticIsCategorizedWithoutExceptionContent() =
        runBlocking {
            val failures =
                listOf(
                    java.net.UnknownHostException("secret host and credential") to "DNS",
                    javax.net.ssl.SSLException("secret certificate URL") to "TLS",
                    java.net.ConnectException("secret destination") to "CONNECTION",
                    IOException("secret response") to "IO",
                )
            for ((failure, reason) in failures) {
                val wire = FakeWire { error("unused") }
                wire.ioFailure = failure
                val result = TestProvider(config(), { "secret-token" }, wire).listModels()
                assertEquals(
                    ModelCatalogResult.Failed(ModelErrorCode.TRANSPORT, "Model directory transport: $reason", true),
                    result,
                )
            }
        }

    @Test
    fun modelListWithoutEndpointIsUnsupported() =
        runBlocking {
            val wire = FakeWire { okJson("") }
            val provider = TestProvider(config(), { "x" }, wire, modelsResource = null)
            assertEquals(ModelCatalogResult.Unsupported, provider.listModels())
        }

    // --- validateConfiguration ----------------------------------------------

    @Test
    fun validationDelegatesToModelListWhenAvailable() =
        runBlocking {
            val wire = FakeWire { okJson("{\"data\":[{\"id\":\"a\"}]}") }
            val provider = TestProvider(config(), { "x" }, wire)
            assertEquals(ProviderCheckResult.Ok, provider.validateConfiguration())
        }

    @Test
    fun validationWithoutModelsUsesMinimalStream() =
        runBlocking {
            val wire = FakeWire { okJson("") }
            val provider = TestProvider(config(), { "x" }, wire, modelsResource = null)
            assertEquals(ProviderCheckResult.Ok, provider.validateConfiguration())
            val sent = wire.requests.single()
            assertEquals("https://example.test/v1/chat/completions", sent.url)
        }

    @Test
    fun validationWithoutModelsPropagatesStreamError() =
        runBlocking {
            val wire = FakeWire { WireResponse(401, emptyMap(), FakeBody(ByteArray(0))) }
            val provider = TestProvider(config(), { "x" }, wire, modelsResource = null)
            val result = provider.validateConfiguration()
            assertTrue(result is ProviderCheckResult.Failed)
            assertEquals(ModelErrorCode.AUTH, (result as ProviderCheckResult.Failed).code)
        }

    // --- url joining ---------------------------------------------------------

    @Test
    fun urlJoiningHandlesPathShapes() =
        runBlocking {
            val wire = FakeWire { okJson("") }
            val noPath = TestProvider(config(endpoint = "https://example.test:443"), { "x" }, wire)
            noPath.stream(request()).toList()
            assertEquals("https://example.test/chat/completions", wire.requests.single().url)
            val trailing =
                TestProvider(config(endpoint = "https://example.test:443/v1/"), { "x" }, wire)
            trailing.stream(request()).toList()
            assertEquals("https://example.test/v1/chat/completions", wire.requests.last().url)
        }
}
