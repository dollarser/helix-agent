package com.hilex.app.provider

import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelRequest
import com.hilex.provider.api.ModelCatalogResult
import com.hilex.provider.api.ModelProvider
import com.hilex.provider.api.ProbeOutcome
import com.hilex.provider.api.ProviderCheckResult
import com.hilex.provider.api.ProviderConfig
import com.hilex.provider.api.ProviderDescriptor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ManagedSubscriptionCatalogTest {
    @Test fun subscriptionOrderAndLabelsMatchTheProductDecision() {
        assertEquals(
            listOf("Codex", "Claude", "Google Antigravity", "GitHub Copilot", "Grok (X Premium)"),
            ManagedSubscriptionCatalog.entries.map { it.label },
        )
        assertEquals(ManagedSubscriptionCatalog.entries.map { it.id }, SubscriptionProviderModule.providerIds)
        assertEquals(5, SubscriptionProviderModule.providerIds.distinct().size)
        assertFalse(SubscriptionProviderModule.isManaged("kimi-code"))
        assertFalse(SubscriptionProviderModule.isManaged("minimax-token-cn"))
    }

    @Test fun textProbeRequiresATargetAndReportsNoModelDirectory() =
        runBlocking {
            val config =
                ProviderConfig.fromStorage(
                    id = SubscriptionProviderModule.CLAUDE_ID,
                    displayName = "Fixture",
                    protocol = "ANTHROPIC_MESSAGES",
                    endpoint = "https://fixture.invalid",
                    model = "",
                    headersJson = "{}",
                    secretAlias = null,
                    capabilitySnapshot = "{}",
                    provisioningKind = "MANAGED_ACCOUNT",
                    authKind = "MANAGED_ACCOUNT",
                )
            var validations = 0

            fun provider(target: ProviderConfig) =
                object : ModelProvider {
                    override val descriptor =
                        ProviderDescriptor(target.id, target.displayName, target.connection, target.model)

                    override suspend fun listModels(): ModelCatalogResult = error("Text check does not fetch a catalog")

                    override fun stream(request: ModelRequest): Flow<ModelEvent> = error("Unexpected stream")

                    override suspend fun validateConfiguration(): ProviderCheckResult {
                        validations++
                        return ProviderCheckResult.Ok
                    }
                }
            val missing = SubscriptionProviderModule.probe(config, provider(config)) as ProbeOutcome.Failed
            assertEquals("MODEL_REQUIRED", missing.detail)
            assertEquals(0, validations)
            val target = config.copy(model = "chosen")
            val result = SubscriptionProviderModule.probe(target, provider(target)) as ProbeOutcome.Ok
            assertNull(result.models)
            assertEquals(1, validations)
        }
}
