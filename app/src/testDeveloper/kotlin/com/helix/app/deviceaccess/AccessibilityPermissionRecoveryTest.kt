package com.helix.app.deviceaccess

import android.content.Intent
import com.helix.app.tool.PermissionRecovery
import com.helix.app.ui.PermissionFlow
import com.helix.app.ui.permissionGranted
import org.junit.Assert.assertEquals
import org.junit.Test

class AccessibilityPermissionRecoveryTest {
    @Test fun disabledServiceNeedsEnablingNotReconnection() {
        val flow = DeviceAccessModule.accessibilityPermissionFlow(false, { error("not enabled") }, true) { Intent() }
        assertEquals(PermissionRecovery.DISABLED, (flow as PermissionFlow.SettingsPage).recovery)
    }

    @Test fun enabledServiceNeedsReconnectionOnlyForExplicitRequest() {
        val request = DeviceAccessModule.accessibilityPermissionFlow(true, { false }, true) { Intent() }
        assertEquals(PermissionRecovery.DISCONNECTED, (request as PermissionFlow.SettingsPage).recovery)
        val query =
            DeviceAccessModule.accessibilityPermissionFlow(true, { error("grant-only query") }, false) { Intent() }
        assertEquals(permissionGranted, query)
    }

    @Test fun connectedAndEnabledRequiresNoRecovery() {
        val request = DeviceAccessModule.accessibilityPermissionFlow(true, { true }, true) { error("no launch") }
        assertEquals(permissionGranted, request)
    }
}
