package com.hilex.app.provider

import com.hilex.app.R
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderAuth
import com.hilex.core.model.ProviderConnection
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.ProviderProvisioningKind
import com.hilex.core.model.ProviderTransport
import com.hilex.provider.api.CapabilitySource
import com.hilex.provider.api.ProviderCapabilities
import com.hilex.provider.api.ProviderConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Public deployment identity. No backend credential is embedded, looked up or synthesized. */
object BuiltInModel {
    const val PROVIDER_ID = "builtin-helix-qwen"
    const val MODEL_ID = "gpt-6-luna"
    const val SOL_MODEL_ID = "gpt-6.2-sol"
    const val QWEN_MODEL_ID = "Qwen3.8-27B"
    const val CLIENT_ID = com.hilex.app.account.AccountSession.CLIENT_ID
    const val API_ROOT = com.hilex.app.account.OfficialServices.INFERENCE_BASE_URL
    const val GENERATION_URL = "$API_ROOT/chat/completions"
    const val RESPONSES_URL = "$API_ROOT/responses"
    const val CATALOG_URL = "$API_ROOT/models?output_modalities=all"

    val capabilities =
        ProviderCapabilities(
            streaming = true,
            toolCalls = false,
            parallelToolCalls = false,
            vision = false,
            reasoning = false,
            jsonSchemaOutput = false,
            maxContextTokens = null,
            source = CapabilitySource.BUNDLED_CONTRACT,
        )

    /** Only the named bundled adapter contract is known; directory membership adds no capabilities. */
    fun capabilitiesFor(model: String): ProviderCapabilities =
        if (model ==
            QWEN_MODEL_ID
        ) {
            capabilities.copy(streaming = true, toolCalls = true, vision = true, reasoning = true)
        } else if (model == SOL_MODEL_ID) {
            capabilities.copy(toolCalls = true, vision = true)
        } else if (model == MODEL_ID) {
            capabilities.copy(toolCalls = true, vision = true, reasoning = true)
        } else {
            capabilities.copy(streaming = false)
        }

    /**
     * Client adaptation for upstream Qwen/Qwen3.8-27B template
     * 1d4bf0f2ff6012fd82039f2fa52739d0dd7c60c0 (low/medium/xhigh).
     * The deployment template is unconfirmed; this is not detected gateway or directory evidence.
     */
    fun reasoningOptionsFor(model: String): List<com.hilex.core.model.ReasoningEffort> =
        when (model) {
            QWEN_MODEL_ID -> {
                com.hilex.core.model.ReasoningEffort.FALLBACK
            }

            MODEL_ID -> {
                listOf("none", "low", "medium", "high", "xhigh", "max").map {
                    com.hilex.core.model.ReasoningEffort
                        .fromWire(it)
                }
            }

            else -> {
                emptyList()
            }
        }

    val connection =
        ProviderConnection(
            ProviderProvisioningKind.BUNDLED_SERVICE,
            ProviderTransport.Network(ProviderProtocol.OPENAI_CHAT_COMPLETIONS, NormalizedEndpoint.parse(API_ROOT)),
            ProviderAuth.None,
        )

    fun owns(providerId: String): Boolean = providerId == PROVIDER_ID

    fun validate(config: ProviderConfig) {
        require(
            owns(config.id) && config.connection == connection && config.headers.isEmpty(),
        ) {
            "Bundled service configuration changed"
        }
    }

    /** No raw server body, inferred quota cause, personal remaining quota or invented reset time. */
    fun errorLabel(code: String?): Int? =
        when (code) {
            "AUTH" -> R.string.builtin_model_auth_error
            "RATE_LIMITED" -> R.string.builtin_model_rate_limit
            "TRANSPORT", "SERVER_ERROR", "HTTP_ERROR" -> R.string.builtin_model_service_error
            "TIMEOUT" -> R.string.builtin_model_timeout
            "PROTOCOL" -> R.string.builtin_model_protocol_error
            else -> null
        }

    /** Use the original model call, never the conversation's later selection. */
    fun errorLabelForSnapshot(
        code: String?,
        snapshot: String?,
    ): Int? {
        val provider =
            snapshot?.let {
                runCatching {
                    Json
                        .parseToJsonElement(it)
                        .jsonObject["providerId"]
                        ?.jsonPrimitive
                        ?.content
                }.getOrNull()
            }
        return errorLabel(code).takeIf { provider == PROVIDER_ID }
    }

    internal fun errorLabelForTurn(
        storage: com.hilex.core.storage.HelixStorage,
        turnId: String,
        code: String,
    ): Int? =
        errorLabelForSnapshot(
            code,
            storage.modelCalls
                .listByTurn(turnId)
                .lastOrNull()
                ?.providerSnapshot,
        )
}
