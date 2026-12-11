package com.hilex.app.eval

import android.accessibilityservice.AccessibilityService
import android.app.UiAutomation
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.R
import com.hilex.app.ui.container
import com.hilex.app.ui.navigateTo
import com.hilex.app.ui.resetDeterministicUiState
import com.hilex.feature.conversation.presentation.DisplayExecutionState
import com.hilex.feature.conversation.presentation.DisplayExecutionUi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class MainActivityDisplayPreviewDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun previewStaysOnBrowserAndClosesWhenNewConversationIsSelected() {
        compose.resetDeterministicUiState()
        val chat = compose.container().chatService
        val display =
            DisplayExecutionUi(requireNotNull(chat.screen.value.openSessionId), "fixture", DisplayExecutionState.ACTIVE)
        try {
            chat.publishDisplayExecution(display)
            awaitViewport()
            compose.navigateTo("browser")
            compose.onNodeWithTag("screen-browser").assertIsDisplayed()
            compose.onNodeWithTag("background-preview-viewport").assertIsDisplayed()
            compose.navigateTo("sessions")
            compose.onNodeWithTag("chat-new-session").performClick()
            compose.waitUntil(10_000) { chat.screen.value.openSessionId != display.sessionId }
            compose.onNodeWithTag("background-preview-viewport").assertDoesNotExist()
        } finally {
            chat.publishDisplayExecution(display.copy(state = DisplayExecutionState.RELEASED))
        }
    }

    @SdkSuppress(minSdkVersion = 31)
    @Test
    fun explicitPinSurvivesHomeForegroundAndClosesOnDisplayRelease() {
        compose.resetDeterministicUiState()
        assumeTrue("Requires SYSTEM_ALERT_WINDOW", Settings.canDrawOverlays(compose.activity))
        runPinnedJourney(accessibilityOnly = false)
    }

    @SdkSuppress(minSdkVersion = 31)
    @Test
    fun accessibilityOwnerPinsWithoutSystemOverlayGrant() {
        compose.resetDeterministicUiState()
        assumeTrue("Requires no SYSTEM_ALERT_WINDOW grant", !Settings.canDrawOverlays(compose.activity))
        OwnedAccessibilityBackend(compose.activity.application as HelixApplication).use { backend ->
            runBlocking { backend.connectAccessibilityOnly() }
            runPinnedJourney(accessibilityOnly = true)
        }
    }

    private fun runPinnedJourney(accessibilityOnly: Boolean) {
        val activity = compose.activity
        val automation =
            InstrumentationRegistry.getInstrumentation().getUiAutomation(
                UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES,
            )
        val title = activity.getString(R.string.background_preview_title)
        val chat = compose.container().chatService
        val display =
            DisplayExecutionUi(
                requireNotNull(chat.screen.value.openSessionId),
                "pin-fixture",
                DisplayExecutionState.ACTIVE,
            )
        val destination =
            if (accessibilityOnly) {
                Intent(
                    Settings.ACTION_SETTINGS,
                )
            } else {
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            }
        val foregroundPackage = requireNotNull(destination.resolveActivity(activity.packageManager)).packageName
        var opened = false
        val type = if (accessibilityOnly) "ACCESSIBILITY_OVERLAY" else "APPLICATION_OVERLAY"

        fun window() = previewWindow(automation, title, activity.packageName, type)
        try {
            chat.publishDisplayExecution(display)
            awaitViewport()
            compose.onNodeWithTag("background-preview-viewport").performTouchInput { click() }
            compose.mainClock.advanceTimeBy(400)
            compose.onNodeWithTag("background-preview-float").performClick()
            awaitSystem { window()?.contains("isVisible=true") == true }
            activity.startActivity(destination)
            opened = true
            awaitSystem {
                automation.rootInActiveWindow?.packageName == foregroundPackage &&
                    window()?.contains("isVisible=true") == true
            }
            if (accessibilityOnly) {
                assertTrue(!Settings.canDrawOverlays(activity))
            } else {
                verifyDesktopPreviewPinch(automation, ::window)
                assertTrue(automation.rootInActiveWindow?.packageName == foregroundPackage)
            }
            chat.publishDisplayExecution(display.copy(state = DisplayExecutionState.RELEASED))
            awaitSystem { window() == null }
        } finally {
            chat.publishDisplayExecution(display.copy(state = DisplayExecutionState.RELEASED))
            if (opened && accessibilityOnly) automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        }
    }

    // Secure overlays are not necessarily exposed in UiAutomation.windows. WindowManager
    // independently identifies the attached surface, owner, actual window type and visibility.
    private fun previewWindow(
        automation: UiAutomation,
        title: String,
        owner: String,
        type: String,
    ): String? {
        val dump =
            ParcelFileDescriptor
                .AutoCloseInputStream(automation.executeShellCommand("dumpsys window windows"))
                .bufferedReader()
                .use { it.readText() }
        return dump.split(Regex("(?m)^  Window #")).singleOrNull {
            it.lineSequence().first().endsWith(" $title}:") && "package=$owner " in it && "ty=$type " in it
        }
    }

    private fun awaitViewport() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("background-preview-viewport").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitSystem(check: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (!check() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
        assertTrue(check())
    }
}
