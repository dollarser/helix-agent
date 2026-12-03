package com.helix.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.helix.app.update.AppRelease
import com.helix.app.update.MODELSCOPE_PROJECT
import com.helix.app.update.UpdateCheck
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AboutHelixDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun developerLinksOpenOnlyOnUserActionAndBrowserFailureIsVisible() {
        val opened = mutableListOf<String>()
        val apk = "$MODELSCOPE_PROJECT/resolve/master/releases/v1.0.0/fixture.apk"
        var attempts = 0
        compose.setContent {
            UpdateCheckEntry(check = {
                attempts++
                if (attempts == 1) {
                    UpdateCheck.NoCompatibleRelease
                } else {
                    UpdateCheck.Available(
                        AppRelease("1.0.0", 1, "com.hilex.agent", listOf("x86_64"), apk, "a".repeat(64), 100),
                    )
                }
            }, content = {
                AboutHelixContent { url ->
                    opened += url
                    url != AboutHelixLink.PROJECT.url
                }
            }, openUrl = { opened.add(it) })
        }
        compose.runOnIdle {
            assertEquals(0, attempts)
            assertEquals(emptyList<String>(), opened)
        }
        compose.onNodeWithTag("about-author").assertDoesNotExist()
        compose.onNodeWithTag("about-updates").assertDoesNotExist()
        compose.onNodeWithTag("about-project").performClick()
        compose.onNodeWithTag("about-link-error").assertIsDisplayed()
        compose.onNodeWithTag("about-download").performClick()
        compose.onNodeWithTag("update-download").assertDoesNotExist()
        compose.onNodeWithTag("update-close").performClick()
        compose.onNodeWithTag("about-download").performClick()
        compose.onNodeWithTag("update-download").performClick()
        compose.onNodeWithTag("update-close").performClick()
        compose.onNodeWithTag("about-check-update").performClick()
        compose.onNodeWithTag("update-close").performClick()
        compose.onNodeWithTag("about-feedback").performClick()
        compose.runOnIdle { assertEquals(listOf(AboutHelixLink.PROJECT.url, apk, AboutHelixLink.FEEDBACK.url), opened) }
    }

    @Test fun settingsHasAnAboutEntryWithoutOpeningLinksAutomatically() {
        compose.setContent {
            MaterialTheme {
                AppUpdateHost(automatic = false) { SettingsScreen(accountEntry = {}, speechSettings = {}) }
            }
        }
        AboutHelixLink.entries.forEach { link ->
            compose.onNodeWithTag(link.tag).performScrollTo().assertIsDisplayed()
        }
    }
}
