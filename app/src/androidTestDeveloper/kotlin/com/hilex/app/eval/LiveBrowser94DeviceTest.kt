package com.hilex.app.eval

import android.os.Bundle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.AppContainer
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.search.WebSearchSettings
import com.hilex.app.selectBrowserForTest
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.workspace.memory.MemoryScope
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Run serially on a clean synthetic test profile. Each goal has its own normal product session. */
class LiveBrowser94DeviceTest {
    @Test fun form() = runGoal(Browser94Goal.FORM)

    @Test fun observation() = runGoal(Browser94Goal.OBSERVATION)

    @Test fun attachment() = runGoal(Browser94Goal.ATTACHMENT)

    @Test fun searchWithoutCredentials() = runGoal(Browser94Goal.NO_KEY, selectBrowser = false)

    @Test fun hostedSearch() = runGoal(Browser94Goal.HOSTED, selectBrowser = false)

    @Test fun browserSearch() = runGoal(Browser94Goal.SEARCH)

    @Test fun navigation() = runGoal(Browser94Goal.NAVIGATION)

    @Test fun download() = runGoal(Browser94Goal.DOWNLOAD)

    @Test fun readablePage() = runGoal(Browser94Goal.READ)

    @Test fun readablePageDefaultSession() = runGoal(Browser94Goal.READ, selectBrowser = false)

    @Test fun rawResponse() = runGoal(Browser94Goal.RAW)

    private fun runGoal(
        goal: Browser94Goal,
        selectBrowser: Boolean = true,
    ): Unit =
        runBlocking {
            val args = InstrumentationRegistry.getArguments()
            assumeTrue("Requires a dedicated synthetic profile", args.getString("liveBrowser94") == "true")
            assumeTrue(
                "Public HTTPS cases are opt-in",
                !goal.publicNetwork || args.getString("browser94Public") == "true",
            )
            assumeTrue(goal != Browser94Goal.HOSTED || args.getString("hostedSearch94") == "true")
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            val c = app.awaitAppContainer()
            val search = WebSearchSettings.create(app, c.storage.secrets)
            check(!search.enabled && !search.nativeOpenAiEnabled) {
                "FIXTURE: disable external and native search on the test profile"
            }
            check(
                c.storage.turns
                    .listActive()
                    .isEmpty() && c.memory?.list(MemoryScope.Global).isNullOrEmpty(),
            ) {
                "FIXTURE: requires an idle profile without global memory"
            }
            val browser = c.pluginService.list().single { it.native?.pluginId == "browser" }
            val previous = c.pluginService.catalog.defaultSelected(browser.id)
            val native = search.nativeOpenAiEnabled
            try {
                if (!selectBrowser && previous) c.pluginService.setDefaultFromUser(browser.id, false)
                if (goal == Browser94Goal.HOSTED) search.saveNativeOpenAi(true)
                runSession(c, app, goal, selectBrowser)
            } finally {
                try {
                    if (goal == Browser94Goal.HOSTED) search.saveNativeOpenAi(native)
                } finally {
                    if (!selectBrowser && previous) c.pluginService.setDefaultFromUser(browser.id, previous)
                }
            }
        }

    private suspend fun runSession(
        c: AppContainer,
        app: HelixApplication,
        goal: Browser94Goal,
        selectBrowser: Boolean,
    ) {
        val provider = builtInEvaluationProvider()
        ActivityScenario.launch(MainActivity::class.java).use {
            withTimeout(20_000) {
                c.browser.sessionReady.await()
                while (!c.browser.hostAvailable()) delay(100)
            }
            val initial = c.browser.state.value
            check(initial.tabs.all { tab -> tab.url == "about:blank" }) { "FIXTURE: nonempty browser profile" }
            val session = c.chatService.createSession("Browser94 $goal", provider, BuiltInModel.MODEL_ID)
            evidence94("session=$session")
            val page = LiveBrowser94Page(c, session, File(app.filesDir, "workspaces/app"))
            val evidence = LiveBrowser94Evidence(c, session, goal, page)
            try {
                configure(c, session, selectBrowser)
                val prompt = page.prepare(goal)
                evidence.observe()
                val request = ChatSubmission(session, 0, UUID.randomUUID().toString(), prompt)
                val outcome = SyntheticModelSubmission(session) {}.submit(c, request).outcome
                check(
                    outcome is ChatSubmissionOutcome.Accepted,
                ) { "FIXTURE: submission ${outcome.javaClass.simpleName}" }
                val last = awaitOutcome(c, session, outcome.turnId)
                evidence.score(last)
            } finally {
                finishOwnedCase(c.storage, c.chatService, session, {}, evidence::report) { stopped ->
                    try {
                        evidence.restore()
                        if (stopped) page.clean(initial.selectedId, initial.isHomeVisible)
                    } finally {
                        c.storage.sessions.archive(session, System.currentTimeMillis())
                        c.chatService.closeSession()
                    }
                }
            }
        }
    }

    private suspend fun configure(
        c: AppContainer,
        session: String,
        selectBrowser: Boolean,
    ) {
        if (selectBrowser) c.selectBrowserForTest(session)
        val browser = c.pluginService.list().single { it.native?.pluginId == "browser" }
        check((browser.id in c.pluginService.catalog.effectiveSelected(session)) == selectBrowser)
        c.sessionPermissionEdit.saveSessionConfig(
            session,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            System.currentTimeMillis(),
        )
        configureOwnedModelSession(c.storage, c.chatService, session, AgentMode.ACT)
        check(
            c.storage.sessionPermissionConfigs
                .forSession(session)
                ?.mode == SessionPermissionMode.FULL_ACCESS,
        )
    }

    private suspend fun awaitOutcome(
        c: AppContainer,
        session: String,
        first: String,
    ): String {
        var current = first
        while (true) {
            val turn = awaitModelTurnOutcome(c.storage, current)
            if (turn.state == "COMPLETED") return current
            check(turn.state == "INTERRUPTED" && turn.errorCode == "RECOVERY_INSPECTION_FINISHED") {
                "Browser94 turn ${turn.state} ${turn.errorCode}"
            }
            // Observe product-admitted inspection only. Never replay an interrupted action.
            while (c.storage.turns
                    .listBySession(session)
                    .last()
                    .id == current
            ) {
                delay(200)
            }
            current =
                c.storage.turns
                    .listBySession(session)
                    .last()
                    .id
        }
    }
}

internal enum class Browser94Goal(
    val publicNetwork: Boolean,
    vararg val targets: String,
) {
    FORM(false, "browser_type", "browser_click", "browser_select", "browser_press", "browser_submit"),
    OBSERVATION(
        false,
        "browser_tabs",
        "browser_snapshot",
        "browser_find",
        "browser_wait",
        "browser_scroll",
        "browser_screenshot",
    ),
    ATTACHMENT(false, "browser_upload"),
    NO_KEY(false, "web_search"),
    HOSTED(true),
    SEARCH(true, "browser_search"),
    NAVIGATION(true, "browser_open", "browser_navigate", "browser_reload", "browser_history"),
    DOWNLOAD(true, "browser_download"),
    READ(true, "web_fetch"),
    RAW(true, "http_fetch"),
}

internal fun browser94Status(message: String) {
    InstrumentationRegistry.getInstrumentation().sendStatus(
        0,
        Bundle().apply { putString("stream", "LIVE_BROWSER94 $message\n") },
    )
}
