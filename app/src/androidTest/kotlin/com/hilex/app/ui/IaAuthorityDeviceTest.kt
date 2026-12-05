package com.hilex.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.hilex.app.MainActivity
import org.junit.Rule
import org.junit.Test

/** HXA-226: one complete management surface per capability; shortcuts only deep-link to it. */
class IaAuthorityDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun drawerAndSettingsExposeOnlyPrimaryAuthorities() {
        compose.resetDeterministicUiState()

        compose.onNodeWithTag("open-navigation").performClick()
        listOf("capabilities", "readiness", "permissions", "audit").forEach { legacy ->
            compose.onNodeWithTag("navigation-$legacy").assertDoesNotExist()
        }
        compose.onNodeWithTag("navigation-group-configure").assertDoesNotExist()
        compose.onNodeWithTag("navigation-setup").assertDoesNotExist()
        listOf("models", "extensions").forEach { route ->
            compose.onNodeWithTag("navigation-$route").performScrollTo().assertIsDisplayed()
        }

        compose.onNodeWithTag("navigation-group-settings").assertIsDisplayed().performClick()
        settingsDrawerEntries.forEach { entry ->
            compose.onNodeWithTag("navigation-${entry.route}").performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithTag("navigation-setup/runtime").assertDoesNotExist()
        compose.onNodeWithTag("navigation-settings").performScrollTo().performClick()
        compose.onNodeWithTag("screen-settings").assertIsDisplayed()
        compose.onNodeWithTag("settings-about").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settings-open-defaults").assertDoesNotExist()
        compose.onNodeWithTag("settings-open-permissions").assertDoesNotExist()
        compose.onNodeWithTag("settings-open-audit").assertDoesNotExist()
        compose.onNodeWithTag("provider-add").assertDoesNotExist()
        compose.onNodeWithTag("connector-import").assertDoesNotExist()
        compose.onNodeWithTag("capability-runtime-status", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("settings-script-tool-bridge").assertDoesNotExist()
        compose.onNodeWithTag("settings-quickjs-native").assertDoesNotExist()
    }

    @Test
    fun troubleshootingOpensLogcatFromTheUnifiedLogBrowser() {
        compose.resetDeterministicUiState()
        compose.navigateTo(SETTINGS_AUDIT_ROUTE)
        compose.onNodeWithTag("app-log-search").assertDoesNotExist()
        compose.onNodeWithTag("log-search-query").assertIsDisplayed()
        compose.onNodeWithTag("log-search-list").assertExists()
        compose.onNodeWithTag("log-more").performClick()
        compose.onNodeWithTag("app-log-search").assertIsDisplayed().performClick()
        compose.onNodeWithText(compose.activity.getString(com.hilex.app.R.string.app_log_scope)).assertIsDisplayed()
    }

    @Test
    fun focusedAuthoritiesOwnTheirCompleteManagementSurface() {
        compose.resetDeterministicUiState()

        compose.navigateTo("models")
        compose.onNodeWithTag("screen-models").assertIsDisplayed()
        compose.onNodeWithTag("provider-group-ON_DEVICE_ASSET").assertIsDisplayed()
        if (com.hilex.app.profile.ChannelCapabilities.ADVANCED_AVAILABLE) {
            compose.onNodeWithTag("provider-group-MANAGED_ACCOUNT").assertIsDisplayed()
        } else {
            compose.onNodeWithTag("provider-group-MANAGED_ACCOUNT").assertDoesNotExist()
        }
        compose.onNodeWithTag("provider-add").assertIsDisplayed()
        compose.onNodeWithTag("provider-group-USER_CONFIGURED").performClick()
        compose.onNodeWithTag("provider-add").performScrollTo().assertIsDisplayed()

        compose.navigateTo("extensions")
        compose.onNodeWithTag("extensions-tab-manage").assertIsDisplayed()
        compose.onNodeWithTag("extensions-add").performClick()
        compose.onNodeWithTag("connector-import").performScrollTo().assertIsDisplayed()

        compose.navigateTo(SETTINGS_AUDIT_ROUTE)
        compose.onNodeWithTag("log-more").performClick()
        compose.onNodeWithTag("log-maintenance").performClick()
        compose.onNodeWithTag("diagnostics-open-readiness").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("diagnostics-open-readiness").performClick()
        compose.onNodeWithTag("capability-readiness").assertIsDisplayed()
        compose.onNodeWithTag("navigate-back").performClick()
        compose.onNodeWithTag("diagnostics-open-capabilities").performScrollTo().assertIsDisplayed()

        compose.navigateTo("settings/permissions")
        compose.onNodeWithTag("screen-settings-permissions").assertIsDisplayed()
        compose.onNodeWithTag("settings-system-permissions").assertDoesNotExist()
        compose.onNodeWithTag("settings-perm-default-APPROVAL_REQUIRED").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settings-script-tool-bridge").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settings-quickjs-native").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("capability-runtime-open").assertDoesNotExist()
        compose.onNodeWithTag("settings-open-session-permissions").assertDoesNotExist()
        compose.onNodeWithTag("settings-perm-tools").performScrollTo().assertIsDisplayed()
    }
}
