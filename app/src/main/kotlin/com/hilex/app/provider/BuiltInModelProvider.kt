package com.hilex.app.provider

import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ReasoningEffort
import com.hilex.provider.api.ModelCatalogResult
import com.hilex.provider.api.ModelProvider
import com.hilex.provider.api.ProviderCheckResult
import kotlinx.coroutines.flow.Flow

/** Reuses the protocol adapter; a catalog reply alone never proves generation authorization. */
internal class BuiltInModelProvider(
    private val delegate: ModelProvider,
    private val responses: ModelProvider,
    private val catalog: suspend () -> ModelCatalogResult,
    private val window: suspend (String) -> Long?,
) : ModelProvider by delegate {
    override fun stream(request: ModelRequest): Flow<ModelEvent> =
        when (request.model) {
            BuiltInModel.MODEL_ID -> {
                // Luna defaults to medium upstream when effort is omitted.
                val normalized =
                    if (request.reasoning == ReasoningEffort.OFF) {
                        request.copy(reasoning = ReasoningEffort.fromWire("none"))
                    } else {
                        request
                    }
                responses.stream(normalized)
            }

            BuiltInModel.SOL_MODEL_ID -> {
                responses.stream(request)
            }

            else -> {
                delegate.stream(request)
            }
        }

    override suspend fun listModels(): ModelCatalogResult = catalog()

    override suspend fun contextWindow(model: String): Long? = window(model)

    override suspend fun validateConfiguration(): ProviderCheckResult =
        when (val result = listModels()) {
            is ModelCatalogResult.Listed -> {
                ProviderCheckResult.Ok
            }

            is ModelCatalogResult.Failed -> {
                ProviderCheckResult.Failed(result.code, result.detail, result.retryable)
            }

            ModelCatalogResult.Unsupported -> {
                ProviderCheckResult.Failed(
                    com.hilex.core.model.ModelErrorCode.PROTOCOL,
                    "Model directory unavailable",
                    false,
                )
            }
        }
}
