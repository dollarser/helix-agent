package com.hilex.app.provider

import com.hilex.core.model.Clock
import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelFailureDiagnostic
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.ProviderTransport
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.model.SecretAlias
import com.hilex.core.model.SystemClock
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.ProviderConfigEntity
import com.hilex.core.storage.entity.transportIdentity
import com.hilex.core.storage.repository.ProviderConfigSpec
import com.hilex.feature.conversation.application.EgressDisclosure
import com.hilex.provider.api.CapabilityProbe
import com.hilex.provider.api.CapabilitySource
import com.hilex.provider.api.ModelMetadata
import com.hilex.provider.api.ModelProvider
import com.hilex.provider.api.ProbeOutcome
import com.hilex.provider.api.ProviderCapabilities
import com.hilex.provider.api.ProviderConfig
import com.hilex.provider.api.ProviderContextSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The provider service (HXA-028): the ONLY production code path that builds
 * model providers and runs network operations against them. The UI dispatches
 * intents here and observes the [rows] StateFlow — it holds no network Job
 * (doc 02 section 12; HXA-028 task text).
 *
 * Persistence (all through [HelixStorage] repositories — the UI never touches
 * DAOs):
 * - the provider row: `provider_configs` (alias-only credential, HXA-020);
 * - the secret: `SecretStore` (Android Keystore, put only when the user typed
 *   a key — never into Room/logs/SavedStateHandle, NFR-007);
 * - the connection-test outcome: [ProviderTestStatusStore] (app state);
 *
 * User-configured HTTP endpoints carry a visible transport warning, not an extra
 * authorization requirement. Provider identity, credentials, channel eligibility
 * and model readiness retain their independent checks.
 */
