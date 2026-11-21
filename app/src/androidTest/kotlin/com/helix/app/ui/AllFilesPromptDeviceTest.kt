package com.helix.app.ui

import android.os.Build
import android.os.Environment
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.app.allfiles.AllFilesModule
import com.helix.ui.shared.HelixTheme
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Renders the actual Advanced screen; never presses a grant button or changes OS permissions. */
class AllFilesPromptDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun concisePermissionCopyKeepsTheBoundaryAndDoesNotRequestPermission() {
        assumeTrue(AllFilesModule.AVAILABLE)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val before = Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()
        AllFilesModule.init(context)
        compose.setContent { HelixTheme { AllFilesModule.render() } }
        val description = context.resources.getIdentifier("allfiles_description", "string", context.packageName)
        compose
            .onNodeWithTag("allfiles-explanation")
            .assertIsDisplayed()
            .assertTextEquals(context.getString(description))
        assertEquals(before, Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager())
        compose.waitForIdle()
        android.os.SystemClock.sleep(400)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            context.cacheDir.resolve("advanced-permission-copy.png").outputStream().use {
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }
}
