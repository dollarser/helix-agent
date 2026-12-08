package com.hilex.app.ui

import android.accessibilityservice.AccessibilityService
import android.app.UiAutomation
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.MainActivity
import com.hilex.app.R
import com.hilex.app.deviceaccess.accessibilityComponents
import com.hilex.tools.deviceaccess.DeviceAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import com.hilex.feature.conversation.R as ConversationR

/** Real navigation and persistence. The opted-in grant journey uses Android Settings on the validation AVD. */
class TaskPreparationFlowDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun phoneEntryKeepsExistingDraftAndDoesNotSendOrEnableThePlugin() {
        compose.resetDeterministicUiState()
        val plugins = compose.container().pluginService
        val enabled = plugins.list().single { it.native?.pluginId == "mobile-use" }.enabled
        compose.onNodeWithTag("chat-input").performTextInput("保留我的要求")
        Espresso.closeSoftKeyboard()
        compose
            .onNodeWithTag(
                "starter-prompt-${ConversationR.string.chat_task_document}",
            ).performScrollTo()
            .performClick()
        compose.onNodeWithTag("chat-input").assertTextContains("保留我的要求", substring = true)
        compose
            .onNodeWithTag("chat-input")
            .assertTextContains(compose.activity.getString(ConversationR.string.chat_task_document), substring = true)
        compose.onNodeWithTag("phone-task-prepare").performScrollTo().performClick()
        // First plugin readiness read on a cold device includes catalog and runtime discovery.
        awaitPhoneDialog(timeoutMillis = 60_000)
        compose.onNodeWithTag("mobile-use-dialog").assertIsDisplayed()
        compose.onNodeWithTag("connector-session-panel").assertDoesNotExist()
        Espresso.pressBack()
        compose.onNodeWithTag("chat-input").assertTextContains("保留我的要求", substring = true)
        compose
            .onNodeWithTag("chat-input")
            .assertTextContains(compose.activity.getString(ConversationR.string.chat_task_document), substring = true)
        assertEquals(enabled, plugins.list().single { it.native?.pluginId == "mobile-use" }.enabled)
        assertEquals(
            true,
            compose
                .container()
                .chatService.screen.value.messages
                .isEmpty(),
        )
    }

    @Test fun systemVoiceHelpCanBeOpenedClosedAndReopenedFromSettings() {
        compose.resetDeterministicUiState()
        compose.navigateTo("settings")
        repeat(2) {
            compose.onNodeWithText(compose.activity.getString(R.string.system_voice_title)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("system-voice-sheet").fetchSemanticsNodes().isNotEmpty()
            }
            compose
                .onNodeWithText(compose.activity.getString(R.string.system_voice_privacy))
                .performScrollTo()
                .assertIsDisplayed()
            compose.onNodeWithTag("system-voice-close").performClick()
            compose.onNodeWithTag("screen-settings").assertIsDisplayed()
        }
    }

    @Test fun missingPhoneBackendExplainsAndReturnsToSameDialogAfterRecreation() {
        compose.resetDeterministicUiState()
        check(compose.activity.packageName.endsWith(".asrvalidation"))
        savePhoneSettingsViaUi()
        compose.navigateTo("sessions")
        compose.onNodeWithTag("chat-input").performTextInput("PHONE_NAV_DRAFT")
        Espresso.closeSoftKeyboard()
        compose.onNodeWithTag("phone-task-prepare").performScrollTo().performClick()
        awaitPhoneDialog()
        compose.onNodeWithText(compose.activity.getString(R.string.plugin_setup_mobile_backend)).assertIsDisplayed()
        repeat(2) { index ->
            compose.onNodeWithTag("mobile-use-dialog-confirm").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("mobile-use-global-settings").fetchSemanticsNodes().isNotEmpty()
            }
            if (index == 1) {
                compose.runOnUiThread { compose.activity.recreate() }
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("mobile-use-global-settings").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("navigate-back").performClick()
            } else {
                Espresso.pressBack()
            }
            awaitPhoneDialog()
        }
        Espresso.pressBack()
        compose.onNodeWithTag("chat-input").assertTextContains("PHONE_NAV_DRAFT")
        val container = compose.container()
        val session = requireNotNull(container.chatService.screen.value.openSessionId)
        assertEquals(
            false,
            container.pluginService
                .sessionRows(session, "bundled-plugin:mobile-use")
                .single()
                .selected,
        )
    }

    @Test fun phoneSettingsSaveReturnsToSourceWithoutSelectingThePlugin() {
        compose.resetDeterministicUiState()
        check(compose.activity.packageName.endsWith(".asrvalidation"))
        savePhoneSettingsViaUi()
    }

    @Test fun systemAccessibilityReturnWithoutGrantKeepsOriginalDraftAndSession() = verifySystemReturn(grant = false)

    @Test fun systemAccessibilityGrantCompletesSelectionForOriginalDraftAndSession() = verifySystemReturn(grant = true)

    @Test fun revokeValidationServiceThroughSystemSettings() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phoneSystemReturn") == "revoke")
        val app = compose.activity.applicationContext
        val component = accessibilityComponents(app).single()
        val automation =
            InstrumentationRegistry.getInstrumentation().getUiAutomation(
                UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES,
            )
        val driver = AccessibilityGrantSettingsDriver(app, automation, component)
        if (DeviceAccess.accessibilityEnabled(app, component)) {
            app.startActivity(DeviceAccess.accessibilitySettingsIntent(component))
            driver.changeFromSettings(enable = false)
            driver.returnToApp()
        }
        compose.waitUntil(15_000) { !DeviceAccess.accessibilityConnected(app, component) }
        assertEquals(false, DeviceAccess.accessibilityEnabled(app, component))
    }

    private fun verifySystemReturn(grant: Boolean) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("phoneSystemReturn") == if (grant) "grant" else "back")
        val app = compose.activity.applicationContext
        check(app.packageName == "com.hilex.agent.pro.asrvalidation")
        val component = accessibilityComponents(app).single()
        val automation =
            InstrumentationRegistry.getInstrumentation().getUiAutomation(
                UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES,
            )
        check(!DeviceAccess.accessibilityEnabled(app, component)) { "Start with the validation service disabled" }
        compose.resetDeterministicUiState()
        savePhoneSettingsViaUi()
        compose.navigateTo("sessions")
        val container = compose.container()
        val session = requireNotNull(container.chatService.screen.value.openSessionId)
        val draft = "Return to $session"
        val plugin = "bundled-plugin:mobile-use"

        fun selected() = plugin in container.pluginService.catalog.selected(session)
        assertEquals(false, selected())
        compose.onNodeWithTag("chat-input").performTextInput(draft)
        openSystemSettingsFromDraft()
        val settings =
            requireNotNull(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).resolveActivity(app.packageManager))
        awaitForeground(automation, settings.packageName, 15_000L)
        if (grant) {
            val settingsDriver = AccessibilityGrantSettingsDriver(app, automation, component)
            settingsDriver.changeFromSettings(enable = true)
            settingsDriver.returnToApp()
        } else {
            assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        }
        awaitForeground(automation, app.packageName, 15_000L)
        assertEquals(grant, DeviceAccess.accessibilityEnabled(app, component))
        val expectedStatus = if (grant) R.string.device_access_authorized else R.string.permissions_not_granted
        val status = hasTestTag("permission-accessibility-status") and hasText(app.getString(expectedStatus))
        compose.waitUntil(15_000) { compose.onAllNodes(status).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("permission-accessibility-status").assertTextContains(app.getString(expectedStatus))
        assertEquals(false, selected())
        compose.onNodeWithTag("navigate-back").performClick()
        if (grant) {
            compose.waitUntil(15_000) { selected() }
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("mobile-use-dialog").fetchSemanticsNodes().isEmpty() }
        } else {
            awaitPhoneDialog()
            compose.onNodeWithText(app.getString(R.string.mobile_use_go_authorize)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(com.hilex.ui.shared.R.string.common_cancel)).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("mobile-use-dialog").fetchSemanticsNodes().isEmpty() }
        }
        compose.onNodeWithTag("chat-input").assertTextContains(draft)
        assertEquals(session, container.chatService.screen.value.openSessionId)
        assertEquals(grant, selected())
        assertTrue(
            container.chatService.screen.value.messages
                .isEmpty(),
        )
    }

    private fun openSystemSettingsFromDraft() {
        Espresso.closeSoftKeyboard()
        compose.onNodeWithTag("phone-task-prepare").performScrollTo().performClick()
        awaitPhoneDialog(60_000)
        compose.onNodeWithText(compose.activity.getString(R.string.plugin_setup_mobile_backend)).assertIsDisplayed()
        compose.onNodeWithTag("mobile-use-dialog-confirm").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("permission-accessibility").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("permission-accessibility").performScrollTo().performClick()
    }

    private fun awaitForeground(
        automation: UiAutomation,
        expected: String,
        timeout: Long,
    ) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < deadline) {
            val root = automation.rootInActiveWindow
            val pkg = root?.packageName?.toString()
            root?.recycle()
            if (pkg == expected) return
            SystemClock.sleep(100)
        }
        error("Timed out waiting for $expected in foreground")
    }

    private fun savePhoneSettingsViaUi() {
        compose.navigateTo("extensions")
        compose.onNodeWithTag("bundled-plugin-mobile-use").performScrollTo().performClick()
        compose.onNodeWithTag("mobile-use-plugin-settings").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            compose
                .onAllNodesWithText(compose.activity.getString(R.string.tasks_commands_loading))
                .fetchSemanticsNodes()
                .isEmpty()
        }
        compose.onNodeWithTag("mobile-use-save-settings").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("mobile-use-global-settings").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("screen-extensions").assertIsDisplayed()
    }

    private fun awaitPhoneDialog(timeoutMillis: Long = 10_000) {
        compose.waitUntil(timeoutMillis) {
            compose
                .onAllNodesWithTag("mobile-use-dialog-confirm")
                .fetchSemanticsNodes()
                .singleOrNull()
                ?.config
                ?.contains(SemanticsProperties.Disabled) == false
        }
    }
}