@Suppress("TooManyFunctions", "LongParameterList")
class ProviderService(
    private val storage: HelixStorage,
    private val factory: ProviderFactory,
    private val testStatus: ProviderTestStatusStore,
    private val probe: CapabilityProbe = CapabilityProbe(),
    private val clock: Clock = SystemClock(),
    private val idGenerator: () -> String,
    private val managed: ManagedProviderHooks = ManagedProviderHooks(),
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    val contextSettingsStore: ProviderContextSettingsStore =
        ProviderContextSettingsStore(
            com.hilex.app.internal
                .InMemoryLineStore(),
        ),
    val localModels: com.hilex.app.localmodel.LocalModelService? = null,
    private val managedAccountsEnabled: Boolean = true,
    private val debugCustomApis: DebugCustomApiStore =
        DebugCustomApiStore(
            com.hilex.app.internal
                .InMemoryLineStore(),
        ),
) {
    private val _contextRevision = MutableStateFlow(0L)
    private val accountObservation =
        ManagedAccountObservation(storage, testStatus.accounts, managed, ::recordAccount, ::refreshNow)
    val sourceGroups: List<com.hilex.core.model.ProviderProvisioningKind>
        get() = ProviderChannelPolicy.groups(managedAccountsEnabled)

    suspend fun refreshManagedAccounts() {
        if (managedAccountsEnabled) accountObservation.refreshAll()
    }

    /** Caller owns the provider mutation gate. Preferences and existing sessions are retained. */
    private suspend fun recordAccount(
        source: ProviderConfigEntity,
        previous: ManagedAccountSnapshot,
        next: ManagedAccountSnapshot,
    ) {
        if (next != previous) {
            probeGate.mutate(source.id) {
                if (next.invalidates(previous)) invalidateAccountEvidence(source)
                testStatus.accounts.save(source.id, next)
            }
        }
    }

    private fun invalidateAccountEvidence(source: ProviderConfigEntity) {
        rowUi(source).knownModels.forEach { model ->
            val settings = contextSettingsStore.read(source.id, source.transportIdentity, model)
            contextSettingsStore.write(source.id, source.transportIdentity, model, settings.copy(serverWindow = null))
        }
        testStatus.clear(source.id)
        testStatus.modelMetadata.write(source.id, source.transportIdentity, emptyMap())
        storage.providerConfigs.overwrite(
            ProviderConfigSpec(
                id = source.id,
                displayName = source.displayName,
                protocol = source.protocol?.let(ProviderProtocol::parse),
                endpoint = source.endpoint,
                model = source.model,
                headersJson = source.headersJson,
                secretAlias = source.secretAlias,
                capabilitySnapshot = UNTESTED_PROVIDER_SNAPSHOT,
                provisioningKind = source.provisioningKind,
                transportKind = source.transportKind,
                authKind = source.authKind,
            ),
        )
    }

    suspend fun discoverModels(
        draft: ProviderDraft,
        apiKey: String?,
        existingId: String?,
    ): com.hilex.provider.api.ModelCatalogResult =
        withContext(Dispatchers.IO) {
            val existing = existingId?.let { storedConfig(it) }
            val key =
                apiKey?.takeIf { it.isNotBlank() } ?: existing
                    ?.takeIf { it.endpoint == draft.endpoint }
                    ?.auth
                    ?.let { it as? com.hilex.core.model.ProviderAuth.Secret }
                    ?.let { storage.secrets.get(it.alias) }
            discoverDraftModels(factory, draft, key)
        }

    suspend fun saveSelectedModels(
        id: String,
        models: List<String>,
    ) = saveModelSelection(id, ProviderModelSelection(models.distinct(), configured = true))

    suspend fun saveModelSelection(
        id: String,
        selection: ProviderModelSelection,
        expected: ProviderModelSelection? = null,
        expectedConfig: ProviderConfig? = null,
    ) = withContext(Dispatchers.IO) {
        probeGate.access {
            val config = storedConfig(id)
            if (expectedConfig != null && !sameProviderEditableConfig(config, expectedConfig)) {
                throw ProviderDraftSaveConflictException()
            }
            require(!BuiltInModel.owns(id)) { "Built-in conversation models are enabled by the service directory" }
            require(
                selection.models.none {
                    conversationProhibited(id, it, config.transport.cacheKey)
                },
            ) { "Model is not a conversation model" }
            if (config.transport is ProviderTransport.OnDeviceLocal) {
                require((selection.models + selection.customModels).all { it == config.model })
            }
            testStatus.selectedModels.save(id, selection, expected)
            refreshNow()
        }
    }

    /** Explicit directory fetch only; never generates or changes model choices. */
    suspend fun refreshModelCatalog(
        id: String,
        expectedConfig: ProviderConfig? = null,
    ): com.hilex.provider.api.ModelCatalogResult =
        withContext(workScope.coroutineContext.minusKey(kotlinx.coroutines.Job)) {
            modelCatalog.refresh(id, expectedConfig)
        }

    private val modelCatalog by lazy {
        ProviderCatalogDiscovery(
            factory,
            probeGate,
            ::storedConfig,
            accountObservation::read,
            builtInModels,
            testStatus,
            ::refreshNow,
        )
    }

    val contextRevision: StateFlow<Long> = _contextRevision.asStateFlow()
    private val contextOperations by lazy {
        ProviderContextOperations(
            factory,
            testStatus,
            contextSettingsStore,
            clock,
            probeGate,
            ::storedConfig,
            accountObservation::read,
            ::metadataFor,
            { _contextRevision.value++ },
            ::refresh,
            builtInModels,
        )
    }

    suspend fun contextSettings(
        providerId: String,
        model: String? = null,
        expectedConfig: ProviderConfig? = null,
    ): ProviderContextSettings = contextOperations.load(providerId, model, expectedConfig)

    suspend fun saveContextSettings(
        providerId: String,
        model: String,
        settings: ProviderContextSettings,
        expectedConfig: ProviderConfig? = null,
    ) = contextOperations.save(providerId, model, settings, expectedConfig)

    suspend fun discoverContextWindow(
        providerId: String,
        model: String,
        expectedConfig: ProviderConfig? = null,
    ): ProviderContextSettings =
        withContext(workScope.coroutineContext.minusKey(kotlinx.coroutines.Job)) {
            contextOperations.discover(providerId, model, expectedConfig)
        }

    private val workScope = scope
    private val _rows = MutableStateFlow<List<ProviderRowUi>>(emptyList())

    /** The provider list as persisted state + recorded test statuses. */
    val rows: StateFlow<List<ProviderRowUi>> = _rows.asStateFlow()

    /**
     * Network-operation counter (connect/list/stream calls entered the wire).
     * Exposed for the NFR-011 side-effect assertions: the instrumented tests
     * verify this number is unchanged across the Standard/Advanced switch.
     */
    private val _networkOperations = MutableStateFlow(0)
    val networkOperations: StateFlow<Int> = _networkOperations.asStateFlow()

    private val probeGate = ProviderProbeGate()
    internal val builtInModels =
        BuiltInModelDiscovery(
            testStatus.builtInCatalog,
            clock,
            { factory.create(storedConfig(BuiltInModel.PROVIDER_ID)) },
            ::refresh,
        )

    private val connectionProbe =
        ProviderConnectionProbe(
            storage,
            probeGate,
            factory,
            testStatus,
            probe,
            clock,
            managed,
            ::storedConfig,
            { providerId, model, detected ->
                val config = storedConfig(providerId)
                val previous = contextSettingsStore.read(providerId, config.transport.cacheKey, model)
                contextSettingsStore.write(
                    providerId,
                    config.transport.cacheKey,
                    model,
                    previous.copy(serverWindow = detected),
                )
                _contextRevision.value++
            },
            { _networkOperations.value += 1 },
            accountObservation::read,
        )

    /**
     * Re-reads persisted state into [rows] (call on app start and after
     * mutations). Thread-safe: the Room read runs on this service's IO scope,
     * never on the caller's (UI) thread.
     */
    fun refresh() {
        workScope.launch {
            if (managedAccountsEnabled) accountObservation.refreshAll() else refreshNow()
        }
    }

    /** Foreground/account events refresh only the internal account catalog, never probe generation. */
    fun refreshBuiltInModels() {
        workScope.launch { builtInModels.refresh(false) }
    }

    /** The actual read; only ever run on the service's IO scope. */
    @Suppress("SwallowedException") // corrupt row: the conservative empty fallback IS the handling
    private fun refreshNow() {
        _rows.value =
            try {
                storage.providerConfigs
                    .list()
                    .mapNotNull { entity ->
                        if (!ProviderChannelPolicy.permits(entity.provisioningKind, managedAccountsEnabled)) {
                            return@mapNotNull null
                        }
                        try {
                            rowUi(entity)
                        } catch (_: IllegalArgumentException) {
                            null
                        }
                    }.sortedBy { ProviderChannelPolicy.rank(it.id, managed.providerIds) }
            } catch (e: IllegalArgumentException) {
                // A corrupt provider row fails closed: it is not shown (it
                // cannot be selected for chat), and the provider screen shows
                // the recoverable list of the other rows.
                emptyList()
            }
    }

    /** One persisted provider as its UI row (a corrupt row throws IAE, fail-closed). */
    private fun rowUi(entity: ProviderConfigEntity): ProviderRowUi {
        val evidence = testStatus.modelEvidence.read(entity.id, entity.transportIdentity)
        val status = statusFor(entity.id)
        return providerRowUi(entity, status).copy(
            modelSelection = testStatus.selectedModels.selection(entity.id),
            backendModels = evidence.catalog ?: (status as? ConnectionTestStatus.Passed)?.modelIds,
            modelVerifications = evidence.verifications,
            modelGenerations = evidence.generations,
            accountState = if (managed.isManaged(entity.id)) testStatus.accounts.read(entity.id) else null,
            modelMetadata = testStatus.modelMetadata.read(entity.id, entity.transportIdentity),
            assetSizeBytes = localModels?.assetSize(entity.model),
            builtInCatalog = if (BuiltInModel.owns(entity.id)) builtInModels.current() else null,
        )
    }

    /** Allocate once per opened form; Cancel simply discards this in-memory session. */
    fun beginDraftSave(
        providerId: String? = null,
        expectedConfig: ProviderConfig? = null,
        expectedSelection: ProviderModelSelection = ProviderModelSelection(),
    ): ProviderDraftSaveSession {
        require((providerId == null) == (expectedConfig == null))
        require(expectedConfig == null || expectedConfig.id == providerId)
        return ProviderDraftSaveSession(providerId ?: idGenerator(), expectedConfig, expectedSelection)
    }

    private val draftPersistence by lazy {
        ProviderDraftPersistence(storage.providerConfigs, storage.secrets, testStatus, debugCustomApis, idGenerator)
    }

    /** Save one form with compensation across stores, retaining the same creation identity on retry. */
    suspend fun saveDraft(
        session: ProviderDraftSaveSession,
        draft: ProviderDraft,
        apiKey: String?,
        selection: ProviderModelSelection,
    ): String =
        withContext(Dispatchers.IO) {
            probeGate.mutate(session.providerId) {
                require(!managed.isManaged(session.providerId) && !BuiltInModel.owns(session.providerId))
                val transport = ProviderTransport.Network(draft.protocol, draft.endpoint).cacheKey
                require(selection.models.none { conversationProhibited(session.providerId, it, transport) })
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    draftPersistence.save(session, draft, apiKey, selection)
                    refreshNow()
                    session.providerId
                }
            }
        }

    /**
     * Persists a new provider from a composed [ProviderDraft].
     *
     * Rules (fail-closed, user-visible errors):
     * - a credential-required provider without a key is refused (FR-LLM-001);
     * - HTTP is the user's explicit endpoint choice; the UI warns without blocking;
     * - the typed key is stored in the Keystore under a fresh alias; the row
     *   stores the alias only (NFR-007).
     *
     * Returns the new provider id. The Room/Keystore work runs on this
     * service's IO scope (main-thread-safe for the UI to call).
     */
    suspend fun create(
        draft: ProviderDraft,
        apiKey: String?,
    ): String =
        saveDraft(
            beginDraftSave(),
            draft,
            apiKey,
            ProviderModelSelection(listOf(draft.model), configured = true),
        )

    /** Edits the user's provider; connection changes still invalidate old model evidence. */
    suspend fun update(
        providerId: String,
        draft: ProviderDraft,
        apiKey: String?,
    ) {
        val config = storedConfig(providerId)
        val selection = testStatus.selectedModels.selection(providerId)
        saveDraft(
            beginDraftSave(providerId, config, selection),
            draft,
            apiKey,
            selection,
        )
    }

    /** Deletes the provider (sessions keep their rows, providerId nulled by the FK). */
    suspend fun delete(providerId: String) {
        withContext(workScope.coroutineContext) {
            probeGate.mutate(providerId) {
                require(!managed.isManaged(providerId)) { "managed provider cannot be deleted" }
                require(!BuiltInModel.owns(providerId)) { "Bundled service cannot be deleted" }
                val entity = storage.providerConfigs.resolve(providerId)
                if (entity.secretAlias != null && entity.secretAlias != ProviderFactory.NO_KEY_ALIAS) {
                    storage.secrets.delete(SecretAlias(requireNotNull(entity.secretAlias)))
                }
                if (entity.provisioningKind == "ON_DEVICE_ASSET") localModels?.delete(entity.model)
                storage.providerConfigs.delete(providerId)
                debugCustomApis.clear(providerId)
                testStatus.selectedModels.clear(providerId)
                testStatus.clear(providerId)
                refreshNow()
            }
        }
    }

    /** API connection checks only fetch the directory; generation requires an explicit per-model action. */
    suspend fun runConnectionTest(
        providerId: String,
        modelId: String? = null,
        verifyGeneration: Boolean = false,
        expectedConfig: ProviderConfig? = null,
    ): ProbeOutcome =
        withContext(workScope.coroutineContext.minusKey(kotlinx.coroutines.Job)) {
            connectionProbe
                .run(
                    providerId,
                    modelId = modelId,
                    verifyGeneration = verifyGeneration,
                    expectedConfig = expectedConfig,
                ).also { refreshNow() }
        }

    /** Explicit capability detection; failures never invalidate a passed connection. */
    suspend fun runCapabilityTest(
        providerId: String,
        modelId: String? = null,
        expectedConfig: ProviderConfig? = null,
    ): ProbeOutcome =
        withContext(workScope.coroutineContext.minusKey(kotlinx.coroutines.Job)) {
            connectionProbe
                .run(
                    providerId,
                    detectCapabilities = true,
                    modelId = modelId,
                    expectedConfig = expectedConfig,
                ).also {
                    refreshNow()
                }
        }

    suspend fun installCuratedLocalModel(
        entryId: String,
        source: com.hilex.app.localmodel.LocalModelCatalogSource,
        onProgress: (com.hilex.app.localmodel.LocalModelTransferProgress) -> Unit = {},
    ): com.hilex.app.localmodel.LocalModelInstallResult =
        installLocalModel(onProgress) { models, progress -> models.downloadCatalog(entryId, source, progress) }

    suspend fun installManualLocalModel(
        url: String,
        hash: String,
        size: Long,
        name: String,
        onProgress: (com.hilex.app.localmodel.LocalModelTransferProgress) -> Unit = {},
    ): com.hilex.app.localmodel.LocalModelInstallResult =
        installLocalModel(onProgress) { models, progress -> models.download(url, hash, size, name, progress) }

    /** AndroidTest-only cleartext seam; completion still uses production install/probe orchestration. */
    internal suspend fun installLocalModelForTest(
        url: String,
        hash: String,
        size: Long,
        name: String,
        onProgress: (com.hilex.app.localmodel.LocalModelTransferProgress) -> Unit = {},
    ): com.hilex.app.localmodel.LocalModelInstallResult =
        installLocalModel(onProgress) { models, progress ->
            models.downloadForTest(url, hash, size, name, progress)
        }

    private suspend fun installLocalModel(
        onProgress: (com.hilex.app.localmodel.LocalModelTransferProgress) -> Unit,
        transfer: suspend (
            com.hilex.app.localmodel.LocalModelService,
            (com.hilex.app.localmodel.LocalModelTransferProgress) -> Unit,
        ) -> String,
    ): com.hilex.app.localmodel.LocalModelInstallResult =
        withContext(workScope.coroutineContext.minusKey(kotlinx.coroutines.Job)) {
            val models = requireNotNull(localModels) { "On-device models are unavailable" }
            val modelId = transfer(models, onProgress)
            refreshNow()
            val connection = connectionProbe.run(modelId)
            val capabilities =
                if (connection is ProbeOutcome.Ok) {
                    connectionProbe.run(modelId, detectCapabilities = true)
                } else {
                    null
                }
            refreshNow()
            com.hilex.app.localmodel
                .LocalModelInstallResult(modelId, modelId, connection, capabilities)
        }

    /**
     * The typed config of a persisted provider (fail-closed on corruption).
     * Runs on the service's IO scope (Room read).
     */
    suspend fun storedConfig(providerId: String): ProviderConfig =
        withContext(workScope.coroutineContext.minusKey(kotlinx.coroutines.Job)) {
            val entity = storage.providerConfigs.resolve(providerId)
            require(ProviderChannelPolicy.permits(entity.provisioningKind, managedAccountsEnabled)) {
                "Managed subscriptions are not available in this channel"
            }
            configFrom(entity).also {
                if (BuiltInModel.owns(providerId) || it.connection.provisioning ==
                    com.hilex.core.model.ProviderProvisioningKind.BUNDLED_SERVICE
                ) {
                    BuiltInModel.validate(it)
                }
            }
        }

    /** Explicit local reveal only. Never exposes bundled or runtime-managed credentials. */
    suspend fun revealUserConfiguredApiKey(providerId: String): String? =
        revealConfiguredProviderKey(storage, providerId, managed.isManaged(providerId))

    suspend fun openManagedAccount(providerId: String): ManagedProviderAccountResult =
        withContext(workScope.coroutineContext) {
            if (!managedAccountsEnabled || !managed.isManaged(providerId)) {
                ManagedProviderAccountResult.NOT_SUPPORTED
            } else {
                managed.openAccount(providerId)
            }
        }

    /**
     * The model provider for a persisted config (chat service entry point).
     * Runs on the service's IO scope (Room read).
     */
    suspend fun modelProviderFor(
        providerId: String,
        modelId: String? = null,
        providerSnapshot: String? = null,
    ): ModelProvider {
        val account =
            if (managed.isManaged(providerId)) {
                testStatus.accounts.read(providerId).takeIf { it.ready } ?: accountObservation.read(providerId)
            } else {
                null
            }
        val stored =
            try {
                storedConfig(providerId)
            } catch (error: IllegalArgumentException) {
                if (providerSnapshot != null) {
                    throw com.hilex.core.agent
                        .ProviderBindingChangedException()
                }
                throw error
            }
        val target = modelId ?: stored.model
        require(target.isNotBlank()) { "Select a model before starting a conversation" }
        val config = stored.copy(model = target)
        providerSnapshot?.let { ProviderTurnSnapshot.requireTarget(it, config) }
        if (config.transport is ProviderTransport.Network) _networkOperations.value += 1
        val selectableAtBinding = chatSelectable(providerId)
        val provider = factory.create(config)
        val catalogIdentity = testStatus.builtInCatalog.identity()
        return BoundModelProvider(provider, config.model, conversationAllowed = {
            !conversationProhibited(providerId, config.model, stored.transport.cacheKey)
        }, onFailure = { error ->
            if (BuiltInModel.owns(providerId) && modelDirectoryRejected(error)) {
                workScope.launch {
                    if (testStatus.builtInCatalog.identity() == catalogIdentity) builtInModels.refresh(true)
                }
            }
        }, configurationCurrent = {
            configurationStillUsable(stored, selectableAtBinding)
        }, subscriptionAccount = account?.revision?.let(::BoundSubscriptionAccount)) {
            accountRejection(providerId, account, catalogIdentity)
        }
    }

    private suspend fun configurationStillUsable(
        stored: ProviderConfig,
        selectableAtBinding: Boolean,
    ): Boolean {
        val current =
            try {
                storedConfig(stored.id)
            } catch (_: IllegalArgumentException) {
                return false
            }
        val selectable = chatSelectable(stored.id)
        val edited =
            statusFor(stored.id) == ConnectionTestStatus.Untested && stored.id in testStatus.changedConfigurations
        return stored.permitsBoundSend(current, selectable, selectableAtBinding && (selectable || edited))
    }

    private suspend fun accountRejection(
        providerId: String,
        account: ManagedAccountSnapshot?,
        catalogIdentity: List<String>,
    ): ModelEvent.Error? {
        val observed = accountObservation.read(providerId)
        if (observed?.state in setOf(ManagedAccountSnapshot.State.UNKNOWN, ManagedAccountSnapshot.State.UNAVAILABLE)) {
            return ModelEvent.Error(
                ModelErrorCode.TRANSPORT,
                true,
                ModelFailureDiagnostic(
                    ModelFailureDiagnostic.Stage.CONFIGURATION,
                    ModelFailureDiagnostic.Reason.ACCOUNT_STATE_UNAVAILABLE,
                    adapterRetryable = true,
                ),
            )
        }
        val failedCheck = statusFor(providerId) as? ConnectionTestStatus.Failed
        val denied = !BuiltInModel.owns(providerId) && failedCheck?.code == com.hilex.core.model.ModelErrorCode.AUTH
        val catalog = testStatus.builtInCatalog
        val bundledCurrent =
            !BuiltInModel.owns(providerId) || (catalog.accountAvailable() && catalog.identity() == catalogIdentity)
        val accountCurrent = observed?.revision == account?.revision && observed?.ready != false
        return if (denied || !accountCurrent || !bundledCurrent) ModelEvent.Error(ModelErrorCode.AUTH, false) else null
    }

    private fun conversationProhibited(
        providerId: String,
        model: String,
        identity: String,
    ): Boolean {
        val purposes =
            if (BuiltInModel.owns(providerId)) {
                builtInModels.current().purposes[model].orEmpty()
            } else {
                testStatus.modelMetadata
                    .read(providerId, identity)[model]
                    ?.purposes
                    .orEmpty()
            }
        return purposes.isNotEmpty() && com.hilex.provider.api.ModelPurpose.CHAT !in purposes
    }

    /** The test status of one provider (UI rows are rebuilt from this). */
    fun statusFor(providerId: String): ConnectionTestStatus = testStatus.statusFor(providerId)

    internal val bindings by lazy {
        ProviderBindingValidation(
            storage,
            testStatus,
            { rows.value },
            managed.isManaged,
        )
    }

    /** Bundled contract permits attempting a request; it is not a successful connection test. */
    fun chatSelectable(providerId: String): Boolean =
        (BuiltInModel.owns(providerId) && testStatus.builtInCatalog.accountAvailable()) ||
            (
                !BuiltInModel.owns(providerId) && statusFor(providerId) is ConnectionTestStatus.Passed &&
                    (!managed.isManaged(providerId) || testStatus.accounts.read(providerId).ready)
            )

    /**
     * The egress-disclosure target for one provider (doc 10 section 2.6): the
     * display + residence facts the pre-send gate shows. Derived from the
     * persisted endpoint only — never from the template name.
     */
    suspend fun egressTargetFor(providerId: String): EgressDisclosure.EgressTarget =
        egressTargetFor(storedConfig(providerId))

    internal fun egressTargetFor(config: ProviderConfig): EgressDisclosure.EgressTarget =
        EgressDisclosure.EgressTarget(
            providerId = config.id,
            providerName = config.displayName,
            protocol = (config.transport as? ProviderTransport.Network)?.protocol,
            origin = (config.transport as? ProviderTransport.Network)?.endpoint?.origin.orEmpty(),
            residence = config.residence(),
        )

    /**
     * The parsed capability snapshot of one persisted provider (HXA-055): [ProviderCapabilities]
     * or null when the stored snapshot is missing/corrupt — a NULL is read by the caller as
     * "no confirmed capability" (fail closed: the send path blocks, the probe re-establishes).
     */
    @Suppress("SwallowedException") // an unparseable snapshot IS the null outcome (fail closed)
    suspend fun capabilitiesFor(providerId: String, model: String? = null): ProviderCapabilities? =
        runCatching {
            if (!chatSelectable(providerId)) return@runCatching null
            if (BuiltInModel.owns(providerId)) {
                storedConfig(providerId)
                return@runCatching BuiltInModel.capabilitiesFor(model ?: BuiltInModel.MODEL_ID)
            }
            if (model == null) {
                ProviderCapabilities.parse(storage.providerConfigs.resolve(providerId).capabilitySnapshot)
            } else {
                withContext(workScope.coroutineContext.minusKey(kotlinx.coroutines.Job)) {
                    val entity = storage.providerConfigs.resolve(providerId)
                    rowUi(entity)
                        .copy(capabilities = ProviderCapabilities.parse(entity.capabilitySnapshot))
                        .capabilitiesForModel(model)
                }
            }
        }.onFailure { failure ->
            if (failure is kotlinx.coroutines.CancellationException) throw failure
        }.getOrNull()

    fun metadataFor(
        providerId: String,
        model: String,
    ): ModelMetadata? =
        rows.value
            .firstOrNull { it.id == providerId }
            ?.modelMetadata
            ?.get(model)

    fun resolveReasoning(
        providerId: String,
        model: String,
        preferred: ReasoningEffort,
    ): ReasoningEffort = supportedReasoning(preferred, reasoningOptions(providerId, model))

    fun reasoningOptions(
        providerId: String,
        model: String,
    ): List<ReasoningEffort> {
        val row = rows.value.firstOrNull { it.id == providerId } ?: return emptyList()
        return row.reasoningOptionsFor(model)
    }

    /**
     * The user-visible manual vision declaration (HXA-0014 §4 / ADR-0014: vision "must come from
     * a real probe or a user-visible manual configuration"): flips [enabled] on the stored
     * snapshot and marks the source [CapabilitySource.MANUAL] so the UI shows 「手动声明」. A
     * re-run connection test replaces the whole snapshot (the probe result wins over the
     * manual mark — the probe is the stronger evidence).
     */
    suspend fun declareVisionCapability(
        providerId: String,
        enabled: Boolean,
        expectedConfig: ProviderConfig? = null,
    ) = withContext(Dispatchers.IO) {
        probeGate.mutate(providerId) {
            require(!managed.isManaged(providerId)) { "managed provider capabilities cannot be overridden" }
            require(!BuiltInModel.owns(providerId)) { "Bundled service capabilities are project-declared" }
            val row = storage.providerConfigs.resolve(providerId)
            if (expectedConfig != null && !sameProviderEditableConfig(configFrom(row), expectedConfig)) {
                throw ProviderDraftSaveConflictException()
            }
            storeVisionDeclaration(storage, row, enabled, testStatus, clock.now().toEpochMilli())
            refreshNow()
        }
    }
}
