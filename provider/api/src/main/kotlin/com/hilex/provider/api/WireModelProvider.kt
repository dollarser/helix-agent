package com.hilex.provider.api

import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelFailureDiagnostic.Reason
import com.hilex.core.model.ModelFailureDiagnostic.Stage
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SecretAlias
import com.hilex.provider.api.wire.WireClient
import com.hilex.provider.api.wire.WireRequest
import com.hilex.provider.api.wire.WireRequestRejectedException
import com.hilex.provider.api.wire.WireResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.toList
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * Shared transport skeleton of the protocol providers (HXA-025): encode → open →
 * non-2xx mapping → decode loop → finish, plus the model-list helper. The
 * protocol-specific pieces (request encoding, stream decoding, auth headers,
 * resource paths) are injected by the concrete providers in the adapter
 * modules — the protocol island discipline (no cross-protocol fallback) is
 * preserved: this base never guesses a different protocol after a failure.
 *
 * [stream] maps every transport outcome onto the stream contract (HXA-021):
 * - non-2xx HTTP → one terminal [ModelEvent.Error] from [mapHttpStatus];
 * - connection-level [java.io.IOException] → [ModelErrorCode.TRANSPORT]
 *   (retryable: DNS/TLS/peer reset are connection-level per the doc 02 mapping);
 *   [java.net.SocketTimeoutException] → [ModelErrorCode.TIMEOUT] (retryable);
 * - 2xx → the decoder's event sequence, which ends with a terminal (the
 *   decoders guarantee exactly one).
 *
 * The response body is always closed in a `finally`, including on
 * cancellation of the collecting coroutine.
 */
