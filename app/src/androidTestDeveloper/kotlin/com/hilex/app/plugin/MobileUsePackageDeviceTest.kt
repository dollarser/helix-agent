package com.hilex.app.plugin

import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.extensions.plugin.PluginComponentKind
import com.hilex.extensions.plugin.PluginPackageReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** Actual APK content/import persistence only; never enables accessibility or operates another app. */
class MobileUsePackageDeviceTest {
    @Test fun actualMobileUseContentImportsAndSavesWithoutGrantingNativeAuthority() {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val service = app.appContainer.pluginService
        val files = linkedMapOf<String, ByteArray>()

        fun collect(path: String) {
            val assetPath = if (path.isEmpty()) "plugins/mobile-use" else "plugins/mobile-use/$path"
            val children = requireNotNull(app.assets.list(assetPath))
            if (children.isEmpty()) {
                files[path] = app.assets.open(assetPath).use { it.readBytes() }
            } else {
                children.forEach { collect(if (path.isEmpty()) it else "$path/$it") }
            }
        }
        collect("")
        val bundle = PluginPackageReader().parse(files)
        assertEquals("mobile-use", bundle.name)
        assertTrue(bundle.componentDiagnostics.any { it.kind == PluginComponentKind.NATIVE && it.omitted })
        val identity = "fixture:mobile-use:${UUID.randomUUID()}"
        val record = service.install(bundle, identity)
        try {
            assertNull(record.native)
            val key = record.skills.single()
            assertTrue(service.inspectSkill(key).contains("name: android-ui-task"))
            val saved = service.install(bundle, identity, expectedRevision = record.revision)
            assertEquals(record.id, saved.id)
            assertEquals(bundle.contentHash, saved.hash)
            assertTrue(service.inspectSkill(saved.skills.single()).contains("never permission"))
        } finally {
            service.list().filter { it.identity == identity }.forEach(service::remove)
        }
    }

    @Test fun cancelledMultiSkillUpdateKeepsAllPublishedBodiesAndRetryPublishesBoth() {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val c = app.appContainer
        val identity = "fixture:multi-skill:${UUID.randomUUID()}"
        val names = listOf("fixture-first", "fixture-second")

        fun bundle(body: String) =
            PluginPackageReader().parse(
                names.associate { name ->
                    "skills/$name/SKILL.md" to "---\nname: $name\ndescription: Fixture\n---\n$body $name".toByteArray()
                },
            )
        val old = c.pluginService.install(bundle("original"), identity)
        var cancelled = false
        val service =
            PluginService(
                app,
                c.storage,
                c.mcpService,
                c.skillImportService,
                c.skillRepository,
                catalog = c.pluginService.catalog,
                installBoundary = { if (it == "before-commit") cancelled = true },
            )
        try {
            assertThrows(IllegalStateException::class.java) {
                service.install(bundle("candidate"), identity, old.revision, cancelled = { cancelled })
            }
            service.cleanupRetired()
            assertEquals(old, service.list().single { it.identity == identity })
            assertEquals(names.toSet(), old.skills.map { it.name }.toSet())
            old.skills.forEach {
                assertEquals(
                    "original ${it.name}",
                    c.skillRepository
                        .inspect(it)
                        .body
                        .trim(),
                )
            }
            val replacement = c.pluginService.install(bundle("retry"), identity, old.revision)
            assertEquals(old.skills.toSet(), replacement.skills.toSet())
            replacement.skills.forEach {
                assertEquals(
                    "retry ${it.name}",
                    c.skillRepository
                        .inspect(it)
                        .body
                        .trim(),
                )
            }
        } finally {
            service.list().filter { it.identity == identity }.forEach(service::remove)
        }
    }
}
