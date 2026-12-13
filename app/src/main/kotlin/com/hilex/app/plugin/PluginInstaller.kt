package com.hilex.app.plugin

import com.hilex.extensions.plugin.PluginPackage
import com.hilex.extensions.plugin.PluginPackageReader
import com.hilex.extensions.skills.SkillImportService
import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillRepository
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/** Preparation has no published references. Room publishes the complete manifest once. */
internal class PluginInstaller(
    private val cache: Path,
    private val snapshots: Path,
    private val importer: SkillImportService,
    private val skills: SkillRepository,
    private val catalog: PluginCatalog,
    private val boundary: (String) -> Unit,
    private val cleanupFailed: () -> Unit,
) {
    fun install(
        bundle: PluginPackage,
        identity: String,
        expectedRevision: Long?,
        cancelled: () -> Boolean,
        sessionScoped: Boolean,
    ): InstalledPlugin {
        val installed = catalog.list()
        val previous = installed.singleOrNull { it.identity == identity }
        require(previous?.native == null) { "PLUGIN_BUNDLED_UPDATED_WITH_APK" }
        if (previous?.hash == bundle.contentHash) return previous
        require(previous?.revision == expectedRevision) { "CONNECTOR_VERSION_CHANGED" }
        require(bundle.source == "AGENT_PLUGINS_V1" || bundle.endpoints.isNotEmpty() || bundle.skills.isNotEmpty()) {
            "CONNECTOR_NO_PORTABLE_COMPONENT"
        }
        require(identity.isNotBlank() && identity.length <= 512)
        val id = previous?.id ?: "conn-" + UUID.randomUUID()
        require(
            namespaceOwners(bundle.name, bundle.endpoints, installed).all { it.id == id },
        ) { MCP_NAMESPACE_CONFLICT }
        val staging = Files.createTempDirectory(cache, "connector-skills-")
        try {
            val publication = UUID.randomUUID().toString()
            val keys = prepareSkills(bundle, staging, id, publication, cancelled)
            val endpoints =
                PluginEndpointBindings
                    .reconcile(previous?.endpoints.orEmpty(), bundle.endpoints) {
                        "ce-" + UUID.randomUUID()
                    }
            val record =
                InstalledPlugin(
                    id,
                    bundle.name,
                    bundle.source,
                    bundle.contentHash,
                    endpoints,
                    keys,
                    bundle.diagnostics,
                    identity,
                    (previous?.revision ?: 0) + 1,
                    sessionScoped,
                    bundle.versionLabel,
                    bundle.releaseNotes,
                    enabled = previous?.enabled ?: true,
                    skillPublication = publication.takeIf { keys.isNotEmpty() },
                )
            boundary("before-commit")
            check(!cancelled()) { "IMPORT_CANCELLED" }
            catalog.publish(record, expectedRevision)
            skills.projectPackage(record)
            boundary("after-commit")
            return record
        } finally {
            runCatching {
                Files.walk(staging).use { paths ->
                    paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                }
            }.onFailure { cleanupFailed() }
        }
    }

    private fun prepareSkills(
        bundle: PluginPackage,
        staging: Path,
        ownerId: String,
        publication: String,
        cancelled: () -> Boolean,
    ): List<SkillKey> {
        val scopedImporter = importer.withStagingRoot(staging.resolve("imports"))
        return bundle.skills.mapIndexed { index, skill ->
            check(!cancelled()) { "IMPORT_CANCELLED" }
            val directory = staging.resolve(index.toString()).resolve(skill.directory)
            skill.files.forEach { (name, bytes) ->
                val target = directory.resolve(PluginPackageReader.safePath(name))
                Files.createDirectories(target.parent)
                Files.write(target, bytes)
            }
            val staged = scopedImporter.stageDirectory(directory)
            try {
                boundary("preparing")
                val ref = scopedImporter.preparePlugin(staged, snapshots, ownerId, publication)
                SkillKey(ref.source, ref.name, ref.ownerId)
            } finally {
                runCatching { scopedImporter.discard(staged) }.onFailure { cleanupFailed() }
            }
        }
    }
}
