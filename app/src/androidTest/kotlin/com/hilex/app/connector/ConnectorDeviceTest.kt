package com.hilex.app.connector

import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.HelixApplication
import com.hilex.app.plugin.PluginService
import com.hilex.core.model.SecretAlias
import com.hilex.extensions.plugin.PluginPackageReader
import com.hilex.tools.framework.ToolRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ConnectorDeviceTest {
    private val app get() = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val container get() = app.appContainer
    private val service get() = container.pluginService

    @Test
    fun contentUriZipImportsWithoutNetworkThenReloadsAndUsesExistingSkillRepository() {
        val name = "connector-${UUID.randomUUID()}"
        val root = app.filesDir.toPath().resolve("workspaces")
        Files.createDirectories(root)
        val zip = Files.createTempFile(root, "connector-device-", ".zip")
        try {
            ZipOutputStream(Files.newOutputStream(zip)).use { output ->
                fixture(name).forEach { (path, bytes) ->
                    output.putNextEntry(ZipEntry("package/$path"))
                    output.write(bytes)
                    output.closeEntry()
                }
            }
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", zip.toFile())
            val preview = service.preview(uri)
            val before =
                container.storage.mcpServers
                    .list()
                    .size
            val installed = service.install(preview)
            try {
                assertEquals(
                    before,
                    container.storage.mcpServers
                        .list()
                        .size,
                )
                assertEquals(installed, service.install(preview))
                assertTrue(service.skillEnabled(installed.skills.single()))
                assertEquals(
                    "PLUGIN_OWNED_SKILL",
                    assertThrows(IllegalArgumentException::class.java) {
                        service.setSkillEnabled(installed.skills.single(), true)
                    }.message,
                )
                assertTrue(
                    container.skillRepository
                        .read(installed.skills.single())
                        .body
                        .contains("Read"),
                )
                val reloaded =
                    PluginService(
                        app,
                        container.storage,
                        container.mcpService,
                        container.skillImportService,
                        container.skillRepository,
                    )
                assertEquals(installed, reloaded.list().single { it.id == installed.id })
                assertTrue(reloaded.skillEnabled(installed.skills.single()))
                assertFalse(reloaded.enabled(installed.endpoints.single()))
            } finally {
                service.remove(installed)
            }
        } finally {
            Files.deleteIfExists(zip)
        }
    }

    @Test
    fun removingOneBundlePreservesOtherOwnerSkillAndDeletesOnlyItsCredential() {
        val name = "shared-${UUID.randomUUID()}"
        val reader = PluginPackageReader()
        val first = service.install(reader.parse(fixture(name)))
        val secondName = "$name-second"
        try {
            val second = service.install(reader.parse(fixture(name, pluginName = secondName)))
            val alias = SecretAlias(first.endpoints.single().id)
            val secondAlias = SecretAlias(second.endpoints.single().id)
            val skills = container.skillRepository
            val firstKey = first.skills.single()
            val secondKey = second.skills.single()
            assertEquals(skills.inspect(firstKey).rawContent, skills.inspect(secondKey).rawContent)
            assertTrue(firstKey != secondKey)
            assertEquals(first.id, firstKey.ownerId)
            assertEquals(second.id, secondKey.ownerId)
            container.storage.secrets.put(alias, "connector-device-fixture")
            container.storage.secrets.put(secondAlias, "second-owner-fixture")
            service.remove(first)
            assertTrue(service.skillEnabled(secondKey))
            assertEquals("Read selected documents.", skills.inspect(secondKey).body.trim())
            assertThrows(IllegalArgumentException::class.java) { skills.inspect(firstKey) }
            assertFalse(container.storage.secrets.contains(alias))
            assertEquals("second-owner-fixture", container.storage.secrets.get(secondAlias))
            service.remove(second)
            assertFalse(service.skillEnabled(secondKey))
            assertThrows(IllegalArgumentException::class.java) { service.setSkillEnabled(secondKey, true) }
        } finally {
            service.list().filter { it.id == first.id || it.name == secondName }.forEach(service::remove)
        }
    }

    @Test
    fun invalidSkillDoesNotInstallBundleOrGrantEarlierValidSkill() {
        val name = "invalid-${UUID.randomUUID()}"
        val before = service.list().size
        val data = fixture(name) + mapOf("skills/broken/SKILL.md" to "no frontmatter".toByteArray())
        assertThrows(IllegalArgumentException::class.java) {
            service.install(PluginPackageReader().parse(data))
        }
        assertEquals(before, service.list().size)
        assertFalse(container.skillRepository.list().any { it.key.name == name })
    }

    @Test
    fun credentialAliasChangeDisablesExistingServerWithoutSchemaMigration() {
        val id = "credential-${UUID.randomUUID()}"
        val repository = container.storage.mcpServers
        val server =
            repository.registerHttp(
                com.hilex.core.storage.repository
                    .McpHttpServerSpec(id, "https://example.com/mcp", null),
            )
        repository.update(server, true, server.trustState)
        repository.replaceAuthAlias(id, "connector-fixture-alias")
        assertEquals("connector-fixture-alias", repository.resolve(id).authAlias)
        assertFalse(repository.resolve(id).enabled)
        assertThrows(IllegalArgumentException::class.java) { repository.replaceAuthAlias(id, "../invalid") }
        assertEquals("connector-fixture-alias", repository.resolve(id).authAlias)
    }

    @Test
    @Suppress("LongMethod") // fixture setup plus replacement and disable lifecycle assertions
    fun disabledOrReplacedServerRejectsCapturedExecutorBeforeNetwork() {
        val registry =
            com.hilex.tools.framework
                .ToolRegistry()
        val mcp =
            com.hilex.app.mcp.McpAppService(
                com.hilex.app.mcp
                    .McpStorageBridge(container.storage),
                { com.hilex.core.model.SafetyProfile.STANDARD },
                registry,
            )
        val config = mcp.registerDisabled("lifecycle-${UUID.randomUUID()}", "https://connector.invalid/mcp", null)
        // Synthetic metadata isolates activation lifecycle; this is not a connection-test result.
        val snapshot =
            com.hilex.extensions.mcp.McpHandshakeSnapshot(
                config.id,
                config.endpoint.full,
                config.endpoint.origin,
                config.endpoint.residence(),
                com.hilex.extensions.mcp
                    .McpServerIdentity("fixture", "1", "2025-03-26"),
                com.hilex.extensions.mcp.McpMetadataSnapshot(
                    com.hilex.extensions.mcp
                        .McpCapabilitySnapshot(true, false, false, false, false, false, false),
                    listOf(
                        com.hilex.extensions.mcp.McpToolMetadata(
                            "search",
                            null,
                            "Fixture",
                            kotlinx.serialization.json.Json
                                .parseToJsonElement("""{"type":"object","properties":{}}""")
                                as kotlinx.serialization.json.JsonObject,
                            null,
                            "a".repeat(64),
                            emptyMap(),
                        ),
                    ),
                    emptyList(),
                    emptyList(),
                    false,
                    false,
                    false,
                ),
            )
        mcp.enable(snapshot, setOf("search"))
        val descriptor = registry.all().single()
        val captured = registry.executor(descriptor.name, descriptor.version)
        val call =
            com.hilex.tools.framework.ExecutableToolCall(
                "connector-lifecycle",
                descriptor.name.value,
                descriptor.version.value.toString(),
                kotlinx.serialization.json.JsonObject(emptyMap()),
                com.hilex.core.model.ExecutionTargetType.LOCAL_ANDROID,
                java.time.Instant
                    .now()
                    .plusSeconds(30),
                com.hilex.core.model.NoCancellation,
            )
        try {
            mcp.enable(snapshot, setOf("search"))
            assertTrue(mcp.isActive(config.id.value))
            val replaced = captured.execute(call) as com.hilex.tools.framework.ToolExecutorResult.Failed
            assertTrue(replaced.detail.contains("request=NOT_SENT"))
            assertFalse(replaced.detail.contains("connectionAttempts"))
            assertFalse(replaced.requiresReview)
            assertEquals(kotlinx.serialization.json.JsonPrimitive(false), replaced.auditDetail?.get("requestSent"))
            val current = registry.executor(descriptor.name, descriptor.version)
            mcp.disable(config.id.value)
            assertFalse(mcp.isActive(config.id.value))
            assertTrue(registry.all().isEmpty())
            val disabled = current.execute(call) as com.hilex.tools.framework.ToolExecutorResult.Failed
            assertTrue(disabled.detail.contains("request=NOT_SENT"))
            assertFalse(disabled.detail.contains("connectionAttempts"))
            assertFalse(disabled.requiresReview)
            assertEquals(kotlinx.serialization.json.JsonPrimitive(false), disabled.auditDetail?.get("requestSent"))
        } finally {
            mcp.disable(config.id.value)
        }
    }

    private fun fixture(
        name: String,
        pluginName: String = name,
    ): Map<String, ByteArray> =
        mapOf(
            ".codex-plugin/plugin.json" to """{"name":"$pluginName"}""",
            ".mcp.json" to """{"mcp_servers":{"docs":{"url":"https://example.com/mcp"}}}""",
            "skills/$name/SKILL.md" to "---\nname: $name\ndescription: Device fixture\n---\nRead selected documents.\n",
            "skills/$name/references/readme.md" to "Fixture resource",
        ).mapValues { it.value.toByteArray() }
}
