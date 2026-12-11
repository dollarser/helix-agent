package com.hilex.provider.openai.chat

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
 * The OpenAI Chat Completions provider (HXA-025): wires the HXA-023 protocol
 * island (request encoder + SSE reader + stream decoder) to the shared
 * transport skeleton.
 *
 * Wire contract (protocol fixed by the configuration — no fallback to another
 * protocol on failure):
 * - `POST {endpoint.path}/chat/completions` with `stream: true` (baked into
 *   the encoder body), `Authorization: Bearer <credential>`; the
 *   OpenAI-compatible generic template (provider doc section 2.3) uses the
 *   same contract with a custom endpoint;
 * - `GET {endpoint.path}/models` for the model list (phase 2) and the
 *   phase-1 configuration check;
 * - the endpoint path is the API root (e.g. `http://127.0.0.1:11434/v1` for
 *   the Ollama template); the credential resolves at call time through the
 *   injected [CredentialLookup] and is never logged.
 */
public class OpenAiChatProvider(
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
        encoder =
            ChatCompletionsRequestEncoder(
                imageResolver,
                config.endpoint.full.trimEnd('/') in COMPLETION_TOKEN_ENDPOINTS,
            ),
        secretAlias = (config.auth as? com.hilex.core.model.ProviderAuth.Secret)?.alias,
        extraHeaders = config.headers,
    ) {
    init {
        require(config.protocol == ProviderProtocol.OPENAI_CHAT_COMPLETIONS) {
            "OpenAiChatProvider requires protocol OPENAI_CHAT_COMPLETIONS, got ${config.protocol}"
        }
    }

    private val completeCloudStream = config.endpoint.full.trimEnd('/') == HILEX_GATEWAY_ENDPOINT

    override fun decoderFor(request: com.hilex.core.model.ModelRequest): StreamDecoder =
        ChatCompletionsStreamDecoder(
            ProviderToolNames(request)::decode,
            requireUsageAndDone =
                completeCloudStream && request.model == "gpt-6-luna",
        )

    override fun streamPath(): String = STREAM_PATH

    override fun modelsPath(): String = MODELS_PATH

    override fun authHeaders(): Map<String, String> =
        secretAlias?.let { mapOf("Authorization" to "Bearer ${resolveCredential(credentials, it)}") }.orEmpty()

    internal companion object {
        private const val HILEX_GATEWAY_ENDPOINT = "https://api.hilex.me:443/v1"
        private val COMPLETION_TOKEN_ENDPOINTS = setOf("https://api.openai.com:443/v1", HILEX_GATEWAY_ENDPOINT)

        const val STREAM_PATH = "chat/completions"
        const val MODELS_PATH = "models"
    }
}
