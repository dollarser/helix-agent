package com.hilex.extensions.plugin

import com.hilex.extensions.skills.SkillEnablementScope
import com.hilex.extensions.skills.SkillImportService
import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillRepository
import com.hilex.extensions.skills.UserSkillActivation
import com.hilex.tools.framework.ToolRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.nio.file.Files

class ImportedSkillActivationIdentityTest {
    @Test fun sameContentOwnedByAnotherPackageCannotReplaceAcceptedActivation() {
        val root = Files.createTempDirectory("owned-activation-identity")
        val source = Files.createDirectory(root.resolve("guide"))
        Files.writeString(source.resolve("SKILL.md"), "---\nname: guide\ndescription: Guide\n---\nExact body")
        val importer = SkillImportService(root.resolve("staging"))
        val snapshots = root.resolve("snapshots")
        var accepted = emptyList<UserSkillActivation>()
        var selected = "conn-first"
        val repository =
            SkillRepository(
                snapshots,
                root.resolve("state"),
                root.resolve("trash"),
                builtIns = emptyList(),
                userActivations = { _, _ -> accepted },
                pluginAvailable = { key, _ -> key.ownerId == selected },
            )

        fun publish(ownerId: String): SkillKey {
            val publicationId =
                java.util.UUID
                    .randomUUID()
                    .toString()
            val ref = importer.preparePlugin(importer.stageDirectory(source), snapshots, ownerId, publicationId)
            repository.replacePluginSkills(ownerId, publicationId, listOf(ref.name))
            return SkillKey(ref.source, ref.name, ownerId)
        }
        val firstKey = publish("conn-first")
        val secondKey = publish("conn-second")
        assertNotEquals(firstKey, secondKey)
        assertEquals(firstKey.name, secondKey.name)
        accepted = listOf(repository.prepareUserActivation(firstKey, "session", "argument"))
        val registry = PluginRegistry(ToolRegistry(), MemoryNativePluginCatalog())
        val contribution =
            registry
                .contentContributions(repository, "session", "turn")
                .filterIsInstance<PluginContentContribution.ActivatedSkill>()
                .single()
        assertEquals(firstKey, contribution.key)
        assertEquals(
            contribution,
            presentationContributions(
                emptyList(),
                repository.presentationSnapshot(
                    "session",
                    repository.presentationActivations("session", "turn"),
                    emptyList<NativeContentSnapshot>().skillPresentation(),
                ),
            ).filterIsInstance<PluginContentContribution.ActivatedSkill>().single(),
        )
        selected = "conn-second"
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            registry.contentContributions(repository, "session", "turn")
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            repository.presentationSnapshot(
                "session",
                repository.presentationActivations("session", "turn"),
                emptyList<NativeContentSnapshot>().skillPresentation(),
            )
        }
    }

    @Test fun importedBodyKeepsAcceptedOwnerAndArguments() {
        val root = Files.createTempDirectory("imported-activation-identity")
        val source = Files.createDirectory(root.resolve("guide"))
        Files.writeString(source.resolve("SKILL.md"), "---\nname: guide\ndescription: Guide\n---\nExact body")
        Files.createDirectory(source.resolve("references"))
        Files.writeString(source.resolve("references/detail.txt"), "Bound resource")
        val importer = SkillImportService(root.resolve("staging"))
        val snapshot = importer.commit(importer.stageDirectory(source), root.resolve("snapshots"))
        var accepted = emptyList<UserSkillActivation>()
        val repository =
            SkillRepository(
                root.resolve("snapshots"),
                root.resolve("state"),
                root.resolve("trash"),
                builtIns = emptyList(),
                userActivations = { _, _ -> accepted },
            )
        val key = repository.registerSnapshot(snapshot)
        repository.setEnabled(key, true, SkillEnablementScope.SESSION, "session")
        accepted = listOf(repository.prepareUserActivation(key, "session", "argument"))
        val registry = PluginRegistry(ToolRegistry(), MemoryNativePluginCatalog())
        val contribution =
            registry
                .contentContributions(repository, "session", "turn")
                .filterIsInstance<PluginContentContribution.ActivatedSkill>()
                .single()
        assertEquals(key, contribution.key)
        assertEquals("Exact body", contribution.body.trim())
        assertEquals("argument", contribution.acceptedArguments)
        val display =
            repository.presentationSnapshot(
                "session",
                repository.presentationActivations("session", "turn"),
                emptyList<NativeContentSnapshot>().skillPresentation(),
            )
        assertEquals(key, display.activated.single().key)
        assertEquals(
            contribution,
            presentationContributions(emptyList(), display)
                .filterIsInstance<PluginContentContribution.ActivatedSkill>()
                .single(),
        )
        repository.setEnabled(key, false, SkillEnablementScope.SESSION, "session")
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            repository.presentationSnapshot(
                "session",
                repository.presentationActivations("session", "turn"),
                emptyList<NativeContentSnapshot>().skillPresentation(),
            )
        }
    }
}
