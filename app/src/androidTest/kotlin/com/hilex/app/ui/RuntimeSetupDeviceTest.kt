package com.hilex.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.hilex.app.MainActivity
import com.hilex.app.R
import com.hilex.app.proot.ProotToolModule
import com.hilex.app.test.PrivateRepairWindow
import org.junit.Rule
import org.junit.Test

class RuntimeSetupDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun runtimeAvailabilityComesFromChannelWithoutModeSelectionOrInstallation() {
        compose.resetDeterministicUiState()
        compose.navigateTo(SETUP_CAPABILITIES_ROUTE)
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            compose.onAllNodesWithTag("capability-files").fetchSemanticsNodes().isNotEmpty()
        }
        val list = compose.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("screen-capabilities")))
        list.performScrollToNode(hasTestTag("capability-runtime"))
        compose.onNodeWithTag("capability-runtime").performClick()
        compose.onNodeWithTag("runtime-enable-advanced").assertDoesNotExist()
        compose.onNodeWithTag("settings-risk-dialog").assertDoesNotExist()
        if (ProotToolModule.AVAILABLE) {
            list.performScrollToNode(hasTestTag("capability-runtime-open"))
            compose.onNodeWithTag("capability-runtime-open").performClick()
            PrivateRepairWindow.backToCaller(compose.activityRule.scenario)
            compose.onNodeWithTag("capability-runtime-open").assertIsDisplayed()
        } else {
            compose.onNodeWithTag("capability-runtime-open").assertDoesNotExist()
            compose
                .onNodeWithTag("capability-runtime-status", useUnmergedTree = true)
                .assertTextEquals(compose.activity.getString(R.string.cap_status_unavailable))
        }
    }
}
