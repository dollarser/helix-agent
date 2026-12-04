package com.hilex.app.provider

import android.content.Context
import com.hilex.core.storage.HelixStorage
import com.hilex.provider.api.ModelProvider
import com.hilex.provider.api.ProbeOutcome
import com.hilex.provider.api.ProviderConfig
import com.hilex.provider.api.SubscriptionRecoveredOutput
import com.hilex.provider.api.SubscriptionRecoveryStatus

/** Shared variant contract; Consumer supplies no registration, client, probe override or account UI. */
internal interface SubscriptionProviderIntegration {
    val providerIds: List<String> get() = emptyList()

    fun recoverInterruptedResult(
        context: Context,
        storage: HelixStorage,
        turnId: String,
        modelCallId: String,
        localOnly: Boolean,
    ): SubscriptionRecoveredOutput? = null

    fun inspectInterruptedJob(
        context: Context,
        storage: HelixStorage,
        turnId: String,
        modelCallId: String,
        stop: Boolean,
    ): SubscriptionRecoveryStatus = SubscriptionRecoveryStatus.UNKNOWN

    fun cleanReplayEvidence(
        context: Context,
        storage: HelixStorage,
        after: String?,
    ): com.hilex.app.privacy.ProviderEvidenceCleanup =
        com.hilex.app.privacy
            .ProviderEvidenceCleanup()

    fun ensureRegistered(storage: HelixStorage)

    fun create(
        context: Context,
        config: ProviderConfig,
        imageSource: (() -> VisionImageSource)? = null,
    ): ModelProvider?

    fun isManaged(providerId: String): Boolean

    suspend fun accountState(
        context: Context,
        providerId: String,
    ): ManagedAccountSnapshot? = null

    suspend fun accountStates(context: Context): Map<String, ManagedAccountSnapshot> = emptyMap()

    suspend fun probe(
        config: ProviderConfig,
        provider: ModelProvider,
    ): ProbeOutcome?

    suspend fun openAccount(
        context: Context,
        providerId: String,
    ): ManagedProviderAccountResult
}
