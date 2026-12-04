package com.hilex.app.provider

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.repository.ProviderConfigSpec
import com.hilex.provider.api.CapabilitySource
import com.hilex.provider.api.ModelProvider
import com.hilex.provider.api.ProbeOutcome
import com.hilex.provider.api.ProviderCapabilities
import com.hilex.provider.api.ProviderCheckResult
import com.hilex.provider.api.ProviderConfig
import com.hilex.provider.api.SubscriptionRecoveredOutput
import com.hilex.provider.api.SubscriptionRecoveryStatus
import com.hilex.runtime.cli.client.CliModelProvider
import com.hilex.runtime.cli.client.CliRuntimeSupervisor
import com.hilex.runtime.cli.client.CliRuntimeVerification

/** Developer-only integration seam; implementations remain in their lifecycle owners. */
@Suppress("TooManyFunctions") // Implements the complete flavor boundary without loading subscriptions in Consumer.
internal object SubscriptionProviderModule : SubscriptionProviderIntegration {
    const val CODEX_ID = "subscription-codex"
    const val CLAUDE_ID = "subscription-claude"
    const val GROK_ID = "subscription-grok"
    const val COPILOT_ID = "subscription-copilot"
    const val ANTIGRAVITY_ID = "subscription-antigravity"
    override val providerIds: List<String> get() = ManagedSubscriptionCatalog.entries.map { it.id }

    private val capabilities =
        ProviderCapabilities(
            streaming = true,
            toolCalls = false,
            parallelToolCalls = false,
            vision = false,
            reasoning = false,
            jsonSchemaOutput = false,
            maxContextTokens = null,
            source = CapabilitySource.PROBED,
        )

    override fun recoverInterruptedResult(
        context: Context,
        storage: HelixStorage,
        turnId: String,
        modelCallId: String,
        localOnly: Boolean,
    ): SubscriptionRecoveredOutput? =
        SubscriptionResultRecovery(context, storage).recover(turnId, modelCallId, localOnly)

    override fun inspectInterruptedJob(
        context: Context,
        storage: HelixStorage,
        turnId: String,
        modelCallId: String,
        stop: Boolean,
    ): SubscriptionRecoveryStatus =
        SubscriptionJobRecovery(
            storage,
            com.hilex.runtime.cli.client
                .CliModelJobClient(CliRuntimeSupervisor(context)),
        ).inspect(turnId, modelCallId, stop)

    override fun cleanReplayEvidence(
        context: Context,
        storage: HelixStorage,
        after: String?,
    ): com.hilex.app.privacy.ProviderEvidenceCleanup = SubscriptionReplayCleanup(context, storage).clean(after)

    override fun ensureRegistered(storage: HelixStorage) {
        ManagedSubscriptionCatalog.entries.forEach { entry ->
            val existing = storage.providerConfigs.find(entry.id)
            val endpoint = NormalizedEndpoint.parse(entry.endpoint).full
            val sameEndpoint = existing?.endpoint == endpoint
            val spec =
                ProviderConfigSpec(
                    id = entry.id,
                    displayName = entry.label,
                    protocol = entry.protocol,
                    endpoint = endpoint,
                    model = "",
                    headersJson = "{}",
                    secretAlias = null,
                    provisioningKind = "MANAGED_ACCOUNT",
                    authKind = "MANAGED_ACCOUNT",
                    capabilitySnapshot =
                        existing?.capabilitySnapshot?.takeIf { sameEndpoint }
                            ?: ProviderCapabilities.toJsonString(capabilities.copy(streaming = false)),
                )
            if (existing == null) {
                storage.providerConfigs.save(spec)
            } else if (existing.displayName != entry.label || existing.model != spec.model ||
                !sameEndpoint
            ) {
                storage.providerConfigs.overwrite(spec)
            }
        }
    }

