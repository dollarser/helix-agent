package com.hilex.app.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test

class LocalLoadingFeedbackDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun feedbackFollowsOnlyTheCurrentPendingRead() {
        val request = mutableStateOf(1)
        val pending = mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            if (showLocalLoading(pending.value, request.value)) Text("loading")
        }
        val feedback = compose.onNodeWithText("loading")
        compose.mainClock.advanceTimeBy(300)
        feedback.assertDoesNotExist()
        compose.runOnIdle { request.value++ }
        compose.mainClock.advanceTimeBy(300)
        feedback.assertDoesNotExist()
        compose.mainClock.advanceTimeBy(300)
        feedback.assertExists()
        compose.runOnIdle { pending.value = false }
        compose.mainClock.advanceTimeByFrame()
        feedback.assertDoesNotExist()
    }
}
