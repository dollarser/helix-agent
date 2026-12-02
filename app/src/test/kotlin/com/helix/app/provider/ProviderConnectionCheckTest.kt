package com.helix.app.provider

import com.helix.core.model.ModelErrorCode
import com.helix.core.model.ModelEvent
import com.helix.core.model.ModelRequest
import com.helix.core.model.NormalizedEndpoint
import com.helix.core.model.ProviderAuth
import com.helix.core.model.ProviderProtocol
import com.helix.core.model.ProviderProvisioningKind
import com.helix.core.model.SecretAlias
import com.helix.provider.api.CapabilitySource
import com.helix.provider.api.ModelCatalogResult
import com.helix.provider.api.ModelProvider
import com.helix.provider.api.ProbeOutcome
import com.helix.provider.api.ProviderCheckResult
import com.helix.provider.api.ProviderConfig
import com.helix.provider.api.ProviderDescriptor
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ProviderConnectionCheckTest {
    @Test fun declaredEmbeddingNeverStartsGenerationEvenWhenPreviouslySelected() =
        runBlocking {
            val fixture = Fixture(null)
            val provider =
                object : ModelProvider by fixture {
                    override suspend fun listModels() =
                        ModelCatalogResult.Listed(
                            listOf(config.model),
                            mapOf(config.model to setOf(com.helix.provider.api.ModelPurpose.EMBEDDING)),
                        )
                }
            val result =
                ProviderConnectionCheck.inspect(config, provider, null, verifyGeneration = true)
            assertEquals(2, (result.outcome as ProbeOutcome.Failed).phase)
            assertEquals(false, result.generationAttempted)
            assertEquals(false, result.sourceFailure)
            assertEquals(0, fixture.generations)
        }

    @Test fun emptyCatalogNeverStartsApiOrSubscriptionGeneration() =
        runBlocking {
            for (subscription in listOf(false, true)) {
                val fixture = Fixture(if (subscription) ModelCatalogResult.Listed(emptyList()) else null)
                val source =
                    if (subscription) {
                        fixture
                    } else {
                        object : ModelProvider by fixture {
                            override suspend fun listModels() = ModelCatalogResult.Listed(emptyList())
                        }
                    }
                val observation =
                    ProviderConnectionCheck.inspect(
                        if (subscription) managedConfig else config,
                        source,
                        null,
                        verifyGeneration = true,
                    )
                if (subscription) assertEquals(false, observation.sourceFailure)
                val result = observation.outcome as ProbeOutcome.Failed
                assertEquals(ModelErrorCode.PROTOCOL, result.code)
                assertEquals(2, result.phase)
                assertEquals(0, fixture.generations)
            }
        }

    @Test fun reasoningOnlyCompletedStreamProvesConnection() =
        runBlocking {
            val provider =
                Fixture(
                    null,
                    listOf(
                        ModelEvent.ReasoningDelta("thinking"),
                        ModelEvent.Completed("length"),
                        ModelEvent.Usage(10, 16),
                    ),
                )
            val result =
                ProviderConnectionCheck
                    .inspect(
                        config,
                        provider,
                        null,
                        verifyGeneration = true,
                    ).outcome as ProbeOutcome.Ok
            assertEquals(CapabilitySource.CONNECTION_ONLY, result.capabilities.source)
            assertEquals(1, provider.generations)
        }

    @Test fun emptyWhitespaceAndUnfinishedReasoningFailProtocol() =
        runBlocking {
            val invalid =
                listOf(
                    listOf(ModelEvent.Completed("stop")),
                    listOf(ModelEvent.ReasoningDelta(" "), ModelEvent.Completed("stop")),
                    listOf(ModelEvent.ReasoningDelta("thinking"), ModelEvent.Usage(10, 16)),
                    listOf(ModelEvent.Completed("stop"), ModelEvent.ReasoningDelta("late")),
                )
            for (events in invalid) {
                val result =
                    ProviderConnectionCheck
                        .inspect(
                            config,
                            Fixture(null, events),
                            null,
                            verifyGeneration = true,
                        ).outcome as ProbeOutcome.Failed
                assertEquals(ModelErrorCode.PROTOCOL, result.code)
                assertEquals(3, result.phase)
            }
        }

    @Test fun emptyTokenLimitedResponseIsNotAProtocolViolationOrSuccess() =
        runBlocking {
            val provider = Fixture(null, listOf(ModelEvent.Usage(10, 2048), ModelEvent.Completed("length")))
            val result =
                ProviderConnectionCheck
                    .inspect(
                        config,
                        provider,
                        null,
                        verifyGeneration = true,
                    ).outcome as ProbeOutcome.Failed
            assertEquals(ModelErrorCode.OUTPUT_TOKEN_LIMIT, result.code)
            assertEquals(1, provider.generations)
            assertEquals(2048L, provider.lastRequest?.maxOutputTokens)
        }

    @Test fun errorAfterReasoningIsNotAConnectedResult() =
        runBlocking {
            val provider =
                Fixture(
                    null,
                    listOf(
                        ModelEvent.ReasoningDelta("thinking"),
                        ModelEvent.Completed("length"),
                        ModelEvent.Error(ModelErrorCode.TRANSPORT, true),
                    ),
                )
            val result =
                ProviderConnectionCheck
                    .inspect(
                        config,
                        provider,
                        null,
                        verifyGeneration = true,
                    ).outcome as ProbeOutcome.Failed
            assertEquals(ModelErrorCode.TRANSPORT, result.code)
        }

    @Test fun trailingUsageDoesNotInvalidateACompletedReply() =
        runBlocking {
            val provider =
                Fixture(
                    null,
                    listOf(
                        ModelEvent.TextDelta("ok"),
                        ModelEvent.Completed("stop"),
                        ModelEvent.Usage(10, 2),
                    ),
                )
            org.junit.Assert.assertTrue(
                ProviderConnectionCheck
                    .inspect(
                        config,
                        provider,
                        null,
                        verifyGeneration = true,
                    ).outcome is ProbeOutcome.Ok,
            )
        }

    @Test fun usageWithoutCompletionStillFails() =
        runBlocking {
            val provider = Fixture(null, listOf(ModelEvent.TextDelta("ok"), ModelEvent.Usage(10, 2)))
            org.junit.Assert.assertTrue(
                ProviderConnectionCheck
                    .inspect(
                        config,
                        provider,
                        null,
                        verifyGeneration = true,
                    ).outcome is ProbeOutcome.Failed,
            )
        }

    private val config =
        ProviderConfig(
            "fixture",
            "fixture",
            ProviderProtocol.OPENAI_RESPONSES,
            NormalizedEndpoint.parse("https://fixture.invalid"),
            "expensive-unavailable-model",
            emptyMap(),
            SecretAlias("fixture"),
            "{}",
        )

    @Test fun authenticatedCatalogDoesNotGenerateOrDependOnConfiguredModel() =
        runBlocking {
            val provider = Fixture(ModelCatalogResult.Listed(listOf("different-model")))
            val result = ProviderConnectionCheck.run(managedConfig, provider, null) as ProbeOutcome.Ok
            assertEquals(listOf("different-model"), result.models)
            assertEquals(CapabilitySource.CONNECTION_ONLY, result.capabilities.source)
            assertEquals(0, provider.generations)
            assertEquals(0, provider.fallbackCatalogCalls)
        }

    @Test fun failedAccountDoesNotGenerateOrFallBackToCachedModels() =
        runBlocking {
            val provider = Fixture(ModelCatalogResult.Failed(ModelErrorCode.AUTH, "rejected", false))
            val result = ProviderConnectionCheck.run(managedConfig, provider, null) as ProbeOutcome.Failed
            assertEquals(ModelErrorCode.AUTH, result.code)
            assertEquals(0, provider.generations)
            assertEquals(0, provider.fallbackCatalogCalls)
        }

    @Test fun emptyAuthenticatedDirectoryProvesOnlySourceConnectivityWithoutAModel() =
        runBlocking {
            val directory = ModelCatalogResult.Listed(emptyList())
            val provider = Fixture(directory)
            val result = ProviderConnectionCheck.inspect(managedConfig.copy(model = ""), provider, null)
            assertEquals(emptyList<String>(), (result.outcome as ProbeOutcome.Ok).models)
            assertEquals(directory, result.directory)
            assertEquals(false, result.generationAttempted)
            assertEquals(0, provider.generations)
            assertEquals(0, provider.fallbackCatalogCalls)
        }

    @Test fun localConnectionStillRequiresGenerationInsteadOfDirectorySuccess() =
        runBlocking {
            val local =
                config.copy(
                    connection =
                        com.helix.core.model.ProviderConnection(
                            ProviderProvisioningKind.ON_DEVICE_ASSET,
                            com.helix.core.model.ProviderTransport.OnDeviceLocal,
                            ProviderAuth.None,
                        ),
                )
            val provider = Fixture(null)
            val observed = ProviderConnectionCheck.inspect(local, provider, null)
            assertEquals(ModelErrorCode.TRANSPORT, (observed.outcome as ProbeOutcome.Failed).code)
            assertEquals(true, observed.generationAttempted)
            assertEquals(1, provider.generations)
        }

    @Test fun unsupportedAccountCheckCannotClaimConnection() =
        runBlocking {
            for (catalog in listOf(null, ModelCatalogResult.Unsupported)) {
                val provider = Fixture(catalog)
                val result = ProviderConnectionCheck.inspect(managedConfig.copy(model = ""), provider, null)
                assertEquals(
                    ProviderConnectionCheck.CATALOG_UNSUPPORTED,
                    (result.outcome as ProbeOutcome.Failed).detail,
                )
                assertEquals(false, result.sourceFailure)
                assertEquals(false, result.generationAttempted)
                assertEquals(0, provider.generations)
                assertEquals(0, provider.fallbackCatalogCalls)
            }
        }

    @Test fun explicitSubscriptionModelCanGenerateWithoutDirectorySupport() =
        runBlocking {
            val provider =
                Fixture(
                    ModelCatalogResult.Unsupported,
                    listOf(ModelEvent.TextDelta("OK"), ModelEvent.Completed("stop")),
                )
            val result = ProviderConnectionCheck.inspect(managedConfig, provider, null, verifyGeneration = true)
            assertEquals(true, result.generationAttempted)
            assertEquals(null, (result.outcome as ProbeOutcome.Ok).models)
            assertEquals(config.model, provider.lastRequest?.model)
            assertEquals(1, provider.generations)
        }

    @Test fun generationFailureAndAuthenticationFailureHaveDifferentScope() =
        runBlocking {
            val generation =
                ProviderConnectionCheck.inspect(
                    config,
                    Fixture(null, listOf(ModelEvent.Error(ModelErrorCode.PROTOCOL, false))),
                    null,
                    verifyGeneration = true,
                )
            assertEquals(true, generation.generationAttempted)
            assertEquals(false, generation.sourceFailure)
            val auth =
                ProviderConnectionCheck.inspect(
                    config,
                    Fixture(null, listOf(ModelEvent.Error(ModelErrorCode.AUTH, false))),
                    null,
                    verifyGeneration = true,
                )
            assertEquals(true, auth.sourceFailure)
        }

    @Test fun sourceCatalogSuccessDoesNotProveBasicGeneration() =
        runBlocking {
            val provider = Fixture(ModelCatalogResult.Listed(listOf("b")))
            val observed = ProviderConnectionCheck.inspect(managedConfig, provider, null)
            assertEquals(false, observed.generationAttempted)
            assertEquals(false, observed.sourceFailure)
            assertEquals(0, provider.generations)
        }

    @Test fun explicitModelTestDoesGenerateAfterAuthenticatedCatalog() =
        runBlocking {
            val provider =
                Fixture(
                    ModelCatalogResult.Listed(listOf("b")),
                    listOf(ModelEvent.TextDelta("ok"), ModelEvent.Completed("stop")),
                )
            val observed = ProviderConnectionCheck.inspect(managedConfig, provider, null, verifyGeneration = true)
            assertEquals(true, observed.generationAttempted)
            assertEquals(1, provider.generations)
            org.junit.Assert.assertTrue(observed.outcome is ProbeOutcome.Ok)
        }

    private val managedConfig get() =
        config.copy(
            connection =
                config.connection.copy(
                    provisioning = ProviderProvisioningKind.MANAGED_ACCOUNT,
                    auth = ProviderAuth.ManagedAccount,
                ),
        )

    @Test fun directoryConnectionIgnoresConfiguredModelPurposeAndEmptyCatalog() =
        runBlocking {
            val catalogs =
                listOf(
                    ModelCatalogResult.Listed(emptyList()),
                    ModelCatalogResult.Listed(listOf("different-model")),
                    ModelCatalogResult.Listed(
                        listOf(config.model),
                        mapOf(config.model to setOf(com.helix.provider.api.ModelPurpose.EMBEDDING)),
                    ),
                )
            for (catalog in catalogs) {
                val fixture = Fixture(null)
                var calls = 0
                val provider =
                    object : ModelProvider by fixture {
                        override suspend fun listModels(): ModelCatalogResult {
                            calls++
                            return catalog
                        }
                    }
                val observed = ProviderConnectionCheck.inspect(config, provider, null)
                val result = observed.outcome as ProbeOutcome.Ok
                assertEquals(catalog.models, result.models)
                assertEquals(CapabilitySource.CONNECTION_ONLY, result.capabilities.source)
                assertEquals(false, observed.generationAttempted)
                assertEquals(false, observed.sourceFailure)
                assertEquals(1, calls)
                assertEquals(0, fixture.generations)
                assertEquals(0, fixture.accountCalls)
            }
        }

    @Test fun directoryFailurePreservesClassificationWithoutGenerationFallback() =
        runBlocking {
            for (failure in listOf(
                ModelCatalogResult.Failed(ModelErrorCode.AUTH, "HTTP 401", false),
                ModelCatalogResult.Failed(ModelErrorCode.TIMEOUT, "catalog timeout", true),
            )) {
                val fixture = Fixture(null)
                val provider =
                    object : ModelProvider by fixture {
                        override suspend fun listModels() = failure
                    }
                val observed = ProviderConnectionCheck.inspect(config, provider, null)
                assertEquals(ProbeOutcome.Failed(2, failure.code, failure.detail, failure.retryable), observed.outcome)
                assertEquals(true, observed.sourceFailure)
                assertEquals(false, observed.generationAttempted)
                assertEquals(0, fixture.generations)
            }
        }

    @Test fun unsupportedDirectoryDoesNotFallBackToGenerationOrAccountCheck() =
        runBlocking {
            val fixture = Fixture(ModelCatalogResult.Listed(listOf(config.model)))
            val provider =
                object : ModelProvider by fixture {
                    override suspend fun listModels() = ModelCatalogResult.Unsupported
                }
            val observed = ProviderConnectionCheck.inspect(config, provider, null)
            assertEquals(
                ProbeOutcome.Failed(2, ModelErrorCode.PROTOCOL, "MODEL_CATALOG_UNSUPPORTED", false),
                observed.outcome,
            )
            assertEquals(false, observed.sourceFailure)
            assertEquals(false, observed.generationAttempted)
            assertEquals(0, fixture.generations)
            assertEquals(0, fixture.accountCalls)
        }

    @Test fun cancellingDirectoryDoesNotBecomeSuccessOrGenerate() =
        runBlocking {
            val fixture = Fixture(null)
            val cancellation = kotlinx.coroutines.CancellationException("cancel catalog")
            val provider =
                object : ModelProvider by fixture {
                    override suspend fun listModels(): ModelCatalogResult = throw cancellation
                }
            try {
                ProviderConnectionCheck.inspect(config, provider, null)
                org.junit.Assert.fail("Cancellation must propagate")
            } catch (actual: kotlinx.coroutines.CancellationException) {
                org.junit.Assert.assertSame(cancellation, actual)
            }
            assertEquals(0, fixture.generations)
            assertEquals(0, fixture.accountCalls)
        }

    private inner class Fixture(
        private val account: ModelCatalogResult?,
        private val events: List<ModelEvent> = listOf(ModelEvent.Error(ModelErrorCode.TRANSPORT, true)),
    ) : ModelProvider,
        SubscriptionConnectionProvider {
        var generations = 0
        var lastRequest: ModelRequest? = null
        var fallbackCatalogCalls = 0
        override val descriptor =
            ProviderDescriptor(config.id, config.displayName, config.protocol, config.model, config.endpoint)

        var accountCalls = 0

        override suspend fun connectionCatalog(): ModelCatalogResult? {
            accountCalls++
            return account
        }

        override suspend fun listModels(): ModelCatalogResult {
            fallbackCatalogCalls++
            return ModelCatalogResult.Listed(listOf(config.model))
        }

        override suspend fun validateConfiguration(): ProviderCheckResult = error("not used")

        override fun stream(request: ModelRequest) =
            flowOf(*events.toTypedArray()).also {
                generations++
                lastRequest = request
            }
    }
}
