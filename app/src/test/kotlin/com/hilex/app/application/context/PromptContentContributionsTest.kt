package com.hilex.app.application.context

import com.hilex.app.mcp.ToolSourceCatalogEntry
import com.hilex.app.mcp.ToolSourceCatalogSnapshot
import com.hilex.core.agent.PromptContentRetention
import com.hilex.core.agent.PromptRegistry
import com.hilex.core.agent.TrustLevel
import com.hilex.extensions.plugin.NativePluginState
import com.hilex.extensions.plugin.PluginContentContribution
import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptContentContributionsTest {
    private val owner = NativePluginState("plugin-a", "runtime-a", "1", "a".repeat(64), true, 7)
    private val key = SkillKey(SkillSource.BUILT_IN, "fixture")

    @Test
    fun activationKeepsBodyAndAcceptedArgumentsAtomicAndUntrusted() {
        val contribution = PluginContentContribution.ActivatedSkill(key, "BODY-PRIVATE", "ARG-PRIVATE", listOf(owner))
        val section = resolve(listOf(contribution), emptySet()).single()
        assertEquals(PromptContentRetention.REQUIRED, section.retention)
        assertEquals(TrustLevel.UNTRUSTED, section.trust)
        assertTrue(section.content.contains("BODY-PRIVATE"))
        assertTrue(section.content.contains("ARG-PRIVATE"))
        assertEquals(
            "runtime-a",
            section.identity!!
                .owners
                .single()
                .runtimeId,
        )
        assertEquals(
            7L,
            section.identity!!
                .owners
                .single()
                .revision,
        )
        assertNull(section.readReference)
    }

    @Test
    fun directoryReadReferenceRequiresActualCallableToolAndExactVersion() {
        val contribution = PluginContentContribution.SkillCatalog(key, "description", owner)
        val absent = resolve(listOf(contribution), emptySet()).single()
        assertNull(absent.readReference)
        val admitted = resolve(listOf(contribution), setOf("skills_read")).single()
        assertEquals(PromptContentRetention.OPTIONAL, admitted.retention)
        assertEquals("skills_read", admitted.readReference!!.tool)
        assertEquals("""{"skill":"fixture"}""", admitted.readReference!!.argumentsJson)
        assertEquals(absent.contentHash, admitted.contentHash)
    }

    @Test
    fun toolDirectoryDoesNotAdvertiseAnUnavailableSearchTool() {
        val catalog = ToolSourceCatalogSnapshot(listOf(ToolSourceCatalogEntry("mcp:fixture", listOf("files"), "r1")), 2)

        fun content(tools: Set<String>): String =
            PromptRegistry()
                .also { registry ->
                    PromptContentContributions.sections(emptyList(), catalog, null, tools).forEach(registry::register)
                }.assemble()
        assertFalse(content(emptySet()).contains("tools_search"))
        assertTrue(content(setOf("tools_search")).contains("Use tools_search for callable schemas"))
        assertTrue(content(emptySet()).contains("omitted 2 rows"))
    }

    @Test fun identicalCatalogsKeepAllOwnersWithoutRepeatingMetadata() {
        val second = owner.copy(pluginId = "plugin-b", runtimeId = "runtime-b", revision = 8)
        val items =
            listOf(
                PluginContentContribution.SkillCatalog(key, "shared description"),
                PluginContentContribution.SkillCatalog(key, "shared description", owner),
                PluginContentContribution.SkillCatalog(key, "shared description", second),
            )
        val section = resolve(items, setOf("skills_read")).single()
        assertEquals(listOf("plugin-a", "plugin-b"), section.identity!!.owners.map { it.id })
        assertEquals(listOf(7L, 8L), section.identity!!.owners.map { it.revision })
        assertEquals("unversioned", section.identity!!.revision)
        assertEquals("""{"skill":"fixture"}""", section.readReference!!.argumentsJson)
        assertEquals(TrustLevel.UNTRUSTED, section.trust)
        assertEquals(PromptContentRetention.OPTIONAL, section.retention)
        assertEquals(2, resolve(items + items.first().copy(description = "different facts"), emptySet()).size)
        assertEquals(
            2,
            resolve(items + items.first().copy(key = key.copy(ownerId = "another")), emptySet()).size,
        )
        val revoked = resolve(listOf(items.first(), items.last()), emptySet()).single()
        assertEquals(listOf("plugin-b"), revoked.identity!!.owners.map { it.id })
        assertNull(revoked.readReference)
    }

    @Test fun conflictingOwnersAdvertiseTheirCallableNames() {
        val first = SkillKey(SkillSource.USER_IMPORTED, "guide", "conn-first")
        val second = first.copy(ownerId = "conn-second")
        val sections =
            resolve(
                listOf(
                    PluginContentContribution.SkillCatalog(first, "Same instructions"),
                    PluginContentContribution.SkillCatalog(second, "Other instructions"),
                ),
                setOf("skills_read"),
            )
        assertEquals(2, sections.size)
        for (copy in listOf(first, second)) {
            val selector = "USER_IMPORTED:${copy.ownerId}:guide"
            val section = sections.single { it.readReference!!.argumentsJson == """{"skill":"$selector"}""" }
            assertTrue(section.content.contains("\"name\":\"$selector\""))
        }
    }

    @Test fun onlyAcceptedActivationOverridesIndependentImportNotPluginSelection() {
        val imported = key.copy(source = SkillSource.USER_IMPORTED)
        val plugin = key.copy(ownerId = "native-plugin")
        val items =
            listOf(
                PluginContentContribution.SkillCatalog(imported, "Independent"),
                PluginContentContribution.SkillCatalog(plugin, "Plugin", owner),
            )
        val tools = setOf("skills_read")
        assertEquals(2, resolve(items, tools).size)
        val active = PluginContentContribution.ActivatedSkill(plugin, "Accepted body", "", listOf(owner))
        val sections = resolve(items + active, tools)
        assertEquals(3, sections.size)
        val independent = sections.single { it.content.contains("Independent") }
        assertEquals("""{"skill":"USER_IMPORTED::fixture"}""", independent.readReference!!.argumentsJson)
        assertTrue(sections.any { it.content.contains("Accepted body") })
        assertTrue((sections - independent).all { it.readReference!!.argumentsJson == """{"skill":"fixture"}""" })
    }

    @Test fun discoveryGuidanceIsNotRepeatedForEveryToolSource() {
        for (omitted in listOf(0, 2)) {
            val catalog =
                ToolSourceCatalogSnapshot(
                    (0..7).map { ToolSourceCatalogEntry("source-$it", listOf("category-$it"), "revision-$it") },
                    omitted,
                )
            val sections = PromptContentContributions.sections(emptyList(), catalog, null, setOf("tools_search"))
            val content = PromptRegistry().also { registry -> sections.forEach(registry::register) }.assemble()
            assertEquals(1, Regex("Use tools_search for callable schemas").findAll(content).count())
            catalog.entries.forEach { entry -> assertTrue(content.contains(entry.source)) }
            assertTrue(sections.all { it.trust == TrustLevel.UNTRUSTED })
        }
    }

    @Test fun modelPromptContainsBothPluginNamesWithoutChangingSelectionOrTrust() {
        val names = listOf("mobile-use", "browser", "documents", "chat-reply")
        val snapshots =
            names.map { id ->
                com.hilex.app.plugin.PluginReadinessSnapshot(
                    "bundled-plugin:$id",
                    1,
                    false,
                    true,
                    emptyList(),
                    emptyList(),
                    com.hilex.app.plugin
                        .PluginName(id, id),
                )
            }
        val readiness =
            com.hilex.app.plugin
                .pluginReadinessContext(snapshots, snapshots.size, true)
        val sections = PromptContentContributions.sections(emptyList(), null, readiness, emptySet())
        val content = PromptRegistry().also { registry -> sections.forEach(registry::register) }.assemble()
        for (snapshot in snapshots) {
            assertTrue(content.contains(snapshot.pluginId))
            snapshot.name.aliases.forEach { assertTrue(content.contains(it)) }
        }
        assertTrue(content.contains("\"selected\":false"))
        assertTrue(content.contains("do not select, enable or authorize"))
        assertTrue(sections.all { it.trust == TrustLevel.UNTRUSTED })
    }

    private fun resolve(
        contributions: List<PluginContentContribution>,
        tools: Set<String>,
    ) = PromptRegistry()
        .also { registry ->
            PromptContentContributions.sections(contributions, null, null, tools).forEach(registry::register)
        }.resolve()
}
