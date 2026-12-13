package com.hilex.extensions.plugin

import com.hilex.extensions.skills.SkillDocument
import com.hilex.tools.framework.RegisteredToolBinding
import com.hilex.tools.framework.ToolBinding
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.bindingOwner
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest

/** Host-native component of an Agent Plugin. It contributes capabilities, never another AgentLoop. */
interface HelixPlugin {
    val manifest: PluginManifest
    val skills: List<SkillDocument> get() = emptyList()

    /** Host-authored operational rules only; optional workflow bodies load through the Skill repository. */
    val requiredInstructions: String get() = ""

    val preferredTools: Set<String> get() = emptySet()
    val dataOrigin: com.hilex.core.policy.DataOrigin get() = com.hilex.core.policy.DataOrigin.WORKSPACE

    fun configurationError(): String? = null

    fun configurationSaved(): Boolean = true

    fun runtimeTarget(): String? = null

    /** Only real native resources register here; content-only contributions return null. */
    fun openRegistration(): AutoCloseable? = null

    fun registrationError(): String? = null

    fun scopeFor(
        descriptor: com.hilex.tools.framework.ToolDescriptor,
        sessionId: String,
    ): com.hilex.core.policy.UserScope? = null

    fun imageScope(sessionId: String): com.hilex.core.policy.UserScope? = null

    fun tools(): List<com.hilex.tools.framework.ToolBinding>
}

/** Optional, model-readable content. The implementation must recheck its session scope on every lookup. */
interface PluginSessionReferences : HelixPlugin {
    fun sessionReferences(sessionId: String): List<SkillDocument>
}

data class PluginContents(
    val tools: List<Pair<String, String>>,
    val skills: List<SkillDocument>,
    val requiredInstructions: String,
)

