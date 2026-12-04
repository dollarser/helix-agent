package com.hilex.provider.anthropic

import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ProviderProtocol
import com.hilex.provider.api.CredentialLookup
import com.hilex.provider.api.ProviderConfig
import com.hilex.provider.api.ProviderDescriptor
import com.hilex.provider.api.ProviderToolNames
import com.hilex.provider.api.StreamDecoder
import com.hilex.provider.api.WireModelProvider
import com.hilex.provider.api.resolveCredential
import com.hilex.provider.api.wire.WireClient

/**
 * The Anthropic Messages API provider (HXA-025): wires the HXA-024 protocol
 * island (request encoder + typed SSE reader + stream decoder) to the shared
 * transport skeleton.
 *
 * Wire contract (protocol fixed by the configuration — no fallback to another
 * protocol on failure):
 * - `POST {endpoint.path}/messages` with `stream: true` (baked into the
 *   encoder body); authentication is `x-api-key: <credential>` plus
 *   `anthropic-version: 2023-06-01` — NOT `Authorization: Bearer` (the vendor
 *   contract);
 * - the official API has no model-list endpoint: [com.hilex.provider.api.ModelProvider.listModels]
 *   reports [com.hilex.provider.api.ModelCatalogResult.Unsupported] and the
 *   phase-1 configuration check falls back to a minimal stream;
 * - the endpoint is the API origin (e.g. `https://api.anthropic.com`); the
 *   credential resolves at call time through the injected [CredentialLookup]
 *   and is never logged.
 */
public class AnthropicProvider(
    config: ProviderConfig,
    credentials: CredentialLookup,
    wire: WireClient,
    imageResolver: ImageResolver,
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
        encoder = AnthropicRequestEncoder(imageResolver),
        newDecoder = { AnthropicStreamDecoder() },
        secretAlias = (config.auth as? com.hilex.core.model.ProviderAuth.Secret)?.alias,
        extraHeaders = config.headers,
    ) {
    init {
        require(config.protocol == ProviderProtocol.ANTHROPIC_MESSAGES) {
            "AnthropicProvider requires protocol ANTHROPIC_MESSAGES, got ${config.protocol}"
        }
    }

    override fun decoderFor(request: ModelRequest): StreamDecoder =
        AnthropicStreamDecoder(ProviderToolNames(request)::decode)

    override fun streamPath(): String = STREAM_PATH

    override fun modelsPath(): String? = null

    override fun authHeaders(): Map<String, String> =
        mapOf(
            "anthropic-version" to ANTHROPIC_VERSION,
        ) + secretAlias?.let { mapOf("x-api-key" to resolveCredential(credentials, it)) }.orEmpty()

    internal companion object {
        const val STREAM_PATH = "messages"
        const val ANTHROPIC_VERSION = "2023-06-01"
    }
}
