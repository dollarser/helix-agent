package com.hilex.app.plugin

import android.content.Context
import android.net.Uri
import com.hilex.app.connector.ConnectorOAuthClientSetup
import com.hilex.app.mcp.McpAppService
import com.hilex.core.model.SecretAlias
import com.hilex.core.storage.HelixStorage
import com.hilex.extensions.mcp.McpHandshakeSnapshot
import com.hilex.extensions.mcp.oauth.McpOAuthVendor
import com.hilex.extensions.mcp.oauth.mcpOAuthVendor
import com.hilex.extensions.plugin.PluginPackage
import com.hilex.extensions.plugin.PluginPackageReader
import com.hilex.extensions.plugin.skillPresentation
import com.hilex.extensions.skills.SkillEnablementScope
import com.hilex.extensions.skills.SkillImportService
import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillRepository
import java.nio.file.Files

/** UI facade: bounded metadata and references enter Room; credentials remain in SecretStore. */
@Suppress("TooManyFunctions", "LongParameterList") // Existing owners plus a read-only Browser host probe.
class PluginService(
    private val context: Context,
    private val storage: HelixStorage,
    private val mcp: McpAppService,
    private val importer: SkillImportService,
    private val skills: SkillRepository,
    val oauthCoordinator: com.hilex.app.mcp.oauth.McpOAuthCoordinator? = null,
    val catalog: PluginCatalog = PluginCatalog(storage),
    private val installBoundary: (String) -> Unit = {},
    private val nativeRegistry: com.hilex.extensions.plugin.PluginRegistry? = null,
    private val browserHostAvailable: () -> Boolean = { false },
    toolNames: () -> Set<String> = { emptySet() },
) {
    private val readiness = PluginReadinessProjection(storage, mcp, nativeRegistry, browserHostAvailable)

    val skillSupport =
        com.hilex.app.skills
            .SkillSupportService(skills, this, toolNames)

    private val snapshots = context.filesDir.toPath().resolve("skills/snapshots")
    private val reader = PluginPackageReader()

    fun previewJson(text: String): PluginPackage = reader.readJson(text.toByteArray(Charsets.UTF_8))

    fun standaloneSkills(sessionId: String? = null) =
        skills.listSelectable(sessionId).filter {
            catalog.independentlyInstalled(it.key) && nativeRegistry?.ownsSkill(it.key) != true
        }

    fun selectSkill(
        key: com.hilex.extensions.skills.SkillKey,
        sessionId: String,
        selected: Boolean,
    ) {
        require(catalog.independentlyInstalled(key)) { "PLUGIN_OWNED_SKILL" }
        require(nativeRegistry?.ownsSkill(key) != true) { "PLUGIN_OWNED_SKILL" }
        skills.setEnabled(key, selected, com.hilex.extensions.skills.SkillEnablementScope.SESSION, sessionId)
    }

    fun preview(
        uri: Uri,
        cancelled: () -> Boolean = { false },
    ): PluginPackage = previewBytes(captureImport(uri, cancelled))

    fun previewFile(
        files: com.hilex.app.files.FileManagerService,
        path: com.hilex.core.workspace.FileScopePath,
        cancelled: () -> Boolean = { false },
    ): PluginPackage = previewBytes(files.captureImport(path, PluginPackageReader.MAX_BYTES.toLong(), cancelled))

    private fun previewBytes(bytes: ByteArray): PluginPackage =
        previewPluginInput(bytes, context.cacheDir.toPath(), reader)

    fun captureImport(
        uri: Uri,
        cancelled: () -> Boolean = { false },
    ): ByteArray =
        context.contentResolver.openInputStream(uri).use { input ->
            com.hilex.app.files.ImportFileCapture
                .read(requireNotNull(input), PluginPackageReader.MAX_BYTES.toLong(), cancelled)
        }

    @Synchronized
    fun install(
        bundle: PluginPackage,
        identity: String = "local:${bundle.source}:${bundle.contentHash}",
        expectedRevision: Long? = null,
        cancelled: () -> Boolean = { false },
        sessionScoped: Boolean = true,
    ): InstalledPlugin =
        synchronized(catalog.mutationLock) {
            try {
                skills.withSnapshotReferences {
                    PluginInstaller(
                        context.cacheDir.toPath(),
                        snapshots,
                        importer,
                        skills,
                        catalog,
                        installBoundary,
                    ) {
                        cleanupPending = true
                    }.install(bundle, identity, expectedRevision, cancelled, sessionScoped)
                }
            } finally {
                runCatching { cleanupRetired() }.onFailure { cleanupPending = true }
            }
        }

    fun list(): List<InstalledPlugin> = catalog.list()

    internal fun expertSkills() = skills.listSelectable()

    fun sessionTitle(sessionId: String): String = storage.sessions.resolve(sessionId).title

    private fun unavailablePluginName() = PluginName(context.getString(com.hilex.app.R.string.plugin_unavailable_name))

    /** Composer summary reads committed selection metadata without probing every runtime. */
    fun selectedNames(sessionId: String): List<PluginName> =
        synchronized(catalog.mutationLock) {
            val names = list().associate { it.id to it.pluginName() }
            catalog.effectiveSelected(sessionId).map { names[it] ?: unavailablePluginName() }
        }

    /** Session selection is the user-facing enablement control; it never edits future defaults. */
    fun selectFromUser(
        sessionId: String,
        pluginId: String,
        enabled: Boolean,
    ) = synchronized(catalog.mutationLock) {
        storage.sessions.resolve(sessionId)
        if (enabled) prepareUserSelection(pluginId)
        catalog.selectFromUser(sessionId, pluginId, enabled)
    }

    /** Apply a picker draft atomically; a stale picker cannot overwrite another selection. */
    fun applySessionSelection(
        sessionId: String,
        expected: Map<String, Boolean>,
        selected: Set<String>,
    ) = synchronized(catalog.mutationLock) {
        storage.withTransaction {
            storage.sessions.resolve(sessionId)
            val changes =
                pluginSelectionChanges(expected, selected, catalog.selected(sessionId), sessionRows(sessionId))
            changes.forEach { (id, after) -> catalog.select(sessionId, id, after) }
        }
    }

    fun setDefaultFromUser(
        pluginId: String,
        enabled: Boolean,
    ) = synchronized(catalog.mutationLock) {
        if (enabled) prepareUserSelection(pluginId)
        catalog.setDefault(pluginId, enabled)
    }

    private fun prepareUserSelection(pluginId: String) {
        val record = requireNotNull(list().singleOrNull { it.id == pluginId }) { "PLUGIN_NOT_INSTALLED" }
        record.native?.let {
            val registry =
                nativeRegistry ?: throw PluginSelectionUnavailable(PluginSetupReason.HOST_UNAVAILABLE, pluginId)
            val error = registry.selectionError(it.pluginId)
            pluginSetupReason(error)?.let { reason -> throw PluginSelectionUnavailable(reason, pluginId) }
        }
        if (!record.enabled) {
            // Re-enabling availability must not revive dormant choices in other conversations.
            // Revoke durable choices before publishing availability; a later failure stays closed.
            storage.withTransaction {
                storage.connectors.clearPluginSelections(pluginId)
                catalog.setDefault(pluginId, false)
            }
            setEnabled(pluginId, true)
        }
    }

    fun bundledSkillContents(pluginId: String) = nativeRegistry?.contents(pluginId)?.skills.orEmpty()

    fun bundledToolDescriptions(pluginId: String) = nativeRegistry?.contents(pluginId)?.tools.orEmpty()

    fun bundledRequiredInstructions(pluginId: String) =
        nativeRegistry?.contents(pluginId)?.requiredInstructions.orEmpty()

    fun bundledDescription(pluginId: String) = nativeRegistry?.find(pluginId)?.description.orEmpty()

    fun sessionRows(
        sessionId: String,
        pluginId: String? = null,
    ): List<PluginSessionRow> {
        val selected = catalog.selected(sessionId)
        val installed = list().filter { it.sessionScoped }.associateBy { it.id }
        val turnId =
            storage.turns
                .listActive()
                .singleOrNull { it.sessionId == sessionId }
                ?.id
        val items = skills.list().associateBy { it.key }
        val readable = skills.listForModel(sessionId, turnId).map { it.key }.toSet()
        return (installed.keys + selected).filter { pluginId == null || it == pluginId }.map { id ->
            val record = installed[id]
            val readiness = record?.let { readiness.snapshot(it, items, readable) }
            PluginSessionRow(
                id,
                record?.pluginName() ?: unavailablePluginName(),
                id in selected,
                record != null && catalog.defaultSelected(id),
                record != null,
                readiness?.fullyReady == true,
                record?.enabled ?: false,
                readiness?.ready ?: 0,
                readiness?.components?.size ?: 0,
                readiness?.hasSkippedComponents ?: false,
                readiness?.setup,
                readiness?.copy(selected = id in selected),
                id in catalog.expertSelected(sessionId),
            )
        }
    }

    internal fun componentReadiness(
        record: InstalledPlugin,
        sessionId: String? = null,
        turnId: String? = null,
    ): PluginReadinessSnapshot {
        val readable = sessionId?.let { skills.listForModel(it, turnId).map { item -> item.key }.toSet() }
        return readiness.snapshot(record, skills.list().associateBy { it.key }, readable)
    }

    /** Same read-only snapshot as the UI; request exposure still re-enters the normal dispatcher. */
    fun promptContext(
        sessionId: String,
        turnId: String?,
    ): PluginPromptContext {
        // Deliberately outside mutationLock: accepted input lookup may acquire a Room transaction.
        val references = nativeRegistry?.sessionReferences(sessionId).orEmpty()
        val activations = skills.presentationActivations(sessionId, turnId)
        return synchronized(catalog.mutationLock) {
            val native = nativeRegistry?.nativeContentSnapshot(sessionId, references).orEmpty()
            val skillFacts =
                skills.presentationSnapshot(
                    sessionId,
                    activations,
                    native.skillPresentation(),
                )
            val selected = catalog.effectiveSelected(sessionId)
            val installed = list()
            val items = skillFacts.installed.associateBy { it.key }
            val readable = skillFacts.model.map { it.key }.toSet()
            val nativeFacts = native.associateBy { it.owner.pluginId }
            val snapshots =
                installed.sortedByDescending { it.id in selected }.take(64).map {
                    readiness.snapshot(it, items, readable, nativeFacts).copy(selected = it.id in selected)
                }
            PluginPromptContext(
                com.hilex.extensions.plugin
                    .presentationContributions(native, skillFacts),
                pluginReadinessContext(
                    snapshots,
                    installed.size,
                    browserHostAvailable(),
                    installed.count { it.id in selected },
                ),
                skillFacts.model.filter { it.enabled }.map { it.key },
            )
        }
    }

    fun requestReadiness(
        sessionId: String,
        turnId: String? = null,
    ): PluginReadinessContext =
        run {
            val selected = catalog.effectiveSelected(sessionId)
            val installed = list()
            val items = skills.list().associateBy { it.key }
            val readable = skills.listForModel(sessionId, turnId).map { it.key }.toSet()
            val snapshots =
                installed.sortedByDescending { it.id in selected }.take(64).map {
                    readiness.snapshot(it, items, readable).copy(selected = it.id in selected)
                }
            pluginReadinessContext(
                snapshots,
                installed.size,
                browserHostAvailable(),
                installed.count {
                    it.id in
                        selected
                },
            )
        }

    /** Changes availability only. No connection, model request, credential deletion or approval. */
    fun setEnabled(
        pluginId: String,
        enabled: Boolean,
    ) {
        synchronized(catalog.mutationLock) {
            val record = requireNotNull(list().singleOrNull { it.id == pluginId }) { "PLUGIN_NOT_INSTALLED" }
            val native = record.native
            if (native != null) {
                requireNotNull(nativeRegistry) { "PLUGIN_HOST_COMPONENT_UNAVAILABLE" }
                    .setEnabled(native.pluginId, enabled)
            } else {
                setPortableEnabled(record, enabled)
            }
        }
    }

    private fun setPortableEnabled(
        record: InstalledPlugin,
        enabled: Boolean,
    ) {
        if (record.enabled != enabled) {
            // Revoke before re-enabling too: a previous failed revocation cannot revive an old binding.
            val servers =
                storage.mcpServers
                    .list()
                    .map { it.id }
                    .toSet()
            record.endpoints.filter { it.id in servers }.forEach { mcp.disable(it.id) }
            catalog.publish(record.copy(enabled = enabled, revision = record.revision + 1), record.revision)
        }
    }

    @Synchronized
    fun repairNative(pluginId: String) {
        synchronized(catalog.mutationLock) {
            val record = requireNotNull(list().singleOrNull { it.id == pluginId }) { "PLUGIN_NOT_INSTALLED" }
            val native = requireNotNull(record.native) { "PLUGIN_NOT_BUNDLED" }
            requireNotNull(nativeRegistry) { "PLUGIN_HOST_COMPONENT_UNAVAILABLE" }.repair(native.pluginId)
        }
    }

    /** Registers only on an explicit connection-test action, with a fresh local credential. */
    suspend fun test(
        endpoint: InstalledEndpoint,
        bearer: String,
    ): McpHandshakeSnapshot {
        prepareEndpoint(endpoint, bearer)
        return mcp.testConnection(endpoint.id)
    }

    val oauthRedirectUri: String get() = requireNotNull(oauthCoordinator).defaultRedirectUri

    fun hasOAuthToken(endpoint: InstalledEndpoint): Boolean = oauthCoordinator?.hasToken(endpoint.id) == true

    suspend fun prepareOAuth(
        endpoint: InstalledEndpoint,
        clientId: String,
        scope: String = "",
        redirectUri: String = oauthRedirectUri,
    ): com.hilex.app.mcp.oauth.McpOAuthPreparedAuth {
        val coordinator = requireNotNull(oauthCoordinator) { "OAuth coordinator not available" }
        requireOwned(endpoint)
        disable(endpoint)
        val preparation = coordinator.beginPreparation(endpoint.id)
        val metadata = resolveOAuthMetadata(coordinator, endpoint.endpoint.url)
        coordinator.requireRedirect(redirectUri)
        val identity = coordinator.clients.resolve(endpoint.id, metadata, redirectUri, clientId)
        requireOwned(endpoint)
        val isSlack = mcpOAuthVendor(endpoint.endpoint.url) == McpOAuthVendor.SLACK
        val isCustomScheme = !redirectUri.startsWith("http://") && !redirectUri.startsWith("https://")
        val extraParams = mutableMapOf<String, String>()
        val paramScope: String
        if (isSlack && isCustomScheme) {
            extraParams["user_scope"] = scope
            paramScope = ""
        } else {
            paramScope = scope
        }
        return coordinator.prepareAuthorization(
            serverId = endpoint.id,
            clientId = identity.clientId,
            metadata = metadata,
            scope = paramScope,
            redirectUri = redirectUri,
            extraParams = extraParams,
            resource = endpoint.endpoint.url,
            preparationId = preparation,
        )
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun resolveOAuthMetadata(
        coordinator: com.hilex.app.mcp.oauth.McpOAuthCoordinator,
        endpointUrl: String,
    ): com.hilex.extensions.mcp.oauth.McpOAuthServerMetadata =
        when (mcpOAuthVendor(endpointUrl)) {
            McpOAuthVendor.SLACK -> {
                com.hilex.extensions.mcp.oauth.McpOAuthServerMetadata(
                    issuer = "https://slack.com",
                    authorizationEndpoint = "https://slack.com/oauth/v2/authorize",
                    tokenEndpoint = "https://slack.com/api/oauth.v2.access",
                    revocationEndpoint = "https://slack.com/api/auth.revoke",
                )
            }

            McpOAuthVendor.GITHUB -> {
                com.hilex.extensions.mcp.oauth.McpOAuthServerMetadata(
                    issuer = "https://github.com",
                    authorizationEndpoint = "https://github.com/login/oauth/authorize",
                    tokenEndpoint = "https://github.com/login/oauth/access_token",
                    deviceAuthorizationEndpoint = "https://github.com/login/device/code",
                )
            }

            else -> {
                coordinator.discoverMetadata(endpointUrl)
            }
        }

    suspend fun getOAuthMetadata(endpoint: InstalledEndpoint): com.hilex.extensions.mcp.oauth.McpOAuthServerMetadata {
        val coordinator = requireNotNull(oauthCoordinator) { "OAuth coordinator not available" }
        requireOwned(endpoint)
        return resolveOAuthMetadata(coordinator, endpoint.endpoint.url)
    }

    val clientSetup: ConnectorOAuthClientSetup get() = ConnectorOAuthClientSetup(this)

    suspend fun requestDeviceCode(
        endpoint: InstalledEndpoint,
        clientId: String,
        scope: String = "",
    ): com.hilex.extensions.mcp.oauth.McpDeviceCodeResponse {
        val coordinator = requireNotNull(oauthCoordinator) { "OAuth coordinator not available" }
        requireOwned(endpoint)
        val preparation = coordinator.beginPreparation(endpoint.id)
        val metadata = resolveOAuthMetadata(coordinator, endpoint.endpoint.url)
        disable(endpoint)
        val identity = coordinator.clients.resolve(endpoint.id, metadata, oauthRedirectUri, clientId)
        requireOwned(endpoint)
        return coordinator.requestDeviceAuth(
            endpoint.id,
            metadata,
            endpoint.endpoint.url,
            identity.clientId,
            scope,
            preparation,
        )
    }

    suspend fun pollDeviceTokenOnce(
        endpoint: InstalledEndpoint,
        state: String,
    ): com.hilex.extensions.mcp.oauth.McpDevicePollResult {
        requireOwned(endpoint)
        return requireNotNull(oauthCoordinator).pollDeviceTokenOnce(endpoint.id, endpoint.endpoint.url, state)
    }

    fun cancelOAuth(endpoint: InstalledEndpoint) {
        requireOwned(endpoint)
        oauthCoordinator?.cancel(endpoint.id)
    }

    suspend fun testOAuth(endpoint: InstalledEndpoint): McpHandshakeSnapshot {
        requireOwned(endpoint)
        val tokenAlias =
            com.hilex.app.mcp.oauth.McpOAuthCoordinator
                .tokenAlias(endpoint.id)
        val existing = storage.mcpServers.list().firstOrNull { it.id == endpoint.id }
        if (existing == null) {
            mcp.registerDisabled(
                endpoint.id,
                endpoint.endpoint.url,
                tokenAlias,
            )
        } else {
            storage.mcpServers.replaceAuthAlias(endpoint.id, tokenAlias)
        }
        mcp.disable(endpoint.id)
        return mcp.testConnection(endpoint.id)
    }

    suspend fun revokeOAuth(endpoint: InstalledEndpoint): com.hilex.extensions.mcp.oauth.McpOAuthRevocationResult {
        requireOwned(endpoint)
        disable(endpoint)
        val coordinator = requireNotNull(oauthCoordinator) { "OAuth coordinator not available" }
        return coordinator.revokeAndClear(endpoint.id)
    }

    @Synchronized
    private fun prepareEndpoint(
        endpoint: InstalledEndpoint,
        bearer: String,
    ) {
        requireOwned(endpoint)
        val existing = storage.mcpServers.list().firstOrNull { it.id == endpoint.id }
        val alias = SecretAlias(endpoint.id)
        if (bearer.isNotBlank()) {
            require(
                bearer.length <= 8192 && bearer.none { it.isWhitespace() || it.code < 32 },
            ) { "CONNECTOR_INVALID_CREDENTIAL" }
            storage.secrets.put(alias, bearer)
        }
        if (existing == null) {
            mcp.registerDisabled(
                endpoint.id,
                endpoint.endpoint.url,
                alias.value.takeIf { bearer.isNotBlank() || endpoint.endpoint.needsCredential },
            )
        } else if (bearer.isNotBlank()) {
            storage.mcpServers.replaceAuthAlias(endpoint.id, alias.value)
        }
        mcp.disable(endpoint.id)
    }

    @Synchronized
    fun enable(
        endpoint: InstalledEndpoint,
        snapshot: McpHandshakeSnapshot,
        selected: Set<String>,
    ) {
        synchronized(catalog.mutationLock) {
            requireOwned(endpoint)
            check(list().single { endpoint in it.endpoints }.enabled) { "PLUGIN_DISABLED" }
            require(snapshot.serverId.value == endpoint.id) { "CONNECTOR_WRONG_SERVER" }
            mcp.enable(snapshot, selected)
        }
    }

    @Synchronized
    fun disable(endpoint: InstalledEndpoint) {
        requireOwned(endpoint)
        if (storage.mcpServers.list().any { it.id == endpoint.id }) mcp.disable(endpoint.id)
    }

    fun enabled(endpoint: InstalledEndpoint): Boolean = mcp.isActive(endpoint.id)

    fun inspectSkill(key: SkillKey): String {
        require(list().any { key in it.skills }) { "CONNECTOR_UNKNOWN_SKILL" }
        return skills.inspect(key).rawContent
    }

    fun knownToolNames(endpoint: InstalledEndpoint): List<String> {
        requireOwned(endpoint)
        return storage.mcpCapabilities
            .listByServer(endpoint.id)
            .filter { it.kind == "tool" }
            .map { it.name }
    }

    fun skillEnabled(key: SkillKey): Boolean = skills.list().any { it.key == key && it.enabled }

    @Synchronized
    fun setSkillEnabled(
        key: SkillKey,
        enabled: Boolean,
    ) {
        require(list().any { key in it.skills }) { "CONNECTOR_UNKNOWN_SKILL" }
        skills.setEnabled(key, enabled, SkillEnablementScope.GLOBAL)
    }

    @Synchronized
    fun remove(record: InstalledPlugin) =
        synchronized(catalog.mutationLock) {
            require(record.native == null) { "PLUGIN_BUNDLED_USE_DISABLE" }
            skills.withSnapshotReferences {
                catalog.remove(record)
                skills.replacePluginSkills(record.id, "", emptyList())
            }
            cleanupRetired()
        }

    @Volatile
    var cleanupPending: Boolean = false
        private set

    /** Cleanup failure never rolls back an already published installation. */
    @Suppress("TooGenericExceptionCaught")
    @Synchronized
    fun cleanupRetired() =
        synchronized(catalog.mutationLock) {
            cleanupPending = false
            cleanupStaging()
            try {
                val installed = catalog.list()
                val owners = installed.filter { it.skills.isNotEmpty() }.map { it.id }.toSet()
                skills.pluginSnapshotKeys().map { it.ownerId }.distinct().filterNot(owners::contains).forEach {
                    skills.replacePluginSkills(it, "", emptyList())
                }
                cleanPluginPackages(snapshots, installed)
            } catch (_: Exception) {
                cleanupPending = true
            }
            catalog.retiredEndpoints().forEach { id ->
                try {
                    val cleaned =
                        mcp.cleanupIfIdle(id) {
                            if (storage.mcpServers.list().any { it.id == id }) mcp.delete(id)
                            storage.secrets.delete(SecretAlias(id))
                            oauthCoordinator?.clearLocal(id)
                        }
                    if (!cleaned) cleanupPending = true
                } catch (_: Exception) {
                    cleanupPending = true
                }
            }
        }

    @Suppress("TooGenericExceptionCaught") // failed cache cleanup is visible and retried, never rolls back publication
    private fun cleanupStaging() {
        try {
            Files.list(context.cacheDir.toPath()).use { paths ->
                paths.filter { it.fileName.toString().startsWith("connector-skills-") }.forEach { root ->
                    deleteStagingTree(root)
                }
            }
        } catch (_: Exception) {
            cleanupPending = true
        }
    }

    private fun deleteStagingTree(root: java.nio.file.Path) {
        Files.walk(root).use { files ->
            files.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }

    private fun requireOwned(endpoint: InstalledEndpoint) {
        require(list().any { endpoint in it.endpoints }) { "CONNECTOR_UNKNOWN_ENDPOINT" }
    }
}
