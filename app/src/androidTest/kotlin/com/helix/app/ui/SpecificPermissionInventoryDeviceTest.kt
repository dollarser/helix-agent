package com.helix.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.helix.app.deviceaccess.DeviceAccessModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Resolve only: never grants a permission, starts su/Shizuku or opens an external Activity. */
class SpecificPermissionInventoryDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val inventory = SystemPermissionRequest(context)

    @Test fun accessibilityResolvesOnlyToChannelAuthorityOrPublicSettings() {
        val resolved = inventory.resolve("accessibility")
        if (DeviceAccessModule.AVAILABLE) {
            if (resolved != permissionGranted) {
                val intent = (resolved as PermissionFlow.SettingsPage).intent
                assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, intent.action)
                assertNull(intent.component)
                assertEquals(0, intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            assertEquals(unsupportedPermission, resolved)
            assertEquals(unsupportedPermission, inventory.resolve("shizuku"))
        }
    }

    @Test fun realManifestAndLiveGrantGateRuntimeRequests() {
        val name = Manifest.permission.WRITE_CALENDAR
        val before = context.checkSelfPermission(name)
        assertEquals(
            if (before ==
                PackageManager.PERMISSION_GRANTED
            ) {
                permissionGranted
            } else {
                PermissionFlow.Runtime(name)
            },
            inventory.resolve("calendar"),
        )
        assertEquals(inventory.resolve(name), inventory.resolve("calendar"))
        assertEquals(before, context.checkSelfPermission(name))
        listOf(
            "root",
            "adb",
            "settings/delete",
            Manifest.permission.INTERNET,
            Manifest.permission.WRITE_SECURE_SETTINGS,
        ).forEach {
            assertEquals(unsupportedPermission, inventory.resolve(it))
        }
        val listener = inventory.resolve("notificationListener")
        assertTrue(
            listener == permissionGranted ||
                (listener as PermissionFlow.SettingsPage).intent.action ==
                Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS,
        )
    }
}
