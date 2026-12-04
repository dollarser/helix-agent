package com.hilex.app

import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.core.storage.AuxiliaryPreviewDatabase
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AuxiliaryPreviewRepairDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun unreadableReminderDataOffersNoDeletionAndHealthySchedulesStayReachable() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "unreadable-reminders-").toFile()
        val context =
            object : ContextWrapper(base) {
                override fun getDatabasePath(name: String) = File(root, name)
            }
        try {
            val reminders = context.getDatabasePath(AuxiliaryPreviewDatabase.REMINDERS.fileName)
            val invalid = ByteArray(8192) { 0x41 }
            reminders.writeBytes(invalid)
            val maintenance = AuxiliaryPreviewMaintenance(context)
            maintenance.inspectAll()
            assertTrue(
                maintenance.issues.value
                    .getValue(AuxiliaryPreviewDatabase.REMINDERS)
                    .request == null,
            )
            compose.setContent {
                AuxiliaryPreviewContent(maintenance, { Text("healthy reminders") }, { Text("healthy schedules") })
            }
            compose.onNodeWithTag("repair-REMINDERS").assertDoesNotExist()
            compose.onNodeWithText("healthy reminders").assertDoesNotExist()
            compose.onNodeWithText(base.getString(R.string.scheduled_title)).performClick()
            compose.onNodeWithText("healthy schedules").assertIsDisplayed()
            assertArrayEquals(invalid, reminders.readBytes())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun cancelledOrStaleConfirmationKeepsBothStoresAndFreshConfirmationDeletesOnlyOne() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "preview-repair-").toFile()
        val context =
            object : ContextWrapper(base) {
                override fun getDatabasePath(name: String) = File(root, name)

                override fun deleteDatabase(name: String) = SQLiteDatabase.deleteDatabase(getDatabasePath(name))
            }
        try {
            val maintenance = AuxiliaryPreviewMaintenance(context)
            AuxiliaryPreviewDatabase.entries.forEach { kind ->
                SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(kind.fileName), null).use {
                    it.execSQL("CREATE TABLE old (value TEXT)")
                    it.version = 9
                }
            }
            val schedules = context.getDatabasePath(AuxiliaryPreviewDatabase.SCHEDULES.fileName)
            val reminders = context.getDatabasePath(AuxiliaryPreviewDatabase.REMINDERS.fileName)
            val kept = schedules.readBytes()
            val original = reminders.readBytes()
            maintenance.inspectAll()
            compose.setContent {
                AuxiliaryPreviewContent(maintenance, { Text("healthy reminders") }, { Text("healthy schedules") })
            }
            compose.onNodeWithTag("repair-REMINDERS").performClick()
            compose.onNodeWithTag("aux-repair-cancel").performClick()
            assertArrayEquals(original, reminders.readBytes())
            compose.onNodeWithTag("repair-REMINDERS").performClick()
            SQLiteDatabase.openOrCreateDatabase(reminders, null).use {
                it.execSQL("INSERT INTO old VALUES ('changed')")
            }
            compose.onNodeWithTag("aux-repair-confirm").performClick()
            compose.waitUntil(10_000) {
                maintenance.issues.value[AuxiliaryPreviewDatabase.REMINDERS]?.resetFailed == true
            }
            assertTrue(reminders.exists())
            compose.onNodeWithTag("repair-REMINDERS").performClick()
            compose.onNodeWithTag("aux-repair-confirm").performClick()
            compose.waitUntil(10_000) { AuxiliaryPreviewDatabase.REMINDERS !in maintenance.issues.value }
            compose.onNodeWithText("healthy reminders").assertIsDisplayed()
            compose.onNodeWithTag("repair-SCHEDULES").assertIsDisplayed()
            assertArrayEquals(kept, schedules.readBytes())
            assertFalse(reminders.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
