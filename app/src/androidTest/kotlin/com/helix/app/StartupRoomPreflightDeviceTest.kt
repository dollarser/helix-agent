package com.helix.app

import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.core.storage.HelixStorage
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
