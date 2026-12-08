package com.hilex.app.provider

import com.hilex.core.model.ProviderProtocol
import com.hilex.provider.anthropic.AnthropicProvider
import com.hilex.provider.api.CredentialLookup
import com.hilex.provider.api.ModelProvider
import com.hilex.provider.api.ProviderConfig
import com.hilex.provider.api.wire.OkHttpWireClient
import com.hilex.provider.api.wire.WireClient
import com.hilex.provider.openai.chat.OpenAiChatProvider
import com.hilex.provider.openai.responses.OpenAiResponsesProvider
import com.hilex.provider.anthropic.ImageResolver as AnthropicImageResolver
import com.hilex.provider.openai.chat.ImageResolver as ChatImageResolver
import com.hilex.provider.openai.responses.ImageResolver as ResponsesImageResolver

/**
 * Builds the concrete protocol adapter for a persisted [ProviderConfig]
 * (HXA-028 production wiring of the HXA-025 stack). The three protocols are
 * INDEPENDENT adapters — there is no protocol fallback on failure
 * (doc 10 section 2.1; doc 02 section 6.2).
 *
 * Credential resolution occurs at request time. ProviderAuth.None does not perform
 * credential lookup and sends no credential header. Managed accounts own their token
 * resolution; on-device models use the additionalFactory seam without a WireClient.
 */
class ProviderFactory(
    private val credentials: CredentialLookup,
    private val wire: WireClient,
    /**
     * HXA-055: a SUPPLIER, not an eager instance — the production image source is built from
     * container properties whose declaration order is not guaranteed to precede this factory
     * (the workspace store resolves later in the container). The supplier is only invoked at
     * stream time (when a message actually carries an image), long after the container is
     * fully initialized.
     */
    private val imageSource: () -> VisionImageSource,
    private val debuggable: Boolean = false,
    private val customApiForDebug: (ProviderConfig) -> Boolean = { false },
    private val builtInWire: WireClient =
        com.hilex.app.account
            .BuiltInAccountWire(null),
    private val additionalFactory: (ProviderConfig) -> ModelProvider? = { null },
) {
    /** Draft catalog requests use a transient credential, never a saved provider or key. */
    fun forDraft(credentials: CredentialLookup): ProviderFactory =
        ProviderFactory(credentials, wire, imageSource, builtInWire = builtInWire)

    fun create(config: ProviderConfig): ModelProvider {
        if (BuiltInModel.owns(config.id) ||
            config.provisioning == com.hilex.core.model.ProviderProvisioningKind.BUNDLED_SERVICE
        ) {
            return createBuiltIn(config)
        }
        val managed = additionalFactory(config)
        require(
            config.connection.provisioning != com.hilex.core.model.ProviderProvisioningKind.MANAGED_ACCOUNT ||
                managed != null,
        ) { "No managed subscription adapter in this channel" }
        val apiWire =
            if (managed == null && debuggable &&
                debugModelCorrelationEnabled(debuggable, config, customApiForDebug(config))
            ) {
                DebugModelCorrelationWireClient(wire)
            } else {
                wire
            }
        return managed ?: when (config.network.protocol) {
            ProviderProtocol.OPENAI_RESPONSES -> {
                OpenAiResponsesProvider(
                    config,
                    credentials,
                    BuiltInInferenceRouting(apiWire),
                    responsesImages(config),
                )
            }

            ProviderProtocol.OPENAI_CHAT_COMPLETIONS -> {
                OpenAiChatProvider(
                    config,
                    credentials,
                    BuiltInInferenceRouting(apiWire),
                    chatImages(config),
                )
            }

            ProviderProtocol.ANTHROPIC_MESSAGES -> {
                AnthropicProvider(config, credentials, apiWire, anthropicImages(config))
            }
        }
    }

    // HXA-055: the three adapters keep their INDEPENDENT resolver types (no shared protocol
    // code by design); they all delegate to the single app-side [imageSource], which resolves
    // only session-message-bound, hash-verified artifacts and fails closed with a stable,
    // path-free IAE — the encoders propagate it and the turn fails with an actionable error.
    private fun createBuiltIn(config: ProviderConfig): ModelProvider {
        BuiltInModel.validate(config)
        val accountWire = (builtInWire as? com.hilex.app.account.BuiltInAccountWire)?.newInvocation() ?: builtInWire
        val adapter =
            OpenAiChatProvider(config, credentials, BuiltInInferenceRouting(accountWire), chatImages(config)) {
                HilexLunaRequestContract.budgetToolHistory(it, responses = false)
            }
        return BuiltInModelProvider(
            adapter,
            responses =
                OpenAiResponsesProvider(
                    config.copy(
                        connection =
                            config.connection.copy(
                                transport = config.network.copy(protocol = ProviderProtocol.OPENAI_RESPONSES),
                            ),
                    ),
                    credentials,
                    BuiltInInferenceRouting(accountWire),
                    responsesImages(config),
                    bundledNativeSearch = true,
                ) { HilexLunaRequestContract.budgetToolHistory(it, responses = true) },
            catalog = {
                com.hilex.provider.api.ModelCatalogDiscovery.fetch(
                    accountWire,
                    BuiltInModel.CATALOG_URL,
                    emptyMap(),
                    outputModalitiesOnly = true,
                )
            },
            window = { model ->
                com.hilex.provider.api.ContextWindowDiscovery.read(
                    accountWire,
                    builtInInferenceHeaders(model),
                    BuiltInModel.CATALOG_URL,
                    null,
                    model,
                )
            },
        )
    }

    private fun chatImages(config: ProviderConfig) =
        ChatImageResolver { image ->
            val loaded = imageSource().load(image, config)
            ImagePayloads.chat(loaded)
        }

    private fun responsesImages(config: ProviderConfig) =
        ResponsesImageResolver { image ->
            val loaded = imageSource().load(image, config)
            ImagePayloads.responses(loaded)
        }

    private fun anthropicImages(config: ProviderConfig) =
        AnthropicImageResolver { image ->
            val loaded = imageSource().load(image, config)
            ImagePayloads.anthropic(loaded)
        }

    /**
     * Adapts the shared [LoadedImage] to each protocol's independent payload type. Every
     * encoder builds the vendor shape (data URL / `input_image` / `image` block) and takes the
     * `media_type` from [com.hilex.core.model.ImageReference.mediaType] — the payload is raw
     * base64 only.
     */
    private object ImagePayloads {
        fun chat(loaded: LoadedImage) =
            com.hilex.provider.openai.chat.ImagePayload
                .Base64(loaded.base64)

        fun responses(loaded: LoadedImage) =
            com.hilex.provider.openai.responses.ImagePayload
                .Base64(loaded.base64)

        fun anthropic(loaded: LoadedImage) =
            com.hilex.provider.anthropic.ImagePayload
                .Base64(loaded.base64)
    }

    companion object {
        /**
         * The stored alias of a keyless provider — a VALID
         * [com.hilex.core.model.SecretAlias] (the value class requires a
         * letter/digit first char, so a bare "-" would fail closed in the
         * storage spec validation). The CredentialLookup returns a fixed
         * non-secret [NO_KEY_PLACEHOLDER] for it; adapters still send the auth
         * header shape and local keyless servers ignore it (HXA-027 smoke).
         */
        const val NO_KEY_ALIAS = "no-key"

        /** A non-secret bearer value for keyless providers (their servers ignore it). */
        const val NO_KEY_PLACEHOLDER = "helix-no-key"

        /** The default [WireClient] (OkHttp, HXA-025): 10s connect, 120s read, 8 MiB body. */
        fun defaultWire(): WireClient = OkHttpWireClient()
    }
}
