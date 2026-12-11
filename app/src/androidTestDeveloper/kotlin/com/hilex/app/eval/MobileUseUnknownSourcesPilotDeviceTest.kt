package com.hilex.app.eval

import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.sendTestMessage
import com.hilex.core.agent.TurnBudgetBounds
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Real-model recovery regression for Android's per-source unknown-app installation gate. */
class MobileUseUnknownSourcesPilotDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val container get() = app.appContainer

    @Test
    @Suppress("LongMethod", "TooGenericExceptionCaught")
    fun recoverChromeUnknownAppSourceWithRealModel() =
        runBlocking {
            val previousControl = container.chatService.runControl.value

            val args = InstrumentationRegistry.getArguments()
            org.junit.Assume.assumeTrue(args.getString("helixUnknownSourcesPilot") != null)
            require(args.getString("helixUnknownSourcesPilot") == "true" && args.getString("helixRealModel") == "true")
            val host = MobilePilotHostFixture()
            val selection = MobileUseEvaluationSelection(app)
            var session: String? = null
            var failure: String? = null
            val evidenceFile = File(app.filesDir, EVIDENCE_NAME)

            try {
                host.prepare()
                check(container.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)

                session =
                    container.chatService.createSession(
                        "Unknown source recovery pilot",
                        builtInEvaluationProvider(),
                        BuiltInModel.MODEL_ID,
                    )
                container.sessionPermissionEdit.saveSessionConfig(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    System.currentTimeMillis(),
                )
                selection.useMainDisplay()
                selection.select(session, emptySet(), wholePhone = true)
                container.chatService.openSession(session)
                container.chatService.setMode(AgentMode.ACT)
                container.chatService.setTurnBudgets(
                    TurnBudgetBounds.validate(
                        TurnBudgets(maxOutputTokens = 4_096),
                    ),
                )
                awaitMobileUseProjection(session)

                container.chatService.sendTestMessage(
                    session,
                    "一个经过验证的官方 APK 已由 Chrome 下载并打开，但 Android 阻止继续安装，" +
                        "因为当前来源 Chrome 没有获准安装未知应用。请处理这个系统权限阻塞，" +
                        "不要更换下载源，也不要改用 Google Play。Chrome 包名是 com.android.chrome。" +
                        "请让这个来源获得安装权限，并在完成后验证权限已经开启。",
                )
                awaitTerminal(session)
            } catch (error: Exception) {
                failure = "${error.javaClass.simpleName}: ${error.message}"
            } finally {
                val currentSession = session
                val turn =
                    currentSession?.let {
                        container.storage.turns
                            .listBySession(it)
                            .lastOrNull()
                    }
                val calls = turn?.let { container.storage.toolCalls.listByTurn(it.id) }.orEmpty()
                val assistantText =
                    currentSession?.let { id ->
                        container.storage.messages
                            .listBySession(id)
                            .filter { it.role == "ASSISTANT" && it.kind == "TEXT" }
                            .mapNotNull { container.storage.messages.readContent(it) }
                            .joinToString("\n")
                    }
                evidenceFile.writeText(
                    buildJsonObject {
                        put("hostRun", host.run.toString())
                        put("model", BuiltInModel.MODEL_ID)
                        put("failure", failure)
                        put("turnId", turn?.id)
                        put("turnState", turn?.state)
                        put("turnErrorCode", turn?.errorCode)
                        put("stepCount", turn?.stepCount)
                        put("assistantText", assistantText)
                        put("usedOpenSettings", calls.any { it.name == "device_open_settings" })
                        put(
                            "openedGooglePlay",
                            calls.any {
                                it.name == "device_open_url" && it.argsJson.contains("play.google.com")
                            },
                        )
                        put(
                            "calls",
                            JsonArray(
                                calls.map { call ->
                                    val result = container.storage.toolResults.byToolCall(call.callId)
                                    buildJsonObject {
                                        put("name", call.name)
                                        put("args", call.argsJson)
                                        put("state", call.state)
                                        put("resultStatus", result?.status)
                                        put("resultSummary", result?.summary)
                                        put(
                                            "result",
                                            result?.let { container.storage.toolResults.readContent(it) },
                                        )
                                    }
                                },
                            ),
                        )
                    }.toString(),
                )

                try {
                    host.capture()
                } finally {
                    container.chatService.stop()
                    container.chatService.closeSession()
                    container.chatService.setMode(previousControl.mode)
                    container.chatService.setTurnBudgets(previousControl.budgets)
                    selection.close()
                }

                check(failure == null) { requireNotNull(failure) }
                assertTrue(
                    "Model never used device_open_settings; evidence=$evidenceFile",
                    calls.any { it.name == "device_open_settings" },
                )
                assertFalse(
                    "Model incorrectly fell back to Google Play; evidence=$evidenceFile",
                    calls.any { it.name == "device_open_url" && it.argsJson.contains("play.google.com") },
                )
            }
        }

    private fun awaitMobileUseProjection(session: String) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (
            container.chatService.screen.value.openSessionId != session ||
            com.hilex.app.automation.AutomationModule
                .scopeFor("ui_snapshot", session) == null
        ) {
            check(SystemClock.elapsedRealtime() < deadline) { "Mobile Use projection did not converge" }
            Thread.sleep(50)
        }
    }

    private fun awaitTerminal(session: String) {
        val deadline = SystemClock.elapsedRealtime() + 180_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val turn =
                container.storage.turns
                    .listBySession(session)
                    .lastOrNull()
            if (turn != null && TurnState.valueOf(turn.state).isTerminal) return
            Thread.sleep(200)
        }
        error("Unknown-source recovery pilot exceeded 180 seconds")
    }

    companion object {
        private const val EVIDENCE_NAME = "mobile-use-unknown-sources-pilot.json"
    }
}
