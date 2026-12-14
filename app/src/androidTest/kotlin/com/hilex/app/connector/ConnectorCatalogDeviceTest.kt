package com.hilex.app.connector

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.chat.SessionFork
import com.hilex.app.plugin.InstalledPlugin
import com.hilex.app.plugin.PluginCatalog
import com.hilex.core.storage.HelixStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class ConnectorCatalogDeviceTest {
    @Test
    fun forkCopiesSelectionInsteadOfDefaultsAndDeletionCascadesAfterReopen() {
        withStorage { context, name, root, storage ->
            val catalog = PluginCatalog(storage)

            fun record(id: String) =
                InstalledPlugin(
                    id = id,
                    name = id,
                    source = "LOCAL",
                    hash = id,
                    endpoints = emptyList(),
                    skills = emptyList(),
                    diagnostics = emptyList(),
                    identity = "local:test:$id",
                    revision = 1,
                    sessionScoped = true,
                )
            catalog.publish(record("selected"), null)
            catalog.publish(record("default"), null)
            catalog.setDefault("default", true)
            storage.sessions.create("source", "Source", null, null, 0)
            catalog.select("source", "default", false)
            catalog.select("source", "selected", true)
            storage.messages.append("message", "source", null, "USER", "TEXT", "Keep history")
            SessionFork(storage).create("source", "message", "fork", "Fork", 1)
            catalog.select("source", "selected", false)
            assertEquals(setOf("selected"), catalog.selected("fork"))
            assertTrue(catalog.selected("source").isEmpty())
            assertEquals("Keep history", storage.messages.readContent(storage.messages.listBySession("fork").first()))
            storage.close()
            HelixStorage.open(context, name, root).useStorage { reopened ->
                val recovered = PluginCatalog(reopened)
                assertEquals(setOf("selected"), recovered.selected("fork"))
                reopened.deleteSessionPermanently("fork")
                assertFalse(recovered.selected("fork").isNotEmpty())
            }
        }
    }

    @Test fun browserPublicationStartsUnselectedAndPreservesUserChoiceOnRepair() {
        withStorage { _, _, _, storage ->
            val catalog = PluginCatalog(storage)
            val native =
                com.hilex.app.plugin
                    .RoomNativePluginCatalog(catalog)
            val state =
                com.hilex.extensions.plugin.NativePluginState(
                    "browser",
                    "browser",
                    "1",
                    "a".repeat(64),
                    true,
                    1,
                )
            native.publish(state, null)
            val id = catalog.list().single().id
            assertFalse(catalog.defaultSelected(id))
            storage.sessions.create("first", "First", null, null, 0)
            assertTrue(catalog.selected("first").isEmpty())
            catalog.selectFromUser("first", id, true)
            storage.sessions.create("second", "Second", null, null, 1)
            assertTrue(catalog.selected("second").isEmpty())
            catalog.setDefault(id, true)
            native.publish(state.copy(revision = 2), 1)
            assertTrue(catalog.defaultSelected(id))
            assertEquals(setOf(id), catalog.selected("first"))
            assertTrue(catalog.selected("second").isEmpty())
            storage.sessions.create("third", "Third", null, null, 2)
            assertEquals(setOf(id), catalog.selected("third"))
        }
    }

    @Test fun nativeDefaultsRequireSetupAndOnlyAffectNewSessions() {
        withStorage { _, _, _, storage ->
            var ready = false
            val catalog = PluginCatalog(storage, validateNativeSelection = { check(ready) })
            val record =
                InstalledPlugin(
                    "native-fixture",
                    "Fixture",
                    "BUNDLED_PLUGIN",
                    "hash",
                    emptyList(),
                    emptyList(),
                    emptyList(),
                    "native-fixture",
                    1,
                    true,
                    native =
                        com.hilex.app.plugin
                            .NativePluginComponent("fixture", "runtime"),
                )
            catalog.publish(record, null)
            assertThrows(IllegalStateException::class.java) { catalog.setDefault(record.id, true) }
            assertFalse(catalog.defaultSelected(record.id))
            storage.sessions.create("before", "Before", null, null, 0)
            ready = true
            catalog.setDefault(record.id, true)
            storage.sessions.create("after", "After", null, null, 0)
            assertTrue(catalog.selected("before").isEmpty())
            assertEquals(setOf(record.id), catalog.selected("after"))
            ready = false
            catalog.setDefault(record.id, false)
            assertFalse(catalog.defaultSelected(record.id))
        }
    }

    @Test fun mobileUseUserActivationLeavesDefaultsAndOtherSessionsUnchanged() {
        withStorage { _, _, _, storage ->
            var ready = false
            val catalog = PluginCatalog(storage, validateNativeSelection = { check(ready) })
            val record =
                InstalledPlugin(
                    "mobile",
                    "Mobile Use",
                    "BUNDLED_PLUGIN",
                    "hash",
                    emptyList(),
                    emptyList(),
                    emptyList(),
                    "mobile",
                    1,
                    true,
                    native =
                        com.hilex.app.plugin
                            .NativePluginComponent("mobile-use", "runtime"),
                )
            catalog.publish(record, null)
            storage.sessions.create("current", "Current", null, null, 0)
            storage.sessions.create("other", "Other", null, null, 0)
            assertThrows(IllegalStateException::class.java) {
                catalog.selectFromUser("current", record.id, true)
            }
            assertTrue(catalog.selected("current").isEmpty())
            assertFalse(catalog.defaultSelected(record.id))
            ready = true
            catalog.selectFromUser("current", record.id, true)
            assertFalse(catalog.defaultSelected(record.id))
            assertEquals(setOf(record.id), catalog.selected("current"))
            assertTrue(catalog.selected("other").isEmpty())
            storage.sessions.create("future", "Future", null, null, 1)
            assertTrue(catalog.selected("future").isEmpty())
            catalog.setDefault(record.id, true)
            catalog.selectFromUser("current", record.id, false)
            assertTrue(catalog.defaultSelected(record.id))
            assertTrue(catalog.selected("future").isEmpty())
            storage.sessions.create("default-on", "Default on", null, null, 2)
            assertEquals(setOf(record.id), catalog.selected("default-on"))
            catalog.setDefault(record.id, false)
            storage.sessions.create("later", "Later", null, null, 2)
            assertTrue(catalog.selected("later").isEmpty())
        }
    }

    private fun withStorage(block: (Context, String, File, HelixStorage) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "connector-catalog-${UUID.randomUUID()}.db"
        val root = File(context.cacheDir, name).also { it.mkdirs() }
        val storage = HelixStorage.open(context, name, root)
        try {
            block(context, name, root, storage)
        } finally {
            storage.close()
            context.deleteDatabase(name)
            root.deleteRecursively()
        }
    }

    private fun HelixStorage.useStorage(block: (HelixStorage) -> Unit) {
        try {
            block(this)
        } finally {
            close()
        }
    }
}
