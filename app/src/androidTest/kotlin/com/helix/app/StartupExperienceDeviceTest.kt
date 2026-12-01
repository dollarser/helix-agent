package com.helix.app

import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.core.storage.PreviewDatabaseResetRequired
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Real Compose flow without replacing the daily emulator's database or granting system access. */
class StartupExperienceDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun noticeAppearsDuringPreflightAndReadinessDoesNotInterruptReview() {
        val state = mutableStateOf<AppStartupState>(AppStartupState.Loading)
        val step = mutableStateOf(StartupOnboarding.NOTICE)
        compose.setContent {
            StartupExperience(
                state.value,
                step.value,
                true,
                { step.value = StartupOnboarding.PERMISSIONS },
                { step.value = StartupOnboarding.COMPLETE },
                { Text("fixture shell") },
                {},
                {},
                {},
            )
        }
        compose.onNodeWithTag("first-launch-notice").assertIsDisplayed()
        compose.runOnIdle { state.value = AppStartupState.Ready }
        compose.onNodeWithTag("first-launch-notice").assertIsDisplayed()
        compose.onNodeWithTag("first-launch-continue").performScrollTo().performClick()
        compose.onNodeWithTag("startup-permissions").assertIsDisplayed()
        compose.onNodeWithText("fixture shell").assertDoesNotExist()
        compose.onNodeWithTag("startup-permissions-continue").performClick()
        compose.onNodeWithText("fixture shell").assertIsDisplayed()
        compose.onNodeWithTag("startup-clear-data").assertDoesNotExist()
    }

    @Test fun clearAllNeedsFreshConfirmationAfterCancellationOrRefusal() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var calls = 0
        var resets = 0
        val request = PreviewDatabaseResetRequired { resets++ }
        compose.setContent {
            AppStartupScreen(AppStartupState.ResetRequired(request), { it.confirm() }, {}, clearAppData = {
                when (++calls) {
                    1 -> false
                    2 -> throw SecurityException("fixture refusal")
                    else -> true
                }
            })
        }
        val clear = compose.onNodeWithTag("startup-clear-data")
        val confirm = compose.onNodeWithTag("startup-clear-confirm")
        clear.performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.startup_clear_scope)).assertIsDisplayed()
        compose.onNodeWithTag("startup-clear-cancel").performClick()
        confirm.assertDoesNotExist()
        assertEquals(0, calls)
        repeat(2) {
            clear.performScrollTo().performClick()
            confirm.performClick()
            compose
                .onNodeWithText(
                    context.getString(R.string.startup_clear_refused),
                ).performScrollTo()
                .assertIsDisplayed()
            assertEquals(it + 1, calls)
        }
        clear.performScrollTo().performClick()
        confirm.performClick()
        clear.assertIsNotEnabled()
        compose
            .onNodeWithText(
                context.getString(R.string.startup_clear_requested),
            ).performScrollTo()
            .assertIsDisplayed()
        assertEquals(3, calls)
        assertEquals(0, resets)
    }

    @Test fun permissionReviewWaitsForPreflightAndResetConfirmationRemainsSeparate() {
        var reset = 0
        val request = PreviewDatabaseResetRequired { reset++ }
        val state = mutableStateOf<AppStartupState>(AppStartupState.Loading)
        compose.setContent {
            StartupExperience(
                state.value,
                StartupOnboarding.PERMISSIONS,
                true,
                {},
                {},
                { Text("fixture shell") },
                { it.confirm() },
                {},
                {},
            )
        }
        compose.onNodeWithTag("startup-permissions").assertDoesNotExist()
        compose.runOnIdle { state.value = AppStartupState.ResetRequired(request) }
        compose.onNodeWithTag("preview-reset-confirm").assertIsDisplayed()
        compose.onNodeWithTag("startup-clear-data").assertExists()
        assertEquals(0, reset)
        compose.onNodeWithTag("preview-reset-confirm").performScrollTo().performClick()
        assertEquals(1, reset)
        compose.runOnIdle { state.value = AppStartupState.Initializing }
        compose.onNodeWithTag("startup-permissions").assertIsDisplayed()
        compose.runOnIdle { state.value = AppStartupState.Failed }
        compose.onNodeWithTag("startup-permissions").assertDoesNotExist()
        compose.onNodeWithTag("app-startup").assertIsDisplayed()
        compose.onNodeWithTag("startup-clear-data").assertDoesNotExist()
        compose.runOnIdle { state.value = AppStartupState.RestoreFailed }
        compose.onNodeWithTag("startup-clear-data").assertDoesNotExist()
    }
}
