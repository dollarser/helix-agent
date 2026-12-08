package com.hilex.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.MainActivity
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FirstLaunchPermissionsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun screenshot(name: String) {
        val instrumentation =
            androidx.test.platform.app.InstrumentationRegistry
                .getInstrumentation()
        composeRule.waitForIdle()
        instrumentation.waitForIdleSync()
        instrumentation.uiAutomation.waitForIdle(350, 5_000)
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        val target = java.io.File(instrumentation.targetContext.filesDir, "validation/startup-ui/$name.png")
        target.parentFile?.mkdirs()
        try {
            target.outputStream().use { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun permissionReviewCanBeSkippedAndStaysDismissed() {
        // Re-arm the fresh-install state (the flag persists in SharedPreferences
        // across instrumented runs).
        composeRule.container().firstLaunch.reset()
        composeRule.runOnUiThread { composeRule.activity.recreate() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("startup-permissions").assertIsDisplayed()
        screenshot("permissions")
        composeRule.runOnUiThread { composeRule.activity.recreate() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("startup-permissions").assertIsDisplayed()
        composeRule.onNodeWithTag("startup-permissions-continue").performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("screen-sessions").fetchSemanticsNodes().isNotEmpty()
        }
        // Dismissed: the shell is shown and the completion persisted.
        composeRule.onNodeWithTag("screen-sessions").assertIsDisplayed()
        assertTrue(composeRule.container().firstLaunch.completed)

        // A new activity (e.g. rotation / relaunch) does not re-show the permission review.
        composeRule.runOnUiThread { composeRule.activity.recreate() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("startup-permissions").assertDoesNotExist()
        composeRule.onNodeWithTag("screen-sessions").assertIsDisplayed()
    }
}
