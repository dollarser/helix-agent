package com.hilex.app.ui

import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.R
import com.hilex.app.deviceaccess.AccessibilityAuthorization
import com.hilex.app.deviceaccess.RootAuthorization
import com.hilex.app.deviceaccess.ShizukuAuthorization
import com.hilex.app.deviceaccess.ShizukuGrantState
import com.hilex.app.deviceaccess.ShizukuPermissionCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class ShizukuSettingsDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun authorizationStatusAndActionChangeTogether() {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val state = androidx.compose.runtime.mutableStateOf(ShizukuGrantState.CHECKING)
        lateinit var resources: android.content.res.Resources
        compose.setContent {
            resources = androidx.compose.ui.platform.LocalResources.current
            MaterialTheme { ShizukuPermissionCard(app, state.value) }
        }
        val action = compose.onNodeWithTag("permission-shizuku-manage")
        val status = compose.onNodeWithTag("permission-shizuku-manage-status")
        action.assertIsNotEnabled()
        status.assertTextEquals(resources.getString(R.string.device_access_status_checking))

        fun verify(
            grant: ShizukuGrantState,
            label: Int,
            button: Int,
        ) {
            compose.runOnIdle { state.value = grant }
            status.assertTextEquals(resources.getString(label))
            action.assertIsEnabled().assertTextEquals(resources.getString(button))
        }
        verify(
            ShizukuGrantState.UNAVAILABLE,
            R.string.device_access_shizuku_unavailable,
            R.string.device_access_shizuku_open,
        )
        compose.onNodeWithText(resources.getString(R.string.shizuku_check_manager)).assertExists()
        verify(ShizukuGrantState.REQUIRED, R.string.shizuku_not_granted, R.string.permissions_request)
        verify(ShizukuGrantState.GRANTED, R.string.device_access_authorized, R.string.shizuku_manage_permission)
        verify(ShizukuGrantState.REQUIRED, R.string.shizuku_not_granted, R.string.permissions_request)
    }

    @Test fun permissionDispatcherHasNoVisibleWindow() {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val component =
            android.content.ComponentName(
                app,
                com.hilex.tools.deviceaccess.ShizukuPermissionActivity::class.java,
            )
        val info = app.packageManager.getActivityInfo(component, 0)
        assertEquals(android.R.style.Theme_NoDisplay, info.themeResource)
    }

    @Test fun systemAuthorizationDoesNotContainOrConnectMobileUse() {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        app.appContainer
        val mobile =
            com.hilex.tools.deviceaccess.DeviceAccess
                .root("mobile-use")
        val before = mobile?.status()
        var opened: Intent? = null
        val context =
            object : ContextWrapper(app) {
                override fun startActivity(intent: Intent) {
                    opened = intent
                }
            }
        compose.setContent {
            MaterialTheme {
                Column {
                    AccessibilityAuthorization(context)
                    RootAuthorization(context)
                    ShizukuAuthorization(context)
                }
            }
        }
        compose.onNodeWithTag("permission-accessibility-status").assertExists()
        compose.onNodeWithTag("permission-root-authorize-status").assertExists()
        compose.onNodeWithTag("permission-shizuku-manage-status").assertExists()
        compose.onNodeWithTag("mobile-use-backend-summary").assertDoesNotExist()
        compose.onNodeWithTag("automation-root-disconnect").assertDoesNotExist()
        compose.onNodeWithTag("automation-all-applications").assertDoesNotExist()
        assertEquals(before, mobile?.status())
        assertEquals(null, opened)
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithTag("permission-shizuku-manage").assertIsEnabled() }.isSuccess
        }
        compose.onNodeWithTag("permission-shizuku-manage").performClick()
        if (!com.hilex.tools.deviceaccess.DeviceAccess
                .shizukuReady() &&
            app.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api") == null
        ) {
            // A clean AVD need not have the separately installed Shizuku manager.
            compose
                .onNodeWithText(
                    app.getString(com.hilex.app.R.string.permissions_settings_unavailable),
                ).assertExists()
            assertNull(opened)
        } else {
            assertNotNull(opened)
            val target = requireNotNull(opened).component
            assertEquals(true, target?.packageName in setOf(app.packageName, "moe.shizuku.privileged.api"))
        }
        assertEquals(before, mobile?.status())
    }
}
