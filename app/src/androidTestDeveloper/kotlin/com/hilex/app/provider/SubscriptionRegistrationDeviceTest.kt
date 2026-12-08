package com.hilex.app.provider

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.repository.ProviderConfigSpec
import com.hilex.runtime.cli.client.CliModelCatalog
import com.hilex.runtime.cli.client.CliModelCatalogClient
import com.hilex.runtime.cli.client.CliModelProvider
import com.hilex.runtime.cli.client.CliRuntimeSupervisor
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SubscriptionRegistrationDeviceTest {
    @Test fun signedOutCatalogsNeverPublishCandidatesThroughTheRuntimeBinder() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val supervisor = CliRuntimeSupervisor(context)
        val client = CliModelCatalogClient(supervisor)
        for (target in CliModelProvider.entries) {
            // No request with a real credential in this fixture.
            check(supervisor.accountState(target)?.state == "LOGGED_OUT")
            val result = client.fetch(target)
            val expected = CliModelCatalog.Failed(com.hilex.core.model.ModelErrorCode.AUTH, false)
            org.junit.Assert.assertEquals(target.name, expected, result)
        }
    }

    @Test fun registrationClearsStoredModelAndRegistersEveryAccountWithoutADefault() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "subscription-registration-${UUID.randomUUID()}.db"
        val directory = File(context.cacheDir, name)
        val storage = HelixStorage.open(context, name, directory)
        try {
            val entry = ManagedSubscriptionCatalog.entries.first()
            storage.providerConfigs.save(
                ProviderConfigSpec(
                    id = entry.id,
                    displayName = entry.label,
                    protocol = entry.protocol,
                    endpoint = entry.endpoint,
                    model = "previous-default",
                    headersJson = "{}",
                    secretAlias = null,
                    provisioningKind = "MANAGED_ACCOUNT",
                    authKind = "MANAGED_ACCOUNT",
                    capabilitySnapshot = "{}",
                ),
            )
            val grok = requireNotNull(ManagedSubscriptionCatalog.find(SubscriptionProviderModule.GROK_ID))
            storage.providerConfigs.save(
                ProviderConfigSpec(
                    id = grok.id,
                    displayName = grok.label,
                    protocol = grok.protocol,
                    endpoint = "https://api.x.ai/v1",
                    model = "",
                    headersJson = "{}",
                    secretAlias = null,
                    capabilitySnapshot = "{}",
                    provisioningKind = "MANAGED_ACCOUNT",
                    authKind = "MANAGED_ACCOUNT",
                ),
            )
            repeat(2) { SubscriptionProviderModule.ensureRegistered(storage) }
            assertEquals("https://cli-chat-proxy.grok.com:443/v1", storage.providerConfigs.find(grok.id)?.endpoint)
            val registrations = storage.providerConfigs.list().associate { it.id to it.model }
            assertEquals(SubscriptionProviderModule.providerIds.associateWith { "" }, registrations)
        } finally {
            storage.close()
            context.deleteDatabase(name)
            directory.deleteRecursively()
        }
    }
}
