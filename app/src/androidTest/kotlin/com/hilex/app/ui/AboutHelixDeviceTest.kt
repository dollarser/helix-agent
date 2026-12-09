package com.hilex.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.hilex.app.BuildConfig
import com.hilex.app.update.AppRelease
import com.hilex.app.update.MODELSCOPE_PROJECT
import com.hilex.app.update.UpdateCheck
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
            UpdateCheckEntry(1, check = { UpdateCheck.Current }, content = {
                AboutHelixContent(latestRelease = {
                    attempts++
                    if (attempts ==
                        1
                    ) {
                        null
                    } else {
                        AppRelease("1.0.0", 1, "com.hilex.agent", listOf("x86_64"), apk, "a".repeat(64), 100)
                    }
                }) { url ->
                    opened += url
                    url != AboutHelixLink.PROJECT.url
                }
            }, openUrl = { error("Unexpected update link") })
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
        compose.onNodeWithTag("about-link-error").assertIsDisplayed()
        compose.onNodeWithTag("about-download").performClick()
        compose.onNodeWithTag("about-link-error").assertDoesNotExist()
        compose.onNodeWithTag("about-check-update").performClick()
        compose.onNodeWithTag("update-close").performClick()
        compose.onNodeWithTag("about-feedback").performClick()
        val project = "https://github.com/${BuildConfig.PUBLIC_GITHUB_REPOSITORY}"
        compose.runOnIdle { assertEquals(listOf(project, apk, "$project/issues"), opened) }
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