@Suppress("TooManyFunctions") // shared HTTP transport and optional model metadata
public abstract class WireModelProvider(
    override val descriptor: ProviderDescriptor,
    protected val credentials: CredentialLookup,
    protected val wire: WireClient,
    protected val encoder: RequestEncoder,
    protected val newDecoder: () -> StreamDecoder,
    protected val secretAlias: SecretAlias?,
    protected val extraHeaders: Map<String, String>,
) : ModelProvider {
    override val allowsEmptyInferenceRetry: Boolean get() = true

    @Volatile private var discoveredMetadata: Map<String, ModelMetadata> = emptyMap()

    override suspend fun modelMetadata(): Map<String, ModelMetadata> = discoveredMetadata

    /**
     * The streaming resource path (e.g. `/chat/completions`), appended to the
     * endpoint's path. The endpoint path is the API root (e.g. `/v1`); the
     * catalog templates (HXA-026) prefill it accordingly.
     */
    protected abstract fun streamPath(): String

    /** The model-list resource path; `null` when the service has no list endpoint. */
    protected open fun modelsPath(): String? = null

    /**
     * The protocol's authentication headers, resolved at call time from
     * [secretAlias] via [credentials] (a lookup failure throws and the request
     * is never sent). Must not return transport names (`host`, `content-length`)
     * — the allowlist-validated [extraHeaders] already covers the user layer.
     */
    protected abstract fun authHeaders(): Map<String, String>

    /**
     * The connection-level exceptions caught below are INTENTIONALLY converted
     * into the terminal [ModelEvent.Error] event (the HXA-021 stream contract
     * is total: a stream ends in a terminal, it never throws transport
     * failures at the collector). Structural diagnostics retain the failure stage
     * and category without exception messages or response content.
     *
     * The flow is collected with [flowOn] on [Dispatchers.IO]: the wire reads
     * are blocking and the emission must therefore happen on the IO dispatcher;
     * the collector receives events on ITS OWN context (the flow machinery
     * bridges the dispatchers) — without this, collecting from a blocking
     * context (e.g. `runBlocking` on the main thread, as the HXA-027 device
     * smoke does) violates the SafeCollector cross-context emission check.
     */
    @Suppress("SwallowedException") // connection exception converted to the terminal Error event
    override fun stream(request: ModelRequest): Flow<ModelEvent> =
        flow {
            var projection = request
            var rejected: ModelEvent.Error? = null
            var rejectedBytes = 0
            while (true) {
                val evidence = WireFailureEvidence()
                val (prepared, encodedProjection) =
                    try {
                        prepareRequest(projection)
                    } catch (_: com.hilex.core.model.ImageReselectionRequiredException) {
                        emit(ModelEvent.Error(ModelErrorCode.IMAGE_RESELECT_REQUIRED, false))
                        return@flow
                    } catch (_: IllegalArgumentException) {
                        emit(
                            ModelEvent.Error(
                                ModelErrorCode.PROTOCOL,
                                false,
                                evidence.failure(
                                    Stage.CONFIGURATION,
                                    Reason.INVALID_CONFIGURATION,
                                    false,
                                ),
                            ),
                        )
                        return@flow
                    }
                val bytes = requireNotNull(prepared.body).size
                if (rejected != null && bytes >= rejectedBytes) {
                    emit(rejected)
                    return@flow
                }
                if (rejected != null) {
                    currentCoroutineContext()[SizeRetryAuthorization]?.rejection?.invoke()?.let {
                        emit(it)
                        return@flow
                    }
                }
                val failure =
                    observedExchange(prepared, encodedProjection, evidence, rejected) { emit(it) } ?: return@flow
                val recoverable = rejected == null && mayReduce(failure, evidence)
                val smaller = if (recoverable) request.reducedAfterSizeRejection() else null
                if (smaller == null) {
                    emit(failure)
                    return@flow
                }
                currentCoroutineContext().ensureActive()
                rejected = failure
                rejectedBytes = bytes
                projection = smaller
            }
        }.flowOn(Dispatchers.IO)

    private suspend fun observedExchange(
        prepared: WireRequest,
        projection: ModelRequest,
        evidence: WireFailureEvidence,
        rejected: ModelEvent.Error?,
        emit: suspend (ModelEvent) -> Unit,
    ): ModelEvent.Error? {
        val context = currentCoroutineContext()
        val attempt = if (rejected == null) 1 else 2
        context[ToolDeliveryObservation]?.record?.invoke(attempt, false, projection)
        val observer = context[WireExchangeObservation]
        return if (observer == null) {
            exchange(prepared, projection, evidence, attempt, emit)
        } else {
            observer.exchange(attempt, rejected, evidence, emit) { publish ->
                exchange(prepared, projection, evidence, attempt, publish)
            }
        }
    }

    private fun prepareRequest(request: ModelRequest): Pair<WireRequest, ModelRequest> {
        val encoded = encoder.encodeObserved(request)
        return WireRequest("POST", wireUrl(streamPath()), headersFor(), encoded.body.toByteArray(Charsets.UTF_8)) to
            encoded.projection
    }

    private fun mayReduce(
        failure: ModelEvent.Error,
        evidence: WireFailureEvidence,
    ): Boolean =
        descriptor.protocol in SIZE_RECOVERY_PROTOCOLS && failure.isSizeRejection() && evidence.allowsSizeRecovery

    @Suppress("ReturnCount") // Only wire.open is inside the transport catches; collector exceptions propagate.
    private suspend fun exchange(
        prepared: WireRequest,
        request: ModelRequest,
        evidence: WireFailureEvidence,
        attempt: Int,
        emit: suspend (ModelEvent) -> Unit,
    ): ModelEvent.Error? {
        evidence.requestHeaders(prepared.headers)
        val receipt = BodyWriteReceipt(prepared)

        suspend fun recordSubmission() {
            if (receipt.written) {
                currentCoroutineContext()[ToolDeliveryObservation]?.record?.invoke(
                    attempt,
                    true,
                    request,
                )
            }
        }
        val response =
            try {
                kotlinx.coroutines.withContext(receipt) { wire.open(prepared) }
            } catch (error: WireRequestRejectedException) {
                return ModelEvent.Error(
                    ModelErrorCode.PROTOCOL,
                    false,
                    evidence
                        .failure(
                            Stage.CONFIGURATION,
                            error.reason.diagnosticReason,
                            false,
                        ).copy(serverMessage = error.reason.guidance),
                )
            } catch (error: IOException) {
                recordSubmission()
                return evidence.transport(error, Stage.CONNECT)
            }
        return try {
            recordSubmission()
            evidence.response = response
            if (response.status in 200..299) {
                readResponse(response, evidence, request, emit)
                null
            } else {
                evidence.httpError()
            }
        } finally {
            response.body.close()
        }
    }

    /** Override only for request-scoped protocol decoding state; never share it across streams. */
    protected open fun decoderFor(request: ModelRequest): StreamDecoder = newDecoder()

    private suspend fun readResponse(
        response: WireResponse,
        evidence: WireFailureEvidence,
        request: ModelRequest,
        emit: suspend (ModelEvent) -> Unit,
    ) {
        val decoder = decoderFor(request)
        var terminalEmitted = false
        var failed = false

        suspend fun feedEvents(events: List<ModelEvent>) {
            for (event in events) {
                val annotated =
                    if (event is ModelEvent.Error && event.diagnostic == null) {
                        evidence.annotate(event, decoder.failure)
                    } else {
                        event
                    }
                emit(cloudStreamFailure(annotated))
                if (event is ModelEvent.Error) failed = true
                if (isTerminalEvent(event)) {
                    terminalEmitted = true
                }
            }
        }
        try {
            response.body.forEachChunk { chunk ->
                evidence.bytes += chunk.size
                evidence.chunks++
                feedEvents(decodeEvents(evidence) { decoder.feed(chunk) })
                !decoder.protocolEnded && !failed
            }
            if (!failed) feedEvents(decodeEvents(evidence) { decoder.finish() })
        } catch (error: SocketTimeoutException) {
            if (!terminalEmitted) emit(cloudStreamFailure(evidence.transport(error, Stage.STREAM)))
        } catch (error: IOException) {
            if (!terminalEmitted) emit(cloudStreamFailure(evidence.transport(error, Stage.STREAM)))
        }
    }

    /** An interrupted submitted cloud inference is not safe to replay, even before text arrives. */
    private fun cloudStreamFailure(event: ModelEvent): ModelEvent {
        val cloudEndpoint =
            wireUrl(streamPath()) in
                setOf(
                    "https://api.hilex.me/v1/chat/completions",
                    "https://api.hilex.me/v1/responses",
                )
        return if (cloudEndpoint && event is ModelEvent.Error) {
            event.copy(retryable = false, diagnostic = event.diagnostic?.copy(adapterRetryable = false))
        } else {
            event
        }
    }

    private fun isTerminalEvent(event: ModelEvent) =
        event is ModelEvent.Completed || event is ModelEvent.Refusal || event is ModelEvent.Error

    private fun decodeEvents(
        evidence: WireFailureEvidence,
        decode: () -> List<ModelEvent>,
    ): List<ModelEvent> =
        try {
            decode()
        } catch (_: IllegalArgumentException) {
            // Only the pure decoder is inside this boundary, never collector/persistence failures.
            listOf(
                ModelEvent.Error(
                    ModelErrorCode.PROTOCOL,
                    false,
                    evidence.failure(
                        Stage.STREAM,
                        com.hilex.core.model.ModelFailureDiagnostic.Reason.INVALID_SCHEMA,
                        false,
                    ),
                ),
            )
        }

    override suspend fun contextWindow(model: String): Long? {
        val path = modelsPath() ?: return null
        val endpoint = descriptor.endpoint
        val serverUrl =
            if (endpoint.path.trimEnd('/') in listOf("", "/v1") &&
                descriptor.residence != com.hilex.core.model.ProviderResidence.PUBLIC_CLOUD
            ) {
                endpoint.origin + "/get_server_info"
            } else {
                null
            }
        return ContextWindowDiscovery.read(wire, headersFor(), wireUrl(path), serverUrl, model)
    }

    override suspend fun listModels(): ModelCatalogResult {
        val path = modelsPath() ?: return ModelCatalogResult.Unsupported
        return ModelCatalogDiscovery.fetch(wire, wireUrl(path), headersFor()).also { result ->
            discoveredMetadata =
                if (result is ModelCatalogResult.Listed) {
                    result.models.associateWith { id ->
                        ModelMetadata(
                            purposes = result.purposes[id].orEmpty(),
                            maxOutputTokens = result.outputLimits[id],
                        )
                    }
                } else {
                    emptyMap()
                }
        }
    }

    override suspend fun validateConfiguration(): ProviderCheckResult {
        if (modelsPath() != null) {
            return when (val result = listModels()) {
                is ModelCatalogResult.Listed -> {
                    if (result.models.isEmpty()) {
                        ProviderCheckResult.Failed(ModelErrorCode.PROTOCOL, "Model directory is empty", false)
                    } else {
                        ProviderCheckResult.Ok
                    }
                }

                is ModelCatalogResult.Unsupported -> {
                    ProviderCheckResult.Ok
                }

                is ModelCatalogResult.Failed -> {
                    ProviderCheckResult.Failed(result.code, result.detail, result.retryable)
                }
            }
        }
        // Services without a model list (the official Anthropic API) are
        // checked with a minimal stream instead: transport + auth + the stream
        // contract in one bounded call.
        return validateByStream()
    }

    private suspend fun validateByStream(): ProviderCheckResult {
        var ioFailureResult: ProviderCheckResult? = null
        val events: List<ModelEvent> =
            try {
                stream(
                    ModelRequest(
                        model = descriptor.model,
                        messages = listOf(ModelMessage(ModelRole.USER, "ping")),
                        maxOutputTokens = VALIDATION_MAX_OUTPUT_TOKENS,
                    ),
                ).toList()
            } catch (e: SocketTimeoutException) {
                ioFailureResult = ioFailureCheck(ModelErrorCode.TIMEOUT, e)
                emptyList()
            } catch (e: IOException) {
                ioFailureResult = ioFailureCheck(ModelErrorCode.TRANSPORT, e)
                emptyList()
            }
        val failed = ioFailureResult
        if (failed != null) return failed
        val error = events.filterIsInstance<ModelEvent.Error>().firstOrNull()
        return when {
            error != null -> {
                ProviderCheckResult.Failed(
                    error.code,
                    boundedDetail("validation stream failed: ${error.code}"),
                    error.retryable,
                )
            }

            events.any { it is ModelEvent.Completed || it is ModelEvent.Refusal } -> {
                ProviderCheckResult.Ok
            }

            else -> {
                ProviderCheckResult.Failed(
                    ModelErrorCode.PROTOCOL,
                    boundedDetail("validation stream had no terminal"),
                    retryable = true,
                )
            }
        }
    }

    /**
     * Joins the endpoint's API root with the protocol resource path. The
     * default port for the scheme is omitted from the wire URL (canonical
     * form), and IPv6 literals are bracketed.
     */
    protected fun wireUrl(resource: String): String {
        val endpoint = descriptor.endpoint
        val hostPart =
            if (endpoint.host.contains(':')) {
                "[${endpoint.host}]"
            } else {
                endpoint.host
            }
        val authority =
            if (endpoint.port == defaultPortFor(endpoint.scheme)) {
                hostPart
            } else {
                "$hostPart:${endpoint.port}"
            }
        val joined =
            when {
                endpoint.path.isEmpty() -> "/$resource"
                endpoint.path.endsWith("/") -> "${endpoint.path}$resource"
                else -> "${endpoint.path}/$resource"
            }
        return "${endpoint.scheme}://$authority$joined"
    }

    /**
     * Merges user headers, the protocol auth headers and the content type; any
     * case-insensitive name collision is a configuration error (fail closed —
     * a silent override of an auth header would be a credential bug).
     */
    private fun headersFor(): Map<String, String> {
        val merged = LinkedHashMap<String, String>()
        val layers: List<Map<String, String>> = listOf(extraHeaders, authHeaders())
        layers.forEach { layer ->
            layer.forEach { (name, value) ->
                val clash = merged.any { it.key.equals(name, ignoreCase = true) }
                require(!clash) { "duplicate provider header: $name" }
                merged[name] = value
            }
        }
        require(!merged.any { it.key.equals("Content-Type", ignoreCase = true) }) {
            "the content type is fixed by the protocol (application/json)"
        }
        merged["Content-Type"] = "application/json"
        return merged
    }

    internal companion object {
        const val VALIDATION_MAX_OUTPUT_TOKENS = 8L

        private fun defaultPortFor(scheme: String): Int = if (scheme == "https") 443 else 80
    }
}

