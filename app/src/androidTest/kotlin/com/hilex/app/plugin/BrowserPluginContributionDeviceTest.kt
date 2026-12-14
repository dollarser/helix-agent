package com.hilex.app.plugin

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.AppContainer
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.core.model.AgentMode
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.extensions.plugin.PluginComponentState
import com.hilex.extensions.plugin.executionContext
import com.hilex.extensions.plugin.preferredTools
import com.hilex.tools.framework.ToolOrigin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class BrowserPluginContributionDeviceTest {
    @Test
    @Suppress("LongMethod") // Keep the original Dispatcher turn and owned Activity together.
    fun scopedTabsAndWaitExecuteThroughDispatcherAndStopAfterRevocation() =
        runBlocking {
            val c = ApplicationProvider.getApplicationContext<HelixApplication>().appContainer
            val session = UUID.randomUUID().toString()
            val turn = UUID.randomUUID().toString()
            val plugin = c.pluginService.list().single { it.native?.pluginId == "browser" }
            c.storage.sessions.create(session, "Observation dispatcher fixture", null, null, 0)
            c.sessionPermissionEdit.saveSessionConfig(
                session,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                System.currentTimeMillis(),
            )
            c.pluginService.selectFromUser(session, plugin.id, true)
            c.storage.turns.start(turn, session, 0)
            c.chatService.openSession(session)
            var tab: String? = null
            try {
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity {
                        val page = "<h1>Ready fixture</h1>" + "<button>Same</button>".repeat(80)
                        tab = c.browser.openTab("data:text/html," + android.net.Uri.encode(page), session).tabId
                    }
                    val id = requireNotNull(tab)
                    awaitLoaded(scenario, c, id)

                    suspend fun dispatch(
                        name: String,
                        arguments: String,
                    ) = c.toolExecution.dispatchToolCall(
                        UUID.randomUUID().toString(),
                        turn,
                        name,
                        arguments,
                        mode = AgentMode.ACT,
                    )
                    val tabs = dispatch("browser_tabs", "{}")
                    assertTrue(tabs.toString(), tabs is ToolDispatchOutcome.Succeeded)
                    assertTrue(tabs.toString().contains(id))
                    val snapshot = dispatch("browser_snapshot", """{"tabId":"$id"}""")
                    assertTrue(snapshot.toString(), snapshot is ToolDispatchOutcome.Succeeded)
                    assertTrue(snapshot.toString().contains("\"urlTruncated\":true"))
                    assertTrue(snapshot.toString().contains("\"view\":\"full\""))
                    val text = dispatch("browser_snapshot", """{"tabId":"$id","view":"text"}""")
                    assertTrue(text.toString(), text is ToolDispatchOutcome.Succeeded)
                    assertTrue(text.toString().contains("\"view\":\"text\""))
                    assertTrue(text.toString().contains("Ready fixture"))
                    assertFalse(text.toString().contains("\"nodes\":"))
                    val arguments =
                        """{"tabId":"$id","query":"Ready fixture","condition":"PRESENT",""" +
                            """"timeoutMillis":500}"""
                    val found = dispatch("browser_wait", arguments)
                    assertTrue(found.toString(), found is ToolDispatchOutcome.Succeeded)
                    assertTrue(found.toString().contains("SATISFIED"))
                    val absent = dispatch("browser_wait", arguments.replace("Ready fixture", "Missing fixture"))
                    assertTrue(absent.toString(), absent is ToolDispatchOutcome.Succeeded)
                    assertTrue(absent.toString().contains("TIMED_OUT"))
                    for (direction in listOf("forward", "back")) {
                        val history = dispatch("browser_history", """{"tabId":"$id","direction":"$direction"}""")
                        assertTrue(history.toString(), history is ToolDispatchOutcome.Succeeded)
                        if (direction == "forward") {
                            assertTrue(history.toString(), history.toString().contains("no-change"))
                            assertTrue(history.toString(), history.toString().contains("\"urlTruncated\":true"))
                        }
                    }
                    val longHost = List(4) { "a".repeat(60) }.joinToString(".") + ".invalid"
                    val origin = "https://$longHost"
                    val target = "$origin/fixture?filter=" + "a".repeat(8_000)
                    scenario.onActivity { requireNotNull(c.browser.hostView(id)).settings.blockNetworkLoads = true }
                    val moved = dispatch("browser_navigate", """{"tabId":"$id","url":"$target"}""")
                    assertTrue(moved.toString(), moved is ToolDispatchOutcome.Succeeded)
                    val receipt = (moved as ToolDispatchOutcome.Succeeded).result
                    assertFalse(receipt.truncated)
                    assertTrue(receipt.payload.contains("\"originTruncated\":true"))
                    assertTrue(receipt.payload.contains("\"urlTruncated\":true"))
                    assertEquals(target.take(2048), org.json.JSONObject(receipt.payload).getString("url"))
                    scenario.onActivity { assertEquals(target, c.browser.tab(id)?.url) }
                    c.pluginService.selectFromUser(session, plugin.id, false)
                    val denied = dispatch("browser_wait", arguments)
                    assertTrue(denied.toString(), denied is ToolDispatchOutcome.Denied)
                    assertEquals(DispatchOutcomeCode.TOOL_DISABLED, (denied as ToolDispatchOutcome.Denied).code)
                    scenario.onActivity { c.browser.closeTab(id) }
                    tab = null
                }
            } finally {
                tab?.let { id ->
                    androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
                        c.browser.closeTab(id)
                    }
                }
                c.toolPipeline.endTurn(turn)
                c.chatService.closeSession()
                c.storage.sessions.archive(session, System.currentTimeMillis())
            }
        }

    @Test
    @Suppress("LongMethod") // One owned Activity journey keeps selection/default and manual-tab assertions together.
    fun sessionSelectionRevocationKeepsManualTabsAndUserDefaults() {
        val c = ApplicationProvider.getApplicationContext<HelixApplication>().appContainer
        val plugin = c.pluginService.list().single { it.native?.pluginId == "browser" }
        val bindings =
            c.toolPipeline.registry
                .snapshot()
                .filter {
                    it.descriptor.name.value
                        .startsWith("browser_")
                }
        assertEquals(18, bindings.size)
        assertTrue(bindings.any { it.descriptor.name.value == "browser_history" })
        assertFalse(bindings.any { it.descriptor.name.value == "browser_extract_text" })
        assertTrue(bindings.any { it.descriptor.name.value == "browser_search" })
        assertTrue(bindings.all { it.descriptor.origin == ToolOrigin.PluginOrigin("browser", "1", "browser") })
        val previous = c.pluginService.catalog.defaultSelected(plugin.id)
        val first = UUID.randomUUID().toString()
        c.storage.sessions.create(first, "Browser contribution fixture", null, null, 0)
        assertEquals(previous, plugin.id in c.pluginService.catalog.selected(first))
        c.pluginService.selectFromUser(first, plugin.id, false)
        c.sessionPermissionEdit.saveSessionConfig(
            first,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            System.currentTimeMillis(),
        )
        var next: String? = null
        var tabId: String? = null
        try {
            assertNull(c.pluginRegistry.executionContext(bindings.first().descriptor, first))
            assertTrue(c.pluginRegistry.preferredTools(first).none { it.startsWith("browser_") })
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    tabId = c.browser.openTab("data:text/html,<html><body>Manual fixture</body></html>").tabId
                }
                val id = requireNotNull(tabId)
                var originalView: android.webkit.WebView? = null
                scenario.onActivity { originalView = c.browser.hostView(id) }
                awaitLoaded(scenario, c, id)
                dispatchSnapshot(c, first, id, selected = false)
                c.pluginService.selectFromUser(first, plugin.id, true)
                assertTrue("browser_search" in c.pluginRegistry.preferredTools(first))
                assertEquals(previous, c.pluginService.catalog.defaultSelected(plugin.id))
                dispatchSnapshot(c, first, id, selected = true)
                c.pluginService.selectFromUser(first, plugin.id, false)
                assertNull(c.pluginRegistry.executionContext(bindings.first().descriptor, first))
                assertFalse(c.toolPipeline.disabledToolFilter!!.invoke(first, bindings.first().descriptor))
                dispatchSnapshot(c, first, id, selected = false)
                scenario.onActivity {
                    assertNotNull(c.browser.tab(id))
                    assertSame(originalView, c.browser.hostView(id))
                    c.browser.navigate(id, "data:text/html,<html><body>Still manual</body></html>")
                }
                c.pluginService.selectFromUser(first, plugin.id, true)
                assertNotNull(c.pluginRegistry.executionContext(bindings.first().descriptor, first))
                c.pluginService.setDefaultFromUser(plugin.id, false)
                c.pluginRegistry.repair("browser")
                val created = UUID.randomUUID().toString()
                c.storage.sessions.create(created, "Browser default fixture", null, null, 0)
                next = created
                assertNull(c.pluginRegistry.executionContext(bindings.first().descriptor, created))
                assertNotNull(c.pluginRegistry.executionContext(bindings.first().descriptor, first))
                scenario.onActivity { c.browser.closeTab(id) }
                tabId = null
            }
            assertFalse(c.browser.hostAvailable())
            val readiness = c.pluginService.componentReadiness(plugin, first)
            assertTrue(readiness.components.any { it.state == PluginComponentState.HOST_UNAVAILABLE })
            // Selecting a capability without an Activity does not create an Activity or WebView.
            c.pluginService.selectFromUser(first, plugin.id, false)
            c.pluginService.selectFromUser(first, plugin.id, true)
            assertFalse(c.browser.hostAvailable())
        } finally {
            c.pluginService.setDefaultFromUser(plugin.id, previous)
            next?.let { c.storage.sessions.archive(it, System.currentTimeMillis()) }
            c.storage.sessions.archive(first, System.currentTimeMillis())
            tabId?.let { id ->
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    c.browser.closeTab(id)
                }
            }
        }
    }

    private fun dispatchSnapshot(
        c: AppContainer,
        sessionId: String,
        tabId: String,
        selected: Boolean,
    ) = runBlocking {
        val turn = UUID.randomUUID().toString()
        c.storage.turns.start(turn, sessionId, 0)
        c.chatService.openSession(sessionId)
        try {
            val result =
                c.toolExecution.dispatchToolCall(
                    UUID.randomUUID().toString(),
                    turn,
                    "browser_snapshot",
                    """{"tabId":"$tabId"}""",
                    mode = AgentMode.ACT,
                )
            if (selected) {
                assertTrue(result.toString(), result is ToolDispatchOutcome.Succeeded)
                assertTrue(result.toString().contains("Manual fixture"))
            } else {
                assertTrue(result.toString(), result is ToolDispatchOutcome.Denied)
                assertEquals(DispatchOutcomeCode.TOOL_DISABLED, (result as ToolDispatchOutcome.Denied).code)
            }
        } finally {
            c.toolPipeline.endTurn(turn)
            c.chatService.closeSession()
        }
    }

    private fun awaitLoaded(
        scenario: ActivityScenario<MainActivity>,
        c: AppContainer,
        tabId: String,
    ) {
        var loaded = false
        val deadline = android.os.SystemClock.elapsedRealtime() + 10000
        while (!loaded && android.os.SystemClock.elapsedRealtime() < deadline) {
            scenario.onActivity { loaded = c.browser.tab(tabId)?.isLoading == false }
            if (!loaded) android.os.SystemClock.sleep(50)
        }
        assertTrue("Synthetic browser page did not load", loaded)
    }
}
