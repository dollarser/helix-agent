package com.hilex.app.plugin

import com.hilex.extensions.skills.SkillRepository
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Never resolve an active Skill by searching old package directories. Room selects the only valid publication. */
internal fun SkillRepository.projectPackage(record: InstalledPlugin) {
    replacePluginSkills(record.id, "", emptyList())
    if (record.skills.isNotEmpty()) {
        replacePluginSkills(record.id, requireNotNull(record.skillPublication), record.skills.map { it.name })
    }
}

@Suppress("TooGenericExceptionCaught") // Only this package is unavailable if its committed bytes are damaged.
internal fun SkillRepository.restoreSkillPackages(catalog: PluginCatalog) {
    synchronized(catalog.mutationLock) {
        catalog.list().filter { it.native == null && it.skills.isNotEmpty() }.forEach { record ->
            try {
                projectPackage(record)
            } catch (_: Exception) {
                android.util.Log.w("HelixSkills", "Installed plugin Skill files unavailable")
            }
        }
    }
}

internal fun cleanPluginPackages(
    snapshots: Path,
    installed: List<InstalledPlugin>,
) {
    val root = snapshots.resolve(".packages")
    if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return
    val active = installed.associate { it.id to it.skillPublication }
    Files.list(root).use { owners ->
        owners.filter { Files.isDirectory(it, NOFOLLOW_LINKS) }.forEach { owner ->
            cleanOwnerPackages(owner, active[owner.fileName.toString()])
        }
    }
}

private fun cleanOwnerPackages(
    owner: Path,
    current: String?,
) {
    Files.list(owner).use { packages ->
        packages.filter { it.fileName.toString() != current }.forEach { directory ->
            Files.walk(directory).use { files -> files.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }
    if (current == null) Files.delete(owner)
}
