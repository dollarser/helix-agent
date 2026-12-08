package com.hilex.app.provider

import com.hilex.provider.api.ModelProvider
import com.hilex.provider.api.ProbeOutcome
import com.hilex.provider.api.ProviderConfig

/** Variant-supplied operations for providers whose accounts belong to a separate runtime. */
class ManagedProviderHooks(
    val providerIds: List<String> = emptyList(),
    val isManaged: (String) -> Boolean = { false },
    val account: suspend (String) -> ManagedAccountSnapshot? = { null },
    val accounts: suspend () -> Map<String, ManagedAccountSnapshot> = { emptyMap() },
    val probe: suspend (ProviderConfig, ModelProvider) -> ProbeOutcome? = { _, _ -> null },
    val openAccount: suspend (String) -> ManagedProviderAccountResult = {
        ManagedProviderAccountResult.NOT_SUPPORTED
    },
)