    override fun create(
        context: Context,
        config: ProviderConfig,
        imageSource: (() -> VisionImageSource)?,
    ): ModelProvider? =
        when (config.id) {
            CODEX_ID -> CodexSubscriptionProvider(context, config, imageSource = imageSource)
            ANTIGRAVITY_ID -> CodexSubscriptionProvider(context, config, CliModelProvider.ANTIGRAVITY, imageSource)
            CLAUDE_ID -> CodexSubscriptionProvider(context, config, CliModelProvider.CLAUDE)
            GROK_ID -> CodexSubscriptionProvider(context, config, CliModelProvider.GROK)
            COPILOT_ID -> CodexSubscriptionProvider(context, config, CliModelProvider.COPILOT)
            else -> null
        }

    override fun isManaged(providerId: String): Boolean = ManagedSubscriptionCatalog.find(providerId) != null

    override suspend fun probe(
        config: ProviderConfig,
        provider: ModelProvider,
    ): ProbeOutcome? =
        when {
            !isManaged(config.id) -> {
                null
            }

            config.model.isEmpty() -> {
                ProbeOutcome.Failed(1, ModelErrorCode.PROTOCOL, "MODEL_REQUIRED", false)
            }

            // Google uses the shared synthetic tool/vision probe.
            config.id == ANTIGRAVITY_ID -> {
                null
            }

            config.id == CODEX_ID && provider is CodexSubscriptionProvider -> {
                CodexCapabilityProbe(provider, allReasoningEfforts = false) { phase ->
                    android.util.Log.d("HelixCapabilityProbe", phase)
                }.run()
            }

            else -> {
                probeText(provider)
            }
        }

    private suspend fun probeText(provider: ModelProvider): ProbeOutcome =
        when (val result = provider.validateConfiguration()) {
            ProviderCheckResult.Ok -> ProbeOutcome.Ok(capabilities, models = null)
            is ProviderCheckResult.Failed -> ProbeOutcome.Failed(1, result.code, result.detail, result.retryable)
        }

    fun accountIntent(
        context: Context,
        providerId: String = CODEX_ID,
    ): Intent =
        Intent()
            .setComponent(
                ComponentName(
                    context.packageName,
                    "com.hilex.runtime.cli.app." + requireNotNull(ManagedSubscriptionCatalog.find(providerId)).activity,
                ),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    // Reuse the existing bounded IPC primitive; a stuck status read cannot grow threads or block resume forever.
    private val accountQueries =
        com.hilex.app.localmodel
            .LocalRuntimeCalls("HelixAccountStatus", capacity = 1)

    override suspend fun accountState(
        context: Context,
        providerId: String,
    ): ManagedAccountSnapshot? {
        val target = ManagedSubscriptionCatalog.find(providerId) ?: return null
        return kotlinx.coroutines.withTimeoutOrNull(3000L) {
            accountQueries.call {
                CliRuntimeSupervisor(context, bindTimeoutMillis = 2500L).accountState(target.platform)?.toSnapshot()
            }
        }
    }

    private fun com.hilex.runtime.cli.client.CliAccountState.toSnapshot() =
        ManagedAccountSnapshot(ManagedAccountSnapshot.State.valueOf(state), revision)

    override suspend fun accountStates(context: Context): Map<String, ManagedAccountSnapshot> =
        kotlinx.coroutines
            .withTimeoutOrNull(3000L) {
                accountQueries.call {
                    when (val result = CliRuntimeSupervisor(context, bindTimeoutMillis = 2500L).verify()) {
                        is CliRuntimeVerification.Verified -> {
                            result.status.accounts.mapKeys { "subscription-${it.key}" }.mapValues { (_, account) ->
                                account.toSnapshot()
                            }
                        }

                        is CliRuntimeVerification.Unavailable -> {
                            emptyMap()
                        }
                    }
                }
            }.orEmpty()

    override suspend fun openAccount(
        context: Context,
        providerId: String,
    ): ManagedProviderAccountResult {
        if (!isManaged(providerId)) return ManagedProviderAccountResult.NOT_SUPPORTED
        return if (CliRuntimeSupervisor(context).visibleUiCause() != null) {
            ManagedProviderAccountResult.RUNTIME_UNAVAILABLE
        } else {
            try {
                context.startActivity(accountIntent(context, providerId))
                ManagedProviderAccountResult.OPENED
            } catch (_: RuntimeException) {
                ManagedProviderAccountResult.RUNTIME_UNAVAILABLE
            }
        }
    }
}
