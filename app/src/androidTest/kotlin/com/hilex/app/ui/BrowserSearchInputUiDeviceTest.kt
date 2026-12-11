package com.hilex.app.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.export.SessionExportFixture
import com.hilex.feature.browser.BrowserController
import com.hilex.feature.browser.BrowserTabController
import com.hilex.feature.browser.BrowserViewOwner
import com.hilex.feature.browser.DownloadRequest
import com.hilex.feature.browser.DownloadStatus
import com.hilex.feature.browser.ui.BrowserScreen
import com.hilex.tools.browser.SearchEngines
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Exercises the home entry and the actual IME without modifying the daily browser's storage. */
class BrowserSearchInputUiDeviceTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var controller: BrowserController
    private lateinit var activity: Activity
    private lateinit var tabId: String
    private var exited = false

    @Test
    fun homeSearchKeepsFocusInPlaceAndImeSubmitsTypedQuery() {
        launchBrowser()
        compose.onNodeWithTag("browser-home-go").assertIsNotEnabled()
        val search = compose.onNodeWithTag("browser-home-search")
        search.performClick().assertIsFocused()
        compose.onNodeWithTag("browser-url-field").assertIsNotFocused()
        awaitKeyboard(true)
        // Digits commit directly with either Latin or pinyin IME.
        InstrumentationRegistry.getInstrumentation().sendStringSync("12345")
        search.assertTextEquals("12345")
        search.performTextInput(" 中文")
        search.assertTextEquals("12345 中文")
        val address = compose.onNodeWithTag("browser-url-field")
        address.performClick().performTextInput("other draft")
        address.assertTextEquals("other draft")
        search.assertTextEquals("12345 中文")
        search.performClick().performImeAction()
        awaitUrl("https://www.bing.com/search?q=12345+%E4%B8%AD%E6%96%87")
        search.assertDoesNotExist()
        awaitKeyboard(false)
        Espresso.pressBack()
        compose.runOnIdle { org.junit.Assert.assertTrue(exited) }
        awaitUrl("https://www.bing.com/search?q=12345+%E4%B8%AD%E6%96%87")
    }

    @Test
    fun whitespaceImeSubmissionKeepsCurrentPage() {
        launchBrowser()
        compose.onNodeWithTag("browser-home-search").performClick()
        val address = compose.onNodeWithTag("browser-home-search")
        address.performTextInput("   ")
        address.performImeAction()
        awaitUrl(BrowserTabController.ABOUT_BLANK)
        address.assertIsFocused()
    }

    @Test
    fun engineSwitchKeepsDraftAndMenuBackCancelsWithoutSearching() {
        launchBrowser()
        compose.onNodeWithTag("browser-search-engine").performClick()
        compose.onNodeWithTag("browser-search-engine-duckduckgo").performClick()
        compose.waitUntil(5_000) { controller.preferences.value.searchEngineId == "duckduckgo" }
        compose.onNodeWithTag("browser-home-search").performClick()
        compose.onNodeWithTag("browser-home-search").performTextInput("draft query")
        awaitKeyboard(true)
        Espresso.pressBack()
        awaitKeyboard(false)
        compose.onNodeWithTag("browser-home-search").assertTextEquals("draft query")
        awaitUrl(BrowserTabController.ABOUT_BLANK)
        compose.onNodeWithTag("browser-search-engine").performClick()
        Espresso.pressBack()
        compose.runOnIdle { assertEquals("duckduckgo", controller.preferences.value.searchEngineId) }
        compose.onNodeWithTag("browser-home-search").assertTextEquals("draft query")
        awaitUrl(BrowserTabController.ABOUT_BLANK)
        compose.onNodeWithTag("browser-home-search").performClick()
        awaitKeyboard(true)
        compose.onNodeWithTag("browser-home-go").performClick()
        awaitUrl("https://duckduckgo.com/?q=draft+query")
        awaitKeyboard(false)
    }

    @Test
    fun addressBarPaddingAcceptsFocusAndClearDoesNotNavigate() {
        launchBrowser()
        compose.onNodeWithTag("browser-url-field").performTouchInput {
            click(Offset(width / 2f, 2f))
        }
        compose.onNodeWithTag("browser-url-field").assertIsFocused()
        awaitKeyboard(true)
        compose.onNodeWithTag("browser-url-field").performTextInput("cancelled query")
        compose.onNodeWithTag("browser-url-field").performTextClearance()
        compose.onNodeWithTag("browser-go").assertIsNotEnabled()
        compose.onNodeWithTag("browser-home-go").assertIsNotEnabled()
        Espresso.pressBack()
        awaitKeyboard(false)
        awaitUrl(BrowserTabController.ABOUT_BLANK)
        compose.onNodeWithTag("browser-home-search").performClick()
        awaitKeyboard(true)
    }

    @Test
    fun homepageSuggestionsStayBelowTheFocusedField() {
        launchBrowser()
        val url = "https://fixture.invalid/guide"
        compose.runOnUiThread { controller.addBookmark("Fixture manual", url) }
        compose.waitUntil(5_000) { controller.bookmarks.value.any { it.url == url } }
        val search = compose.onNodeWithTag("browser-home-search")
        search.performClick()
        awaitKeyboard(true)
        val address = compose.onNodeWithTag("browser-url-field")
        address.performClick().performTextInput("unrelated")
        search.performClick()
        val before = search.fetchSemanticsNode().boundsInRoot.top
        search.performTextInput("fixture")
        address.performClick()
        compose.onNodeWithText("Fixture manual").assertDoesNotExist()
        search.performClick()
        val suggestion = compose.onNodeWithText("Fixture manual")
        assertEquals(before, search.fetchSemanticsNode().boundsInRoot.top, 1f)
        org.junit.Assert.assertTrue(
            suggestion.fetchSemanticsNode().boundsInRoot.top >= search.fetchSemanticsNode().boundsInRoot.bottom,
        )
        suggestion.performClick()
        awaitUrl(url)
        awaitKeyboard(false)
    }

    @Test
    fun downloadQueueStaysInScrollablePanel() {
        launchBrowser()
        compose.runOnIdle {
            repeat(12) { index ->
                controller.requestDownload(
                    DownloadRequest("https://fixture.invalid/$index.txt", "$index.txt", "text/plain", 16),
                )
            }
        }
        val queue = controller.downloads.value
        assertEquals(12, queue.size)
        val shortcut = compose.onNodeWithTag("browser-downloads-shortcut")
        compose.onNodeWithTag("browser-download-${queue.first().id}").assertDoesNotExist()
        shortcut.performClick()
        compose.onNodeWithTag("browser-downloads-list").performScrollToIndex(queue.lastIndex)
        compose.onNodeWithTag("browser-download-save-${queue.last().id}").assertExists()
        Espresso.pressBack()
        shortcut.assertExists()
        compose.onNodeWithTag("browser-downloads-list").assertDoesNotExist()
    }

    @Test
    fun failedDownloadCanCancelThePickerThenRetryIntoAChosenDocument() {
        launchBrowser()
        SessionExportFixture().use { documents ->
            ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 15_000
                val response =
                    FutureTask {
                        replyToDownload(server, "503 Service Unavailable", "")
                        replyToDownload(server, "200 OK", "Recovered download")
                    }
                thread(isDaemon = true, name = "download-retry-fixture") { response.run() }
                val failedDocument = documents.create("normal")
                val retryDocument = documents.create("normal")
                compose.runOnIdle {
                    controller.requestDownload(
                        DownloadRequest(
                            "http://127.0.0.1:${server.localPort}/sample.txt",
                            "sample.txt",
                            "text/plain",
                            -1,
                        ),
                    )
                }
                val id =
                    queuedDownload.id
                compose.onNodeWithTag("browser-downloads-shortcut").performClick()
                downloadPicker(
                    "browser-download-save-$id",
                    Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(failedDocument)),
                )
                compose.waitUntil(10_000) {
                    queuedDownload.status == DownloadStatus.FAILED
                }
                val retryTag = "browser-download-retry-$id"
                downloadPicker(retryTag, Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null))
                assertEquals(
                    DownloadStatus.FAILED,
                    queuedDownload.status,
                )
                downloadPicker(
                    retryTag,
                    Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(retryDocument)),
                )
                compose.waitUntil(10_000) {
                    queuedDownload.status == DownloadStatus.SAVED
                }
                response.get(5, TimeUnit.SECONDS)
                assertEquals("", documents.read(failedDocument))
                assertEquals("Recovered download", documents.read(retryDocument))
                assertEquals(
                    null,
                    queuedDownload.detail,
                )
                compose.onNodeWithTag(retryTag).assertDoesNotExist()
            }
        }
    }

    private val queuedDownload get() = controller.downloads.value.single()

    private fun downloadPicker(
        tag: String,
        result: Instrumentation.ActivityResult,
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val filter =
            IntentFilter(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                addDataType("*/*")
            }
        val monitor = instrumentation.addMonitor(filter, result, true)
        try {
            compose.onNodeWithTag(tag).performClick()
            compose.waitForIdle()
            assertEquals(1, monitor.hits)
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun replyToDownload(
        server: ServerSocket,
        status: String,
        body: String,
    ) {
        server.accept().use { socket ->
            socket.soTimeout = 5_000
            val input = socket.getInputStream().bufferedReader()
            check(input.readLine().startsWith("GET /sample.txt "))
            while (!input.readLine().isNullOrEmpty()) Unit
            socket.getOutputStream().write(
                "HTTP/1.1 $status\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray(),
            )
        }
    }

    private fun launchBrowser() {
        val context = browserTestContext()
        compose.runOnUiThread { controller = BrowserController(context) }
        runBlocking { controller.sessionReady.await() }
        compose.setContent {
            activity = LocalContext.current as Activity
            DisposableEffect(Unit) {
                val owner = BrowserViewOwner(activity)
                controller.attach(owner)
                tabId = controller.openTab(BrowserTabController.ABOUT_BLANK).tabId
                // Assert generated search URLs locally; no external search engine is contacted.
                checkNotNull(controller.hostView(tabId)).settings.blockNetworkLoads = true
                onDispose {
                    controller.detach(owner)
                    owner.destroy()
                }
            }
            MaterialTheme { BrowserScreen(controller, onExitBrowser = { exited = true }) }
        }
        compose.runOnUiThread { controller.setSearchEngine(SearchEngines.BING.id) }
        compose.waitUntil(5_000) { controller.preferences.value.searchEngineId == SearchEngines.BING.id }
        compose.waitUntil(5_000) { controller.tab(tabId)?.isLoading == false }
    }

    private fun awaitUrl(expected: String) {
        compose.waitUntil(5_000) { controller.tab(tabId)?.url == expected }
    }

    private fun awaitKeyboard(visible: Boolean) {
        compose.waitUntil(5_000) {
            var actual = false
            compose.runOnUiThread {
                actual =
                    ViewCompat
                        .getRootWindowInsets(
                            activity.window.decorView,
                        )?.isVisible(WindowInsetsCompat.Type.ime()) ==
                    true
            }
            actual == visible
        }
    }
}
