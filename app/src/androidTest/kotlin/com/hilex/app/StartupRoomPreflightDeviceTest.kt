package com.hilex.app

import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.core.storage.AuxiliaryPreviewDatabase
import com.helix.core.storage.HelixStorage
import com.helix.core.storage.reminder.LocalReminder
import com.helix.core.storage.reminder.ReminderStore
import com.helix.core.storage.scheduled.ScheduledAgentStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Exercises real SQLite metadata under an isolated cache root, never the daily Room database. */
class StartupRoomPreflightDeviceTest {
    @Test fun usableRoomStartsWithoutResettingFeatureState() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "startup-upgrade-").toFile()
        val name = root.name + ".db"
        val database = base.getDatabasePath(name)
        val context =
            object : ContextWrapper(base) {
                override fun getDatabasePath(name: String) = database

                override fun getFilesDir() = root
            }
        val content = File(root, "content")
        try {
            HelixStorage.open(base, name, content).close()
            val old = File(root, "execution-admission/terminals/old.owner")
            check(old.parentFile!!.mkdirs())
            val original = byteArrayOf(0, 0, 0, 2, 0, 0, 0, 1)
            old.writeBytes(original)
            val initialization =
                AppInitialization(
                    factory = { HelixStorage.open(base, name, content) },
                    preflight = { HelixStorage.requireCurrentPreview(context) },
                )
            initialization.await().close()
            assertEquals(AppStartupState.Ready, initialization.state.value)
            assertArrayEquals(original, old.readBytes())
            assertTrue(database.isFile)
        } finally {
            base.deleteDatabase(name)
            root.deleteRecursively()
        }
    }

    @Test fun scheduleIdentityMismatchDoesNotBlockChatOrResetHealthyReminders() =
        runBlocking {
            val base = InstrumentationRegistry.getInstrumentation().targetContext
            val root = Files.createTempDirectory(base.cacheDir.toPath(), "optional-upgrade-").toFile()
            val context =
                object : ContextWrapper(base) {
                    override fun getDatabasePath(name: String) = File(root, name)

                    override fun deleteDatabase(name: String) = SQLiteDatabase.deleteDatabase(getDatabasePath(name))
                }
            val schedules = context.getDatabasePath(AuxiliaryPreviewDatabase.SCHEDULES.fileName)
            val reminders =
                ReminderStore(base, context.getDatabasePath(AuxiliaryPreviewDatabase.REMINDERS.fileName).path)
            val main = context.getDatabasePath("helix.db").path
            val content = File(root, "content")
            val retained = File(root, "document").apply { writeText("untouched") }
            val maintenance = AuxiliaryPreviewMaintenance(context)
            val store = ScheduledAgentStore(base, schedules.path)
            try {
                reminders.dao.save(LocalReminder("memo", "Keep", "", "", "UTC", "ONCE", false, null))
                SQLiteDatabase.openOrCreateDatabase(schedules, null).use {
                    it.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                    it.execSQL("INSERT INTO room_master_table VALUES (42, 'old-identity')")
                    it.version = 1
                }
                val before = schedules.readBytes()
                val initialization =
                    AppInitialization(
                        factory = { HelixStorage.open(base, main, content) },
                        preflight = {
                            HelixStorage.requireCurrentPreview(context)
                            maintenance.inspectAll()
                        },
                    )
                val chat = initialization.await()
                try {
                    assertEquals(AppStartupState.Ready, initialization.state.value)
                    chat.sessions.create("chat", "Retained chat", null, null, 1)
                    assertEquals(setOf(AuxiliaryPreviewDatabase.SCHEDULES), maintenance.issues.value.keys)
                    assertTrue(runCatching { store.dao.rules() }.isFailure)
                    assertArrayEquals(before, schedules.readBytes())
                    val issue = maintenance.issues.value.getValue(AuxiliaryPreviewDatabase.SCHEDULES)
                    maintenance.confirm(AuxiliaryPreviewDatabase.SCHEDULES, issue)
                    assertTrue(maintenance.issues.value.isEmpty())
                    assertTrue(store.dao.rules().isEmpty())
                    assertEquals("Keep", reminders.dao.get("memo")?.title)
                    assertEquals("Retained chat", chat.sessions.resolve("chat").title)
                    assertEquals("untouched", retained.readText())
                } finally {
                    chat.close()
                }
            } finally {
                store.close()
                reminders.close()
                root.deleteRecursively()
            }
        }

    @Test fun incompatibleRoomDataStaysUntouchedUntilItsOwnConfirmation() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "startup-preflight-").toFile()
        val context =
            object : ContextWrapper(base) {
                override fun getDatabasePath(name: String) = File(root, name)

                override fun getFilesDir() = root

                override fun deleteDatabase(name: String) = SQLiteDatabase.deleteDatabase(getDatabasePath(name))
            }
        val database = context.getDatabasePath("helix.db")
        val retained = File(root, "user-file.txt").apply { writeText("synthetic retained file") }
        try {
            SQLiteDatabase.openOrCreateDatabase(database, null).use {
                it.execSQL("CREATE TABLE synthetic_old_data (value TEXT)")
                it.execSQL("INSERT INTO synthetic_old_data VALUES ('preserved until confirmed')")
                it.version = 9
            }
            val before = database.readBytes()
            val protected =
                listOf(
                    "execution-admission/owner",
                    "execution-admission/terminals/old.owner",
                    "models/keep",
                    "runtime/home/keep",
                ).map {
                    File(root, it).apply {
                        parentFile!!.mkdirs()
                        writeText("out of scope")
                    }
                }
            var consumers = 0
            var recovery = 0
            val initialization =
                AppInitialization(
                    factory = {
                        consumers++
                        Any()
                    },
                    onReady = { recovery++ },
                    preflight = { HelixStorage.requireCurrentPreview(context) },
                )
            assertTrue(runCatching { initialization.await() }.isFailure)
            val warning = initialization.state.value as AppStartupState.ResetRequired
            assertArrayEquals(before, database.readBytes())
            assertEquals(0, consumers)
            assertEquals(0, recovery)
            initialization.confirmReset(warning.request)
            initialization.await()
            assertEquals(1, consumers)
            assertEquals(1, recovery)
            assertFalse(database.exists())
            protected.forEach { assertEquals("out of scope", it.readText()) }
            assertEquals("synthetic retained file", retained.readText())
        } finally {
            root.deleteRecursively()
        }
    }
}
