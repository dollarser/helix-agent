package com.hilex.app.eval

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.filters.SdkSuppress
import com.hilex.app.R
import com.hilex.app.automation.CrossAppPreviewHost
import com.hilex.app.ui.LocalizedComposeActivity
import com.hilex.app.ui.SessionDisplayPreview
import com.hilex.feature.conversation.presentation.DisplayExecutionState
import com.hilex.feature.conversation.presentation.DisplayExecutionUi
import org.junit.After
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test

class SessionDisplayPreviewDeviceTest {
    private val first = DisplayExecutionUi("one", "first", DisplayExecutionState.ACTIVE, generation = 1)
    private val second = first.copy(sessionId = "two")
    private var session by mutableStateOf<String?>(first.sessionId)
    private val released = first.copy(turnId = "old", state = DisplayExecutionState.RELEASED)
    private var displays by mutableStateOf(listOf(first, second, released))
    private var inSettings by mutableStateOf(false)

    @get:Rule val compose =
        createAndroidComposeRule<LocalizedComposeActivity>().also {
            LocalizedComposeActivity.content = {
                MaterialTheme {
                    Box(Modifier.fillMaxSize()) {
                        if (inSettings) {
                            TextButton(onClick = { inSettings = false }) { Text("Back to chat") }
                        } else {
                            TextButton(onClick = { inSettings = true }) { Text("Open settings") }
                        }
                        SessionDisplayPreview(session, displays)
                    }
                }
            }
        }

    @After fun cleanup() {
        LocalizedComposeActivity.content = {}
    }

    @SdkSuppress(minSdkVersion = 31)
    @Test
    fun dismissingMissingOverlayGrantKeepsThePreviewInApp() {
        assumeFalse("Requires no authorized overlay owner", CrossAppPreviewHost.available(compose.activity))
        val viewport = compose.onNodeWithTag("background-preview-viewport")
        viewport.performTouchInput { click() }
        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithTag("background-preview-float").performClick()
        val rationale = compose.onNodeWithText(compose.activity.getString(R.string.background_preview_float_permission))
        rationale.assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.permissions_system_settings)).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(android.R.string.cancel)).performClick()
        rationale.assertDoesNotExist()
        viewport.assertIsDisplayed()
    }

    @Test fun pageChangesKeepTheSamePreviewAndSessionChangesSelectOnlyItsOwnActiveDisplay() {
        val viewport = compose.onNodeWithTag("background-preview-viewport")
        val reopen = compose.onNodeWithTag("background-preview-reopen")
        viewport.assertIsDisplayed()
        compose.onNodeWithText("Open settings").performClick()
        compose.onNodeWithText("Back to chat").assertIsDisplayed()
        viewport.performTouchInput { click() }
        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithTag("background-preview-hide").performClick()
        compose.onNodeWithText("Back to chat").performClick()
        compose.onNodeWithText("Open settings").assertIsDisplayed()
        reopen.assertIsDisplayed()
        viewport.assertDoesNotExist()

        // A delayed older active record must not replace the hidden, newer display.
        compose.runOnIdle { displays = listOf(first, first.copy(turnId = "older", generation = 0), second) }
        reopen.assertIsDisplayed()
        // Both sessions use the same turn and generation: session identity must disambiguate them.
        compose.runOnIdle { session = second.sessionId }
        reopen.assertDoesNotExist()
        viewport.assertIsDisplayed()
        compose.runOnIdle { displays = listOf(first, second.copy(state = DisplayExecutionState.RELEASED)) }
        viewport.assertDoesNotExist()
        reopen.assertDoesNotExist()
        compose.runOnIdle { session = first.sessionId }
        viewport.assertIsDisplayed()
        compose.runOnIdle { session = null }
        viewport.assertDoesNotExist()
        reopen.assertDoesNotExist()
    }
}
