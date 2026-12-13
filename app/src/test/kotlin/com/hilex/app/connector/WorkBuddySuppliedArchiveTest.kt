package com.hilex.app.connector

import com.hilex.extensions.plugin.PluginPackageReader
import com.hilex.extensions.skills.SkillImportService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/** User-supplied marketplace archives; no source credentials or network execution. */
class WorkBuddySuppliedArchiveTest {
    @Test
    fun marketplaceArchivesPreserveAllSkillsAndReferences() {
        val source = connectorAcceptanceInput("HELIX_WORKBUDDY_SAMPLE_DIR")
        val expected =
            mapOf(
                "github" to setOf("github"),
                "kling-ai-plugin" to
                    setOf("kling-ai", "kling-ai-generate-image", "kling-ai-generate-video"),
            )
        val root = Files.createTempDirectory("workbuddy-sample-")
        try {
            expected.forEach { (name, names) ->
                val bundle = PluginPackageReader().readZip(Path.of(source, "$name.zip"))
                assertEquals(listOf(name), bundle.endpoints.map { it.name })
                assertEquals(names.size, bundle.skills.size)
                val importer = SkillImportService(root.resolve("staging"))
                val imported =
                    bundle.skills
                        .map { skill ->
                            val directory = root.resolve(name).resolve(skill.directory)
                            skill.files.forEach { (relative, bytes) ->
                                val target = directory.resolve(PluginPackageReader.safePath(relative))
                                Files.createDirectories(target.parent)
                                Files.write(target, bytes)
                            }
                            val staged = importer.stageDirectory(directory)
                            val snapshot = importer.commit(staged, root.resolve("snapshots"))
                            assertEquals(staged.preview.name, snapshot.name)
                            skill.files.forEach { (relative, bytes) ->
                                val saved = Files.readAllBytes(snapshot.directory.resolve(relative))
                                assertTrue(bytes.contentEquals(saved))
                            }
                            snapshot.name
                        }.toSet()
                assertEquals(names, imported)
                assertImportedUpdateSummary(bundle, names)
                println("WorkBuddy $name: ${bundle.skills.size} skills, ${bundle.endpoints.size} endpoint")
            }
        } finally {
            Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
        }
    }
}
