package com.hilex.app.plugin

import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.core.storage.repository.ExpertProfile
import com.hilex.extensions.plugin.PluginPackageReader
import com.hilex.extensions.skills.SkillEnablementScope
import com.hilex.extensions.skills.SkillKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.UUID

/** Equal bytes do not merge installation identities or lifecycle. */
class SharedSkillOwnershipDeviceTest {
    private val app get() = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val container get() = app.appContainer
    private val plugins get() = container.pluginService
    private val skills get() = container.skillRepository

    @Test fun equalContentHasIndependentSelectionAndDistinctPhysicalSnapshots() =
        fixture { session, name, identity ->
            val plugin = plugins.install(bundle(name, "same bytes"), identity)
            val pluginKey = plugin.skills.single()
            val independentKey = installIndependentCopy(app, pluginKey)
            assertEquals(skills.inspect(pluginKey).rawContent, skills.inspect(independentKey).rawContent)
            assertNotEquals(pluginKey, independentKey)
            assertEquals(plugin.id, pluginKey.ownerId)
            assertEquals("", independentKey.ownerId)
            plugins.catalog.select(session, plugin.id, true)
            assertFalse(skills.listSelectable(session).single { it.key == independentKey }.enabled)
            assertTrue(skills.listSelectable(session).none { it.key == pluginKey })
            assertEquals("same bytes", skills.read(pluginKey, session).body.trim())
            assertThrows(IllegalArgumentException::class.java) { skills.read(independentKey, session) }
            skills.setEnabled(independentKey, true, SkillEnablementScope.SESSION, session)
            assertNotEquals(
                skills.scriptSnapshot(pluginKey, session, null).directory,
                skills.scriptSnapshot(independentKey, session, null).directory,
            )
            plugins.catalog.select(session, plugin.id, false)
            assertThrows(IllegalArgumentException::class.java) { skills.read(pluginKey, session) }
            assertEquals("same bytes", skills.read(independentKey, session).body.trim())
        }

    @Test fun independentUninstallDoesNotTouchPluginAndReinstallStartsDisabled() =
        fixture { session, name, identity ->
            val plugin = plugins.install(bundle(name, "retained"), identity)
            val pluginKey = plugin.skills.single()
            val independentKey = installIndependentCopy(app, pluginKey)
            skills.setEnabled(independentKey, true, SkillEnablementScope.SESSION, session)
            plugins.catalog.select(session, plugin.id, true)
            skills.uninstall(independentKey)
            assertFalse(skills.hasSnapshot(independentKey))
            assertTrue(skills.hasSnapshot(pluginKey))
            assertEquals("retained", skills.read(pluginKey, session).body.trim())
            assertThrows(IllegalArgumentException::class.java) { skills.uninstall(pluginKey) }
            assertEquals(independentKey, installIndependentCopy(app, pluginKey))
            assertFalse(skills.listSelectable(session).single { it.key == independentKey }.enabled)
            assertThrows(IllegalArgumentException::class.java) { skills.read(independentKey, session) }
        }

    @Test fun pluginUpdateAndRemovalPreserveIndependentAndOtherPluginVersions() =
        fixture { session, name, identity ->
            val original = plugins.install(bundle(name, "old snapshot"), identity)
            val peer = plugins.install(bundle(name, "old snapshot"), "$identity:peer")
            val oldKey = original.skills.single()
            val peerKey = peer.skills.single()
            val independentKey = installIndependentCopy(app, oldKey)
            skills.setEnabled(independentKey, true, SkillEnablementScope.SESSION, session)
            plugins.catalog.select(session, original.id, true)
            plugins.catalog.select(session, peer.id, true)
            val accepted = skills.prepareUserActivation(oldKey, session, "")
            val updated = plugins.install(bundle(name, "new snapshot"), identity, original.revision)
            val newKey = updated.skills.single()
            assertEquals(oldKey, newKey)
            assertEquals(oldKey, accepted.key)
            assertEquals("new snapshot", skills.read(accepted.key, session).body.trim())
            assertEquals("old snapshot", skills.read(independentKey, session).body.trim())
            assertEquals("old snapshot", skills.read(peerKey, session).body.trim())
            assertEquals("new snapshot", skills.read(newKey, session).body.trim())
            plugins.remove(updated)
            assertFalse(skills.hasSnapshot(newKey))
            assertThrows(IllegalArgumentException::class.java) { skills.read(accepted.key, session) }
            assertTrue(skills.hasSnapshot(peerKey))
            assertTrue(skills.hasSnapshot(independentKey))
        }

