package com.hilex.provider.openai.responses

import com.hilex.core.model.ProviderProtocol
import com.hilex.provider.api.CredentialLookup
import com.hilex.provider.api.ProviderConfig
import com.hilex.provider.api.ProviderDescriptor
import com.hilex.provider.api.ProviderToolNames
import com.hilex.provider.api.RequestEncoder
import com.hilex.provider.api.StreamDecoder
import com.hilex.provider.api.WireModelProvider
import com.hilex.provider.api.resolveCredential
import com.hilex.provider.api.wire.WireClient

/**
 * The OpenAI Responses API provider (HXA-025): wires the HXA-022 protocol island
 * (request encoder + SSE reader + stream decoder) to the shared transport
 * skeleton.
 *
 * Wire contract (protocol fixed by the configuration — no fallback to another
 * protocol on failure):
 * - `POST {endpoint.path}/responses` with `stream: true` (baked into the
 *   encoder body), `Authorization: Bearer <credential>`;
 * - `GET {endpoint.path}/models` for the model list (phase 2) and the
 *   phase-1 configuration check (an authenticated cheap call);
 * - the endpoint path is the API root (e.g. `https://api.openai.com/v1`);
 *   the credential resolves at call time through the injected
 *   [CredentialLookup] (the HXA-020 Keystore-backed store) and is never
 *   logged.
 */
public class OpenAiResponsesProvider(
    config: ProviderConfig,
    credentials: CredentialLookup,
    wire: WireClient,
    imageResolver: ImageResolver,
    bundledNativeSearch: Boolean = false,
    adaptEncoder: (RequestEncoder) -> RequestEncoder,
) : WireModelProvider(
        descriptor =
            ProviderDescriptor(
                id = config.id,
                displayName = config.displayName,
                connection = config.connection,
                model = config.model,
            ),
        credentials = credentials,
        wire = wire,
        encoder =
            adaptEncoder(
                ResponsesRequestEncoder(
                    imageResolver,
                    bundledNativeSearch || supportsNativeWebSearch(config),
                ),
            ),
        newDecoder = { ResponsesStreamDecoder() },
        secretAlias = (config.auth as? com.hilex.core.model.ProviderAuth.Secret)?.alias,
        extraHeaders = config.headers,
    ) {
    public constructor(
        config: ProviderConfig,
        credentials: CredentialLookup,
        wire: WireClient,
        imageResolver: ImageResolver,
    ) : this(config, credentials, wire, imageResolver, adaptEncoder = { it })

    init {
        require(config.protocol == ProviderProtocol.OPENAI_RESPONSES) {
            "OpenAiResponsesProvider requires protocol OPENAI_RESPONSES, got ${config.protocol}"
        }
    }

    override fun decoderFor(request: com.hilex.core.model.ModelRequest): StreamDecoder =
        ResponsesStreamDecoder(ProviderToolNames(request)::decode)

    override fun streamPath(): String = STREAM_PATH

    override fun modelsPath(): String = MODELS_PATH

    override fun authHeaders(): Map<String, String> =
        secretAlias?.let { mapOf("Authorization" to "Bearer ${resolveCredential(credentials, it)}") }.orEmpty()

    public companion object {
        public fun supportsNativeWebSearch(config: ProviderConfig): Boolean {
            val network = config.transport as? com.hilex.core.model.ProviderTransport.Network ?: return false
            val endpoint = network.endpoint
            return network.protocol == ProviderProtocol.OPENAI_RESPONSES &&
                endpoint.scheme == "https" && endpoint.host == "api.openai.com" && endpoint.port == 443 &&
                endpoint.path.trimEnd('/') == "/v1"
        }

        const val STREAM_PATH = "responses"
        const val MODELS_PATH = "models"
    }
}