/** Trusted native factories only. Installation, enabled state and revision belong to the host catalog. */
@Suppress("TooManyFunctions", "TooGenericExceptionCaught") // Publication errors propagate; cleanup cannot mask them.
class PluginRegistry(
    private val toolRegistry: ToolRegistry,
    private val catalog: NativePluginCatalog,
) {
    val performance = PluginPerformanceDiagnostics()
    private val factories = LinkedHashMap<String, HelixPlugin>()
    private val registrations = LinkedHashMap<String, AutoCloseable>()

    /** Capture anew for each display request; ready()/execution entry points remain live and uncached. */
    fun nativeContentSnapshot(
        sessionId: String,
        references: List<SkillDocument> = sessionReferences(sessionId),
    ): List<NativeContentSnapshot> =
        synchronized(catalog.mutationLock) {
            factories.mapNotNull { (id, plugin) ->
                val owner = catalog.find(id) ?: return@mapNotNull null
                val available = ready(id)
                val selected = catalog.selectionId(sessionId, id) != null
                val extra = references.filter { available && selected && it.catalogEntry.ownerId == id }
                NativeContentSnapshot(
                    owner,
                    available,
                    selected,
                    selectionError(id),
                    plugin.requiredInstructions,
                    plugin.scopedSkills() + extra,
                )
            }
        }

    /** Mutable reference data is scoped to a selected runtime and excluded from its registration fingerprint. */
    fun sessionReferences(sessionId: String): List<SkillDocument> {
        val selected =
            synchronized(catalog.mutationLock) {
                factories.values.filterIsInstance<PluginSessionReferences>().mapNotNull { provider ->
                    val id = provider.manifest.name
                    catalog.selectionId(sessionId, id)?.takeIf { ready(id) }?.let { provider to it }
                }
            }
        return selected.flatMap { (plugin, selection) ->
            val docs = plugin.sessionReferences(sessionId)
            val id = plugin.manifest.name
            synchronized(catalog.mutationLock) {
                if (docs.isNotEmpty() && selection == catalog.selectionId(sessionId, id) && ready(id)) {
                    plugin.scopedSkills(docs)
                } else {
                    emptyList()
                }
            }
        }
    }

    private data class ExposureProjection(
        val state: NativePluginState,
        val published: List<RegisteredToolBinding>,
        val descriptors: Set<ToolDescriptor>,
    )

    /** Reuse contract validation within one pass. Selection, registration and publication remain live. */
    fun modelAvailability(sessionId: String): (ToolDescriptor) -> Boolean {
        val owners = mutableMapOf<String, ExposureProjection>()
        return { descriptor ->
            val origin = descriptor.origin as? ToolOrigin.PluginOrigin
            origin == null ||
                synchronized(catalog.mutationLock) {
                    val id = origin.pluginId
                    val factory = factories[id]
                    val state = catalog.find(id)
                    catalog.selectionId(sessionId, id) != null && state?.enabled == true &&
                        factory != null && factory.registrationError() == null &&
                        descriptor in exposureProjection(owners, state, factory).descriptors
                }
        }
    }

    private fun exposureProjection(
        owners: MutableMap<String, ExposureProjection>,
        state: NativePluginState,
        factory: HelixPlugin,
    ): ExposureProjection {
        val published = publishedTools(state)
        val prior = owners[state.pluginId]
        if (prior?.state == state && prior.published === published) return prior
        val descriptors =
            if (projectionMatches(state, factory, published)) published.map { it.descriptor }.toSet() else emptySet()
        return ExposureProjection(state, published, descriptors).also { owners[state.pluginId] = it }
    }

    internal fun selectedRuntimes(sessionId: String): List<HelixPlugin> =
        synchronized(catalog.mutationLock) {
            factories
                .filter { (id, _) ->
                    catalog.selectionId(sessionId, id) != null && ready(id)
                }.values
                .toList()
        }

    /** Freeze owner identity together with selected runtime eligibility. */
    internal fun selectedContentOwners(sessionId: String): List<Pair<NativePluginState, HelixPlugin>> =
        synchronized(catalog.mutationLock) {
            selectedRuntimes(sessionId).map { plugin ->
                requireNotNull(catalog.find(plugin.manifest.name)) to plugin
            }
        }

    internal fun runtime(descriptor: com.hilex.tools.framework.ToolDescriptor): HelixPlugin? =
        synchronized(catalog.mutationLock) {
            val origin = descriptor.origin as? ToolOrigin.PluginOrigin ?: return@synchronized null
            factories[origin.pluginId]?.takeIf {
                hasPublishedTools(origin.pluginId) && it.tools().any { binding -> binding.descriptor == descriptor }
            }
        }

    fun presentApproval(
        descriptor: com.hilex.tools.framework.ToolDescriptor,
        task: PluginTaskIdentity,
    ) {
        val presentation =
            synchronized(catalog.mutationLock) {
                val origin = descriptor.origin as? ToolOrigin.PluginOrigin
                if (origin == null || catalog.selectionId(task.conversationId, origin.pluginId) == null) {
                    null
                } else {
                    runtime(descriptor) as? PluginApprovalPresentation
                }
            }
        presentation?.showApproval(task)
    }

    fun validateSelection(pluginId: String) {
        selectionError(pluginId)?.let { error(it) }
    }

    /** Read-only preflight shared by selection UI and the authoritative write path. */
    fun selectionError(pluginId: String): String? {
        val plugin = synchronized(catalog.mutationLock) { factories[pluginId] }
        return plugin?.configurationError()
            ?: if (plugin == null) {
                "PLUGIN_HOST_COMPONENT_UNAVAILABLE"
            } else {
                plugin.registrationError().takeIf { catalog.find(pluginId)?.enabled == true }
            }
    }

    fun contents(pluginId: String): PluginContents =
        synchronized(catalog.mutationLock) {
            val plugin = factories[pluginId]
            PluginContents(
                plugin?.tools().orEmpty().map { it.descriptor.name.value to it.descriptor.description },
                plugin?.scopedSkills().orEmpty(),
                plugin?.requiredInstructions.orEmpty(),
            )
        }

    /** Nonblocking presentation hint only; execution still resolves the authoritative binding. */
    fun hasPublishedTools(pluginId: String): Boolean =
        toolRegistry.ownerBindings(bindingOwner("plugin", pluginId)).isNotEmpty()

    /** Immutable content facts; management sees installed content, execution sees selected owners. */
    fun skillDocuments(sessionId: String?): List<SkillDocument> =
        synchronized(catalog.mutationLock) {
            factories
                .flatMap { (id, plugin) ->
                    plugin.scopedSkills().filter {
                        sessionId == null || (ready(id) && catalog.selectionId(sessionId, id) != null)
                    }
                }
        }

    fun skillAvailable(
        key: com.hilex.extensions.skills.SkillKey,
        sessionId: String?,
    ): Boolean =
        synchronized(catalog.mutationLock) {
            if (key.source != com.hilex.extensions.skills.SkillSource.BUILT_IN || key.ownerId.isEmpty()) {
                true
            } else {
                val owner = factories[key.ownerId]
                owner != null && owner.scopedSkills().any { matches(it, key) } && ready(key.ownerId) &&
                    (sessionId == null || catalog.selectionId(sessionId, key.ownerId) != null)
            }
        }

    fun ownsSkill(key: com.hilex.extensions.skills.SkillKey): Boolean =
        synchronized(catalog.mutationLock) {
            factories[key.ownerId]?.scopedSkills()?.any { matches(it, key) } == true
        }

    private fun matches(
        document: SkillDocument,
        key: com.hilex.extensions.skills.SkillKey,
    ): Boolean =
        document.catalogEntry.let { entry ->
            entry.source == key.source && entry.name == key.name &&
                entry.ownerId == key.ownerId
        }

    fun register(plugin: HelixPlugin): PluginManifest =
        performance.measure(plugin.manifest.name, PluginMeasurement.REGISTRATION) {
            synchronized(catalog.mutationLock) {
                val manifest = plugin.manifest
                require(manifest.name !in factories) { "duplicate plugin id: ${manifest.name}" }
                publish(plugin, catalog.find(manifest.name)?.enabled ?: true)
                if (catalog.find(manifest.name)?.enabled == true) openRegistration(plugin)
                factories[manifest.name] = plugin
                manifest
            }
        }

    fun setEnabled(
        pluginId: String,
        enabled: Boolean,
    ): NativePluginState =
        synchronized(catalog.mutationLock) {
            val current = requireNotNull(catalog.find(pluginId)) { "PLUGIN_NOT_INSTALLED" }
            val plugin = requireNotNull(factories[pluginId]) { "PLUGIN_HOST_COMPONENT_UNAVAILABLE" }
            if (current.enabled == enabled) {
                if (enabled) plugin.registrationError()?.let { error(it) }
                current
            } else if (enabled) {
                openRegistration(plugin)
                try {
                    publish(plugin, true)
                } catch (error: Throwable) {
                    closeRegistration(pluginId, error)
                    throw error
                }
            } else {
                val state = publish(plugin, false) // Withdraw new admission before retiring resources.
                registrations.remove(pluginId)?.close()
                state
            }
        }

    fun ready(pluginId: String): Boolean =
        performance.measure(pluginId, PluginMeasurement.READINESS) {
            synchronized(catalog.mutationLock) {
                val current = catalog.find(pluginId)
                val factory = factories[pluginId]
                current?.enabled == true && factory != null && factory.registrationError() == null &&
                    projectionMatches(current, factory)
            }
        }

    fun configurationSaved(pluginId: String): Boolean = factories[pluginId]?.configurationSaved() == true

    fun runtimeTarget(pluginId: String): String? = factories[pluginId]?.runtimeTarget()

    private fun publishedTools(state: NativePluginState): List<RegisteredToolBinding> {
        val owner = bindingOwner("plugin", state.pluginId)
        return toolRegistry.ownerBindings(owner)
    }

    private fun projectionMatches(
        state: NativePluginState,
        factory: HelixPlugin,
        published: List<RegisteredToolBinding> = publishedTools(state),
    ): Boolean {
        val bindings = factory.tools()
        val expected = if (state.enabled) bindings.map { it.descriptor }.toSet() else emptySet()
        return factory.manifest.version == state.version && factory.manifest.helixRuntimeId == state.runtimeId &&
            published.map { it.descriptor }.toSet() == expected &&
            state.fingerprint == contentFingerprint(factory, bindings) &&
            published.all { it.binding.implementationRevision == "${state.revision}:${state.fingerprint}" }
    }

    /** Rebuilds the projection without changing durable enablement or granting permissions. */
    fun repair(pluginId: String): NativePluginState =
        synchronized(catalog.mutationLock) {
            val current = requireNotNull(catalog.find(pluginId)) { "PLUGIN_NOT_INSTALLED" }
            val factory = requireNotNull(factories[pluginId]) { "PLUGIN_HOST_COMPONENT_UNAVAILABLE" }
            val registrationFailed = current.enabled && factory.registrationError() != null
            val projectionHealthy = projectionMatches(current, factory)
            if (!registrationFailed && projectionHealthy) return@synchronized current
            if (current.enabled && (pluginId !in registrations || registrationFailed)) {
                registrations.remove(pluginId)?.close()
                openRegistration(factory)
            }
            publish(factory, current.enabled, repairRevision = true)
        }

    private fun openRegistration(plugin: HelixPlugin) {
        try {
            plugin.openRegistration()?.let { registrations[plugin.manifest.name] = it }
        } catch (error: Throwable) {
            // The durable installation remains authoritative, but this projection is unavailable.
            toolRegistry.replaceOwner(bindingOwner("plugin", plugin.manifest.name), emptyList())
            throw error
        }
    }

    private fun closeRegistration(
        pluginId: String,
        cause: Throwable,
    ) {
        try {
            registrations.remove(pluginId)?.close()
        } catch (cleanup: Throwable) {
            cause.addSuppressed(cleanup)
        }
    }

    private fun publish(
        plugin: HelixPlugin,
        enabled: Boolean,
        repairRevision: Boolean = false,
    ): NativePluginState {
        val manifest = plugin.manifest
        val runtimeId =
            requireNotNull(manifest.helixRuntimeId) {
                "native plugin ${manifest.name} must declare " +
                    "extensions.${PluginManifest.HELIX_EXTENSION_NAMESPACE}.runtime"
            }
        require(PortablePluginManifest.validName(manifest.name) && PortablePluginManifest.validName(runtimeId))
        require(manifest.version.isNotBlank()) { "NATIVE_PLUGIN_VERSION_REQUIRED" }
        val expectedOrigin = ToolOrigin.PluginOrigin(manifest.name, manifest.version, runtimeId)
        val bindings = plugin.tools()
        require(bindings.map { it.descriptor.name to it.descriptor.version }.distinct().size == bindings.size) {
            "plugin ${manifest.name} contributes duplicate tool contracts"
        }
        require(bindings.all { it.descriptor.origin == expectedOrigin }) { "plugin provenance mismatch" }
        val fingerprint = contentFingerprint(plugin, bindings)
        val previous = catalog.find(manifest.name)
        if (previous == null) {
            require(
                toolRegistry.snapshot().none { bindingOwner(it.descriptor.origin) == bindingOwner(expectedOrigin) },
            ) {
                "PLUGIN_UNOWNED_NATIVE_COLLISION"
            }
        }
        val unchanged =
            previous != null && previous.runtimeId == runtimeId &&
                previous.version == manifest.version && previous.fingerprint == fingerprint &&
                previous.enabled == enabled && !repairRevision
        val revision = if (unchanged) requireNotNull(previous).revision else (previous?.revision ?: 0) + 1
        val state = NativePluginState(manifest.name, runtimeId, manifest.version, fingerprint, enabled, revision)
        val published =
            if (enabled) {
                bindings.map { ToolBinding(it.descriptor, it.executor, "${state.revision}:$fingerprint") }
            } else {
                emptyList()
            }
        toolRegistry.replaceOwner(bindingOwner(expectedOrigin), published) {
            // Healthy startup and repair preserve durable CAS identity. A missing/stale
            // process projection is still rebuilt below, with a fresh ToolBinding incarnation.
            if (!unchanged) catalog.publish(state, previous?.revision)
        }
        return state
    }

    private fun contentFingerprint(
        plugin: HelixPlugin,
        bindings: List<ToolBinding>,
    ): String =
        performance.measure(plugin.manifest.name, PluginMeasurement.FINGERPRINT) {
            MessageDigest
                .getInstance("SHA-256")
                .digest(
                    (
                        listOf(
                            plugin.manifest.name,
                            plugin.manifest.version,
                            plugin.manifest.helixRuntimeId,
                            plugin.requiredInstructions,
                        ) +
                            bindings.map { it.descriptor.contractHash.hex }.sorted() +
                            plugin
                                .scopedSkills()
                                .sortedBy {
                                    it.catalogEntry.name
                                }.map { document ->
                                    JsonArray(
                                        (
                                            listOf(document.catalogEntry.toString(), document.rawContent) +
                                                document.resources.toSortedMap().flatMap { listOf(it.key, it.value) }
                                        ).map(::JsonPrimitive),
                                    ).toString()
                                }
                    ).joinToString("\n")
                        .toByteArray(Charsets.UTF_8),
                ).joinToString("") { "%02x".format(it) }
        }

    fun all(): List<PluginManifest> =
        synchronized(catalog.mutationLock) {
            factories.filterKeys { catalog.find(it) != null }.values.map { it.manifest }
        }

    fun find(pluginId: String): PluginManifest? =
        synchronized(catalog.mutationLock) {
            factories[pluginId]?.manifest?.takeIf { catalog.find(pluginId) != null }
        }
}

/** Owner identity is supplied by the trusted host, never by shared raw document metadata. */
internal fun HelixPlugin.scopedSkills(documents: List<SkillDocument> = skills): List<SkillDocument> {
    require(PortablePluginManifest.validName(manifest.name)) { "PLUGIN_NAME_INVALID" }
    return documents.map { document ->
        require(document.catalogEntry.source == com.hilex.extensions.skills.SkillSource.BUILT_IN) {
            "PLUGIN_NATIVE_SKILL_SOURCE_INVALID"
        }
        document.copy(catalogEntry = document.catalogEntry.copy(ownerId = manifest.name))
    }
}