    @Test fun expertReferencesDoNotSubstituteAnIdenticalPluginSkill() =
        fixture { session, name, identity ->
            val plugin = plugins.install(bundle(name, "expert fixture"), identity)
            val pluginKey = plugin.skills.single()
            val independentKey = installIndependentCopy(app, pluginKey)
            bindExpert(session, skillIds = listOf(expertSkillReference(independentKey)))
            assertEquals("expert fixture", skills.read(independentKey, session).body.trim())
            assertThrows(IllegalArgumentException::class.java) { skills.read(pluginKey, session) }
            skills.uninstall(independentKey)
            assertThrows(IllegalArgumentException::class.java) { skills.read(pluginKey, session) }
            bindExpert(session, pluginIds = listOf(expertPluginReference(plugin)))
            assertEquals("expert fixture", skills.read(pluginKey, session).body.trim())
            assertTrue(skills.listSelectable(session).none { it.key == pluginKey })
            container.storage.sessionExperts.clearForSession(session, System.currentTimeMillis())
            assertThrows(IllegalArgumentException::class.java) { skills.read(pluginKey, session) }
        }

    private fun bindExpert(
        session: String,
        skillIds: List<String> = emptyList(),
        pluginIds: List<String> = emptyList(),
    ) {
        container.storage.sessionExperts.setForSession(
            session,
            ExpertProfile("ownership-fixture", "Ownership fixture", "Synthetic test only", skillIds, pluginIds),
            System.currentTimeMillis(),
        )
    }

    private fun fixture(block: (String, String, String) -> Unit) {
        val id = UUID.randomUUID().toString()
        val session = "shared-skill-$id"
        val name = "shared-${id.take(8)}"
        val identity = "shared-skill-fixture:$id"
        container.storage.sessions.create(session, "Owner isolation fixture", null, null, 0)
        try {
            block(session, name, identity)
        } finally {
            container.storage.sessionExperts.clearForSession(session, System.currentTimeMillis())
            plugins.list().filter { it.identity.startsWith(identity) }.forEach(plugins::remove)
            skills.list().filter { it.key.name == name }.forEach { skills.uninstall(it.key) }
            container.storage.deleteSessionPermanently(session)
        }
    }

    private fun bundle(
        name: String,
        body: String,
    ) = PluginPackageReader().parse(
        mapOf(
            ".claude-plugin/plugin.json" to """{"name":"$name"}""".toByteArray(),
            "skills/$name/SKILL.md" to "---\nname: $name\ndescription: Ownership fixture\n---\n$body".toByteArray(),
        ),
    )
}

/** These fixtures contain a single manifest. Import the same bytes through the independent installer. */
internal fun installIndependentCopy(
    app: HelixApplication,
    key: SkillKey,
): SkillKey {
    val container = app.appContainer
    val root = Files.createTempDirectory(app.cacheDir.toPath(), "independent-skill")
    try {
        val directory = Files.createDirectory(root.resolve(key.name))
        Files.write(
            directory.resolve("SKILL.md"),
            container.skillRepository
                .inspect(key)
                .rawContent
                .toByteArray(),
        )
        val importer = container.skillImportService
        val staged = importer.stageDirectory(directory)
        return try {
            val snapshots = app.filesDir.toPath().resolve("skills/snapshots")
            container.skillRepository.registerSnapshot(importer.commit(staged, snapshots))
        } finally {
            importer.discard(staged)
        }
    } finally {
        root.toFile().deleteRecursively()
    }
}
