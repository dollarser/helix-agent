package com.hilex.app.plugin

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.AppContainer
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.selectBrowserForTest
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.feature.browser.BrowserViewOwner
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class BrowserSearchPreferenceDeviceTest {
    @Test
    fun persistedDefaultAndExplicitOverrideNavigateToBoundEngine() =
        runBlocking {
            val c = ApplicationProvider.getApplicationContext<HelixApplication>().appContainer
            val session = UUID.randomUUID().toString()
            val turn = UUID.randomUUID().toString()
            val saved = c.browser.storage.loadPreferences()
            c.storage.sessions.create(session, "Browser search preference", null, null, 0)
            try {
                c.selectBrowserForTest(session)
                c.sessionPermissionEdit.saveSessionConfig(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    System.currentTimeMillis(),
                )
                c.storage.turns.start(turn, session, 0)
                c.chatService.openSession(session)
                c.browser.storage.savePreferences(saved.copy(searchEngineId = "baidu"))
                c.browser.sessionReady.await()
                verifyOfflineNavigation(c, session, turn)
            } finally {
                c.browser.storage.savePreferences(saved)
                c.toolPipeline.endTurn(turn)
                c.chatService.closeSession()
                c.storage.sessions.archive(session, System.currentTimeMillis())
            }
        }

    private fun verifyOfflineNavigation(
        c: AppContainer,
        session: String,
        turn: String,
    ) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var offline: BrowserViewOwner
            scenario.onActivity {
                offline = BrowserViewOwner(it, blockNetworkLoads = true)
                c.browser.attach(offline)
            }
            try {
                val query = JSONObject().put("query", "a & b")
                val default = search(c, turn, query, "baidu", "https://www.baidu.com/s?wd=a+%26+b")
                val explicit =
                    search(
                        c,
                        turn,
                        query.put("engine", "bing"),
                        "bing",
                        "https://www.bing.com/search?q=a+%26+b",
                    )
                scenario.onActivity {
                    for ((id, target) in listOf(default, explicit)) {
                        val tab = requireNotNull(c.browser.tab(id))
                        assertEquals(session, tab.originSessionId)
                        assertEquals(target, tab.url)
                        assertTrue(requireNotNull(c.browser.hostView(id)).settings.blockNetworkLoads)
                    }
                }
                assertEquals(
                    "baidu",
                    c.browser.storage
                        .loadPreferences()
                        .searchEngineId,
                )
            } finally {
                scenario.onActivity {
                    val owned =
                        c.browser.state.value.tabs
                            .filter { it.originSessionId == session }
                    owned.forEach { tab -> c.browser.closeTab(tab.id) }
                    c.browser.detach(offline)
                }
            }
        }
    }

    private fun search(
        c: AppContainer,
        turn: String,
        args: JSONObject,
        engine: String,
        target: String,
    ): Pair<String, String> {
        val callId = UUID.randomUUID().toString()
        val outcome =
            c.toolExecution.dispatchToolCall(callId, turn, "browser_search", args.toString(), mode = AgentMode.ACT)
        assertTrue(outcome.toString(), outcome is ToolDispatchOutcome.Succeeded)
        val receipt = JSONObject((outcome as ToolDispatchOutcome.Succeeded).result.payload)
        val stored =
            c.storage.toolCalls
                .listByTurn(turn)
                .single { it.callId == callId }
        assertEquals(engine, JSONObject(stored.argsJson).getString("engine"))
        assertEquals(engine, receipt.getString("engine"))
        assertEquals(target, receipt.getString("url"))
        assertEquals("started", receipt.getString("status"))
        return receipt.getString("tabId") to target
    }
}
