package com.hilex.app.provider

import com.hilex.core.model.ProviderAuth
import com.hilex.core.model.ProviderConnection
import com.hilex.core.model.ProviderHeaders
import com.hilex.core.model.ProviderProvisioningKind
import com.hilex.core.model.ProviderTransport
import com.hilex.core.model.SecretAlias
import com.hilex.provider.api.CredentialLookup
import com.hilex.provider.api.ModelCatalogResult
import com.hilex.provider.api.ProviderConfig

/** A catalog lookup does not create a provider, pass a connection test or persist a key. */
internal suspend fun discoverDraftModels(
    factory: ProviderFactory,
    draft: ProviderDraft,
    key: String?,
): ModelCatalogResult {
    val auth = if (key.isNullOrBlank()) ProviderAuth.None else ProviderAuth.Secret(SecretAlias("draft-discovery"))
    val config =
        ProviderConfig(
            "draft-discovery",
            draft.displayName,
            ProviderConnection(
                ProviderProvisioningKind.USER_CONFIGURED,
                ProviderTransport.Network(draft.protocol, draft.endpoint),
                auth,
            ),
            draft.model,
            ProviderHeaders.parse(draft.headersJson),
            "{}",
        )
    return factory.forDraft(CredentialLookup { requireNotNull(key) }).create(config).listModels()
}
