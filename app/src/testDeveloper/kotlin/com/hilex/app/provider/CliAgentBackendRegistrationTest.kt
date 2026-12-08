package com.hilex.app.provider

import com.hilex.core.model.ProviderProtocol
import com.hilex.provider.catalog.ProviderTemplateCatalog
import com.hilex.runtime.cli.client.CliAgentBackendEligibility
import com.hilex.runtime.cli.client.CliAgentBackendEvidence
import com.hilex.runtime.cli.client.CliBackendDisposition
import com.hilex.runtime.cli.client.CliProviderChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CliAgentBackendRegistrationTest {
    @Test fun currentM11EvidenceCannotRegisterAnActOrGoalProvider() {
        val decision =
            CliAgentBackendEligibility.assess(
                CliAgentBackendEvidence(
                    vendorSupportedAndroidRuntime = false,
                    builtInToolsDisabledOrProxied = false,
                    jobIdReconciliationWithoutReplay = false,
                    vendorAuthorizesHelixDistribution = false,
                ),
                CliProviderChannel.DEVELOPER_ADVANCED,
            )

        assertEquals(CliBackendDisposition.METADATA_ONLY_UNSUPPORTED, decision.disposition)
        assertFalse(decision.mayRegisterForActOrGoal)
    }

    @Test fun productionProviderSurfaceContainsOnlyNetworkProtocolsAndNoCliTemplate() {
        assertEquals(
            setOf(
                ProviderProtocol.OPENAI_RESPONSES,
                ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                ProviderProtocol.ANTHROPIC_MESSAGES,
            ),
            ProviderProtocol.entries.toSet(),
        )
        assertFalse(
            ProviderTemplateCatalog.all.any { template ->
                template.id.contains("codex", ignoreCase = true) ||
                    template.id.contains("claude-code", ignoreCase = true) ||
                    template.id.contains("cli", ignoreCase = true)
            },
        )
    }
}