/** File-private IO-failure results (kept out of the class to bound its function count). */
private fun ioFailureCheck(
    code: ModelErrorCode,
    cause: IOException,
): ProviderCheckResult =
    ProviderCheckResult.Failed(
        code,
        boundedDetail(cause::class.simpleName ?: "io failure"),
        retryable = true,
    )

/**
 * Resolves the plaintext credential for [alias] at request time (fail closed:
 * a missing or blank credential never reaches the wire). Top-level (not a
 * [WireModelProvider] member) so concrete providers in the adapter modules can
 * call it with their protected credentials/alias without widening the class.
 */
public fun resolveCredential(
    credentials: CredentialLookup,
    alias: SecretAlias,
): String {
    val value = credentials.lookup(alias)
    require(value.isNotBlank()) { "credential for $alias is blank" }
    return value
}

private val SIZE_RECOVERY_PROTOCOLS = setOf(ProviderProtocol.OPENAI_CHAT_COMPLETIONS, ProviderProtocol.OPENAI_RESPONSES)

private fun ModelEvent.Error.isSizeRejection(): Boolean =
    diagnostic?.reason == Reason.DEPLOYMENT_INPUT_TOO_LARGE ||
        (diagnostic?.stage == Stage.HTTP && diagnostic?.httpStatus == 413)
