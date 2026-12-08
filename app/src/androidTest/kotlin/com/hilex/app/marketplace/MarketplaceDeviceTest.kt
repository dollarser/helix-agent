package com.hilex.app.marketplace

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.HelixApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarketplaceDeviceTest {
    private val app get() = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val container get() = app.appContainer
    private val service get() = requireNotNull(container.marketplaceService) { "MarketplaceService should be wired" }

    @Test
    fun disabledSkillPackageRemainsInstalledAndCanBeEnabledWithoutReinstall() {
        val item = service.items().first { it.id == "code-review" }
        val installed = service.install(item)
        try {
            val key = installed.skills.single()
            assertFalse(container.skillRepository.listSelectable().any { it.key == key })
            service.disable(item)
            assertThrows(IllegalArgumentException::class.java) { container.skillRepository.read(key) }
            assertEquals(MarketplaceItemStatus.INSTALLED_INACTIVE, service.status(item))
            assertEquals(installed.id, service.findInstalled(item)?.id)
            service.enableSkill(item)
            assertTrue(
                container.skillRepository
                    .read(key)
                    .body
                    .isNotBlank(),
            )
            assertEquals(MarketplaceItemStatus.ACTIVE, service.status(item))
            assertEquals(installed.id, service.findInstalled(item)?.id)
        } finally {
            service.uninstall(item)
        }
    }

    @Test
    fun enablingSessionScopedPackageDoesNotSelectItForAnyConversation() {
        val token =
            java.util.UUID
                .randomUUID()
                .toString()
                .replace("-", "")
                .take(12)
        val item = service.items().first { it.id == "code-review" }.copy(id = "market-scope-$token")
        val name = "market-scope-$token"
        val bundle =
            com.hilex.extensions.plugin.PluginPackageReader().parse(
                mapOf(
                    ".codex-plugin/plugin.json" to """{"name":"$name"}""".toByteArray(),
                    "skills/$name/SKILL.md" to "---\nname: $name\ndescription: Fixture\n---\nGuide".toByteArray(),
                ),
            )
        val installed = container.pluginService.install(bundle, item.installIdentity())
        val session = "market-scope-session-$token"
        container.storage.sessions.create(session, "Marketplace scope fixture", null, null, 0)
        try {
            val key = installed.skills.single()
            val before = container.pluginService.catalog.selected(session)
            service.disable(item)
            service.enableSkill(item)
            assertEquals(before, container.pluginService.catalog.selected(session))
            assertFalse(container.pluginService.catalog.defaultSelected(installed.id))
            assertThrows(IllegalArgumentException::class.java) { container.skillRepository.read(key, session) }
            container.pluginService.selectFromUser(session, installed.id, true)
            assertEquals(
                "Guide",
                container.skillRepository
                    .read(key, session)
                    .body
                    .trim(),
            )
            service.disable(item)
            assertThrows(IllegalArgumentException::class.java) { container.skillRepository.read(key, session) }
        } finally {
            service.uninstall(item)
            container.storage.deleteSessionPermanently(session)
        }
    }

    @Test
    fun marketplaceItemsAreInstallableAndDetectStatus() {
        val items = service.items()
        assertTrue("Marketplace should provide items", items.isNotEmpty())

        val cloudflare = items.first { it.id == "cloudflare-docs" }
        assertEquals(MarketplaceItemStatus.NOT_INSTALLED, service.status(cloudflare))

        val installed = service.install(cloudflare)
        assertNotNull("Installation should return an InstalledPlugin", installed)

        try {
            assertEquals(MarketplaceItemStatus.INSTALLED_INACTIVE, service.status(cloudflare))

            // Idempotent re-install
            val reinstalled = service.install(cloudflare)
            assertNotNull(reinstalled)
            assertEquals(installed?.id, reinstalled?.id)

            // Skill item install
            val codeReview = items.first { it.id == "code-review" }
            val skillInstalled = service.install(codeReview)
            assertNotNull(skillInstalled)
            try {
                assertEquals(MarketplaceItemStatus.ACTIVE, service.status(codeReview))
            } finally {
                skillInstalled?.let { container.pluginService.remove(it) }
            }
            assertEquals(MarketplaceItemStatus.NOT_INSTALLED, service.status(codeReview))
        } finally {
            installed?.let { container.pluginService.remove(it) }
        }

        assertEquals(MarketplaceItemStatus.NOT_INSTALLED, service.status(cloudflare))
    }

    @Test
    fun catalogInstallRejectsNamespaceOwnedByDisabledLocalPlugin() {
        val name = "namespace-${java.util.UUID.randomUUID()}"
        val item = service.items().first { it.id == "cloudflare-docs" }.copy(id = name, targetConnectorName = name)
        val local = container.pluginService
        val owner = local.install(local.previewJson(item.payload).copy(name = name), "fixture:$name")
        try {
            local.setEnabled(owner.id, false)
            val failure = assertThrows(IllegalArgumentException::class.java) { service.install(item) }
            assertEquals("PLUGIN_MCP_NAMESPACE_CONFLICT", failure.message)
            assertEquals(MarketplaceItemStatus.NOT_INSTALLED, service.status(item))
            assertEquals(listOf(owner.id), local.list().filter { it.name == name }.map { it.id })
        } finally {
            service.uninstall(item)
            local.list().singleOrNull { it.id == owner.id }?.let(local::remove)
        }
    }

    @Test
    fun allRemoteCatalogItemsKeepTheirIdentityThroughInstallAndRemoval() {
        val token =
            java.util.UUID
                .randomUUID()
                .toString()
                .replace("-", "")
                .take(12)
        MarketplaceCatalog.items().filter { it.type != MarketplaceItemType.SKILL }.forEach { catalogItem ->
            // Exercise every shipped payload under owned identities; never reuse or remove an existing install.
            val item =
                catalogItem.copy(
                    id = "fixture-$token-${catalogItem.id}",
                    targetConnectorName = "fixture-$token-${catalogItem.targetConnectorName ?: catalogItem.id}",
                )
            val original = service.findInstalled(catalogItem)
            assertEquals(MarketplaceItemStatus.NOT_INSTALLED, service.status(item))
            val installed = service.install(item)
            try {
                assertEquals(item.targetConnectorName ?: item.id, installed.name)
                assertEquals("MARKETPLACE", installed.source)
                assertEquals(installed.id, service.findInstalled(item)?.id)
                assertEquals(MarketplaceItemStatus.INSTALLED_INACTIVE, service.status(item))
                assertEquals(installed.id, service.install(item).id)
            } finally {
                service.uninstall(item)
                // Clean up even when the market lookup is the failing behavior.
                container.pluginService.list().firstOrNull { it.id == installed.id }?.let {
                    container.pluginService.remove(it)
                }
            }
            assertEquals(MarketplaceItemStatus.NOT_INSTALLED, service.status(item))
            assertTrue(container.pluginService.list().none { it.id == installed.id })
            assertEquals(original, service.findInstalled(catalogItem))
        }
    }

    @Test
    fun marketplaceSupportsDowngradeAndVersionReplacement() {
        val items = service.items()
        val codeReview = items.first { it.id == "code-review" }
        val initial = service.install(codeReview)
        assertNotNull(initial)

        try {
            assertEquals(MarketplaceItemStatus.ACTIVE, service.status(codeReview))

            // Simulate an older / alternative version of the same target skill item (downgrade)
            val olderPayload =
                """
                ---
                name: code-review
                description: An older version of code review skill
                version: 0.9.0
                ---
                Legacy instructions for code review.
                """.trimIndent()
            val downgradedItem = codeReview.copy(payload = olderPayload)

            val downgradedInstalled = service.install(downgradedItem)
            assertNotNull(downgradedInstalled)
            assertEquals(MarketplaceItemStatus.ACTIVE, service.status(downgradedItem))

            // The older version has cleanly replaced the previous one without leaving duplicate dangling records
            val targetName = codeReview.targetConnectorName ?: "${codeReview.id}-skill"
            val matchedConnectors = container.pluginService.list().filter { it.name == targetName }
            assertEquals(1, matchedConnectors.size)
            assertEquals(downgradedInstalled.id, matchedConnectors.single().id)
        } finally {
            service.uninstall(codeReview)
        }
        assertEquals(MarketplaceItemStatus.NOT_INSTALLED, service.status(codeReview))
    }
}
