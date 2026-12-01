package com.helix.app.search

import com.helix.app.provider.BuiltInModel
import com.helix.core.agent.TurnContextRequest
import com.helix.provider.api.ProviderConfig
import com.helix.provider.openai.responses.OpenAiResponsesProvider

/** Request-time opt-in, after the existing session/mode/availability exposure filters. */
internal object NativeWebSearchAdmission {
    suspend fun directNames(
        model: String,
        config: ProviderConfig,
        enabled: Boolean,
        declaresNativeSearch: suspend (String) -> Boolean,
    ): Set<String> {
        if (!enabled) return emptySet()
        val supported =
            OpenAiResponsesProvider.supportsNativeWebSearch(config) ||
                (
                    config.id == BuiltInModel.PROVIDER_ID && config.connection == BuiltInModel.connection &&
                        model == BuiltInModel.MODEL_ID && declaresNativeSearch(model)
                )
        return if (supported) setOf("web_search") else emptySet()
    }

    fun apply(
        request: TurnContextRequest,
        directNames: Set<String>,
    ): TurnContextRequest {
        val admitted = request.tools.any { it.name.value in directNames }
        return request.copy(
            nativeWebSearch = admitted,
            tools = if (admitted) request.tools.filterNot { it.name.value == "web_search" } else request.tools,
        )
    }
}
