package com.hilex.app.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.hilex.feature.browser.BrowserController
import com.hilex.feature.browser.BrowserTab
import com.hilex.feature.browser.BrowserTabController
import com.hilex.feature.browser.BrowserViewOwner
import com.hilex.feature.browser.ui.BrowserScreen
import com.hilex.feature.browser.ui.BrowserTabSwitcher
import com.hilex.feature.browser.ui.BrowserTopBar
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BrowserRedesignUiDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun loadingProgressKeepsViewportAtTheSamePosition() {
        val tab = mutableStateOf(BrowserTab("page", url = "https://example.test/"))
        compose.setContent {
            MaterialTheme {
                BrowserTopBar(tab.value, tab.value.url, {}, {}, {}, {}, {}, Modifier.testTag("bar"))
            }
        }
        val bar = compose.onNodeWithTag("bar")
        val bottom = bar.getUnclippedBoundsInRoot().bottom
        for (loading in listOf(true, false)) {
            compose.runOnIdle { tab.value = tab.value.copy(isLoading = loading, progress = 50) }
            compose.waitForIdle()
            assertEquals(bottom, bar.getUnclippedBoundsInRoot().bottom)
        }
    }

    @Test
    fun tabSearchMatchesTitleOrUrlAndBulkCloseRequiresConfirmation() {
        val tabs =
            listOf(
                BrowserTab("docs", url = "https://manual.example/guide", title = "Guide"),
                BrowserTab("news", url = "https://news.example/weather", title = "Weather"),
            )
        var closes = 0
        compose.setContent {
            MaterialTheme {
                BrowserTabSwitcher(
                    BrowserTabController.State(tabs, selectedId = "docs"),
                    onSelectTab = {},
                    onCloseTab = {},
                    onNewTab = {},
                    onCloseAllTabs = { closes++ },
                    onDismiss = {},
                )
            }
        }
        val search = compose.onNodeWithTag("browser-tab-search")
        search.performTextInput("WEATHER")
        compose.onNodeWithTag("browser-tab-news").assertIsDisplayed()
        compose.onNodeWithTag("browser-tab-docs").assertDoesNotExist()
        search.performTextClearance()
        search.performTextInput("manual.example")
        compose.onNodeWithTag("browser-tab-docs").assertIsDisplayed()
        compose.onNodeWithTag("browser-tab-news").assertDoesNotExist()
        search.performTextClearance()
        search.performTextInput("no match")
        compose.onNodeWithTag("browser-tab-empty").assertIsDisplayed()
        compose.onNodeWithTag("browser-tab-close-all").performClick()
        compose.onNodeWithTag("browser-tab-cancel-close-all").performClick()
        compose.runOnIdle { assertEquals(0, closes) }
        compose.onNodeWithTag("browser-tab-close-all").performClick()
        compose.onNodeWithTag("browser-tab-confirm-close-all").performClick()
        compose.runOnIdle { assertEquals(1, closes) }
    }

    @Test fun taskPageReturnsOriginalSessionAndRequiresExplicitReopenAfterOwnerReplacement() {
        val context = browserTestContext()
        lateinit var controller: BrowserController
        lateinit var owner: BrowserViewOwner
        lateinit var activity: android.app.Activity
        var returned: String? = null
        compose.runOnUiThread { controller = BrowserController(context) }
        runBlocking { controller.sessionReady.await() }
        compose.setContent {
            activity = androidx.compose.ui.platform.LocalContext.current as android.app.Activity
            androidx.compose.runtime.DisposableEffect(Unit) {
                owner = BrowserViewOwner(activity)
                controller.attach(owner)
                onDispose {
                    controller.detach(owner)
                    owner.destroy()
                }
            }
            MaterialTheme { BrowserScreen(controller) { returned = it } }
        }
        lateinit var task: String
        compose.runOnUiThread {
            task = controller.openTab("data:text/html,<body>synthetic-task</body>", "original-session").tabId
        }
        compose.onNodeWithTag("browser-origin-session").performClick()
        compose.runOnIdle { assertEquals("original-session", returned) }
        compose.runOnUiThread {
            controller.detach(owner)
            owner.destroy()
            owner = BrowserViewOwner(activity)
            controller.attach(owner)
            assertNull(controller.hostView(task))
        }
        compose.onNodeWithTag("browser-reopen-page").assertIsDisplayed()
        compose.runOnIdle { assertNull(controller.hostView(task)) }
        val generation = controller.tab(task)!!.navigationGeneration
        compose.onNodeWithTag("browser-reopen-page").performClick()
        // Compose idle does not await WebView's asynchronous page-commit callback.
        compose.waitUntil(10_000) {
            controller.state.value.tabs
                .single { it.id == task }
                .navigationGeneration > generation
        }
        compose.runOnIdle {
            assertNotNull(controller.hostView(task))
            assertTrue(controller.tab(task)!!.navigationGeneration > generation)
            assertEquals("original-session", controller.tab(task)!!.originSessionId)
        }
    }

    @Test
    fun downloadsMenuOpensTheActualEmptyList() {
        val context = browserTestContext()
        lateinit var controller: BrowserController
        compose.runOnUiThread { controller = BrowserController(context) }
        runBlocking { controller.sessionReady.await() }
        compose.setContent { MaterialTheme { BrowserScreen(controller) } }
        compose.onNodeWithTag("browser-menu").performClick()
        compose
            .onNodeWithText(
                context.getString(com.hilex.feature.browser.R.string.browser_menu_downloads),
            ).performClick()
        compose
            .onNodeWithText(context.getString(com.hilex.feature.browser.R.string.browser_downloads_empty))
            .assertIsDisplayed()
    }

    @Test
    fun undoCloseOpensARegularPageWithANewTabIdentity() {
        val context = browserTestContext()
        lateinit var controller: BrowserController
        compose.runOnUiThread { controller = BrowserController(context) }
        runBlocking { controller.sessionReady.await() }
        compose.setContent {
            val activity = androidx.compose.ui.platform.LocalContext.current as android.app.Activity
            androidx.compose.runtime.DisposableEffect(Unit) {
                val owner = BrowserViewOwner(activity)
                controller.attach(owner)
                onDispose {
                    controller.detach(owner)
                    owner.destroy()
                }
            }
            MaterialTheme { BrowserScreen(controller) }
        }
        compose.onNodeWithTag("browser-tabs").assertIsDisplayed()
        val address = "http://127.0.0.1:9/recent-page"
        lateinit var original: String
        compose.runOnUiThread { original = controller.openTab(address).tabId }
        compose.onNodeWithTag("browser-tabs").performClick()
        compose.onNodeWithTag("browser-tab-close-$original").performClick()
        compose.onNodeWithTag("browser-tab-recent").assertIsDisplayed()
        compose.onNodeWithTag("browser-tab-undo").performClick()
        compose.runOnIdle {
            val reopened = checkNotNull(controller.state.value.selectedTab)
            assertEquals(address, reopened.url)
            assertTrue(original != reopened.id)
            assertNull(reopened.originSessionId)
        }
        compose.onNodeWithTag("browser-tabs").performClick()
        compose.onNodeWithTag("browser-tab-recent").assertDoesNotExist()
    }

    @Test
    fun fullTabSwitcherDisablesNormalAndNoHistoryCreation() {
        val context = browserTestContext()
        lateinit var controller: BrowserController
        compose.runOnUiThread {
            controller = BrowserController(context)
        }
        runBlocking { controller.sessionReady.await() }
        compose.runOnUiThread {
            repeat(8) { controller.newTab() }
        }
        lateinit var noHistoryLabel: String
        compose.setContent {
            noHistoryLabel =
                androidx.compose.ui.res
                    .stringResource(com.hilex.feature.browser.R.string.browser_tab_incognito)
            MaterialTheme { BrowserScreen(controller) }
        }
        compose.onNodeWithTag("browser-tabs").performClick()
        compose.onNodeWithTag("browser-tab-limit").assertIsDisplayed()
        compose.onNodeWithTag("browser-tab-new").assertIsNotEnabled()
        compose.onNodeWithTag("browser-tab-new-no-history").assertIsNotEnabled().assertIsDisplayed()
        compose.onNodeWithText(compose.runOnIdle { noHistoryLabel }, substring = true).assertIsDisplayed()
    }
}
