package com.hilex.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.BuildConfig
import com.hilex.app.R
import com.hilex.app.update.AppRelease
import com.hilex.app.update.DailyUpdateCheck
import com.hilex.app.update.MODELSCOPE_PROJECT
import com.hilex.app.update.UpdateCheck
import com.hilex.app.update.UpdateCheckException
import com.hilex.app.update.UpdateFailure
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

class AppUpdateDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun checksAndOpensDownloadOnlyOnSeparateUserActions() {
        var checks = 0
        val downloads = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                UpdateCheckEntry(1, check = {
                    checks++
                    UpdateCheck.Available(release())
                }) {
                    downloads += it
                    true
                }
            }
        }
        compose.runOnIdle {
            assertEquals(0, checks)
            assertEquals(0, downloads.size)
        }
        compose.onNodeWithTag("about-check-update").performClick()
        compose.onNodeWithTag("update-download").assertIsDisplayed()
        compose.onNodeWithText("Pro", substring = true).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.update_version_code_warning)).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, checks)
            assertEquals(0, downloads.size)
        }
        compose.onNodeWithTag("update-download").performClick()
        compose.runOnIdle { assertEquals(listOf(release().apkUrl), downloads) }
    }

    @Test fun missingManifestAndNoCompatibleReleaseUseTheNoUpdateDialog() {
        var checks = 0
        compose.setContent {
            UpdateCheckEntry(1, check = {
                if (++checks == 1) throw UpdateCheckException(UpdateFailure.NOT_PUBLISHED)
                UpdateCheck.NoCompatibleRelease
            }) { error("No download expected") }
        }
        repeat(2) {
            compose.onNodeWithTag("about-check-update").performClick()
            compose.onNodeWithText(context.getString(R.string.update_none)).assertIsDisplayed()
            compose.onNodeWithTag("update-retry").assertDoesNotExist()
            compose.onNodeWithTag("update-download").assertDoesNotExist()
            compose.onNodeWithTag("update-close").performClick()
        }
    }

    @Test fun offlineFailureCanRetryAndBrowserFailureRemainsVisible() {
        var checks = 0
        compose.setContent {
            MaterialTheme {
                UpdateCheckEntry(1, check = {
                    if (++checks == 1) throw UpdateCheckException(UpdateFailure.NETWORK)
                    UpdateCheck.Available(release())
                }) { false }
            }
        }
        compose.onNodeWithTag("about-check-update").performClick()
        compose.onNodeWithText(context.getString(R.string.update_network_failed)).assertIsDisplayed()
        compose.onNodeWithTag("update-retry").performClick()
        compose.onNodeWithTag("update-download").performClick()
        compose.onNodeWithText(context.getString(R.string.update_open_failed)).assertIsDisplayed()
        compose.onNodeWithTag("update-close").performClick()
        compose.onNodeWithTag("update-result").assertDoesNotExist()
    }

    @Test fun dismissedRequestCannotReopenDialogOrReplaceANewerResult() {
        val pending = CompletableDeferred<UpdateCheck>()
        var count = 0
        compose.setContent {
            MaterialTheme {
                UpdateCheckEntry(1, check = { if (++count == 1) pending.await() else UpdateCheck.Current }) {
                    error("No download expected")
                }
            }
        }
        compose.onNodeWithTag("about-check-update").performClick()
        compose.onNodeWithTag("update-close").performClick()
        compose.onNodeWithTag("about-check-update").performClick()
        compose.runOnIdle { pending.complete(UpdateCheck.Available(release())) }
        compose.onNodeWithText(context.getString(R.string.update_none)).assertIsDisplayed()
        compose.onNodeWithTag("update-download").assertDoesNotExist()
    }

    @Test fun foregroundEntryPromptsForCompatibleUpdateAndHotResumeChecksOnlyOnNewDay() {
        val owner =
            object : LifecycleOwner {
                override val lifecycle = LifecycleRegistry.createUnsafe(this)
            }
        val file = File.createTempFile("daily-update", ".day", context.cacheDir)
        val day =
            java.util.concurrent.atomic
                .AtomicReference(LocalDate.of(2026, 12, 1))
        val daily = DailyUpdateCheck(file, day::get)
        val checks = AtomicInteger()
        val opened = mutableListOf<String>()
        try {
            compose.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    UpdateCheckEntry(1, daily = daily, check = {
                        checks.incrementAndGet()
                        UpdateCheck.Available(release())
                    }) { opened.add(it) }
                }
            }

            fun move(state: Lifecycle.State) = compose.runOnIdle { owner.lifecycle.currentState = state }

            fun awaitPrompt() =
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("update-download").fetchSemanticsNodes().isNotEmpty()
                }
            compose.runOnIdle { assertEquals(0, checks.get()) }
            move(Lifecycle.State.RESUMED)
            awaitPrompt()
            compose
                .onNodeWithText(
                    context.getString(R.string.update_available, release().versionName),
                ).assertIsDisplayed()
            compose.runOnIdle { assertEquals(emptyList<String>(), opened) }
            compose.onNodeWithTag("update-details").performClick()
            compose.runOnIdle {
                assertEquals(
                    listOf("https://github.com/${BuildConfig.PUBLIC_GITHUB_REPOSITORY}/releases/tag/v0.1.1"),
                    opened,
                )
            }
            compose.onNodeWithTag("update-download").performClick()
            compose.runOnIdle { assertEquals(release().apkUrl, opened.last()) }
            compose.onNodeWithTag("update-close").performClick()
            move(Lifecycle.State.STARTED)
            move(Lifecycle.State.RESUMED)
            compose.onNodeWithTag("update-result").assertDoesNotExist()
            move(Lifecycle.State.STARTED)
            day.set(day.get().plusDays(1))
            move(Lifecycle.State.RESUMED)
            awaitPrompt()
            compose.runOnIdle { assertEquals(2, checks.get()) }
        } finally {
            compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.DESTROYED }
            file.delete()
        }
    }

    private fun release() =
        AppRelease(
            "0.1.1",
            1,
            "com.hilex.agent.pro",
            listOf("arm64-v8a"),
            "$MODELSCOPE_PROJECT/resolve/master/releases/v0.1.1/helix.apk",
            "a".repeat(64),
            100,
        )
}
