package com.hilex.core.storage.entity

import com.hilex.core.model.ProviderConnection
import com.hilex.core.model.ProviderConnectionCodec

/** Decode before consuming a persisted destination or authentication fact. */
fun ProviderConfigEntity.connection(): ProviderConnection =
    ProviderConnectionCodec.decode(
        provisioningKind,
        transportKind,
        authKind,
        protocol,
        endpoint,
        secretAlias,
    )

val ProviderConfigEntity.transportIdentity: String get() = connection().transport.cacheKey
