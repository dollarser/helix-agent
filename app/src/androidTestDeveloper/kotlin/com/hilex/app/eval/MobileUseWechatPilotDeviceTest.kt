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
import com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Manual owned-emulator pilot for the real-model Mobile Use WeChat download/install journey. */
class MobileUseWechatPilotDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val container get() = app.appContainer
    private val center get() = AutomationPermissionCenter(app)

    @Test
    @Suppress("LongMethod", "TooGenericExceptionCaught")
    fun downloadAndInstallWechatWithRealModel() =
        runBlocking {
            val arguments = InstrumentationRegistry.getArguments()
            val optIn = arguments.getString("helixWechatPilot")
            org.junit.Assume.assumeTrue("Requires an explicit WeChat pilot profile", optIn != null)
            require(optIn == "true" && arguments.getString("helixRealModel") == "true")
            val previous = container.chatService.runControl.value

            val host = MobilePilotHostFixture()
            var session: String? = null
            var failure: String? = null
            var exposed = kotlinx.serialization.json.JsonObject(emptyMap())
            val started = SystemClock.elapsedRealtime()
            val evidenceFile = File(app.filesDir, EVIDENCE_NAME)
            val prompt = arguments.getString(ARG_PROMPT) ?: DEFAULT_PROMPT

            try {
                host.prepare()
                check(container.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)

                session =
                    container.chatService.createSession(
                        "Mobile Use WeChat pilot",
                        builtInEvaluationProvider(),
                        BuiltInModel.MODEL_ID,
                    )
                container.sessionPermissionEdit.saveSessionConfig(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    System.currentTimeMillis(),
                )
                com.hilex.app.eval
                    .selectMobileUseForTest(session, emptySet(), wholePhone = true)
                container.chatService.openSession(session)
                container.chatService.setMode(AgentMode.ACT)
                container.chatService.setTurnBudgets(
                    TurnBudgetBounds.validate(
                        TurnBudgets(maxOutputTokens = TurnBudgetBounds.DEFAULT.maxOutputTokens),
                    ),
                )
                awaitMobileUseProjection(session)

                exposed = exposedEvaluationTools(container, AgentMode.ACT)
                check("device_open_url" in exposed) { "device_open_url missing from active Mobile Use surface" }
                check("ui_snapshot" in exposed && "tools_search" in exposed) { "Mobile Use discovery is unavailable" }
                check(
                    container.toolPipeline.registry
                        .all()
                        .any { it.name.value == "ui_ime_enter" },
                ) {
                    "ui_ime_enter missing from registered Mobile Use tools"
                }

                container.chatService.sendTestMessage(session, prompt)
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
                val installed = isPackageInstalled(WECHAT_PACKAGE)
                val finalSnapshot =
                    currentSession?.let {
                        runCatching { evaluationAutomationPort(center, it).snapshot() }.getOrNull()
                    }
                val assistantText =
                    currentSession?.let { id ->
                        container.storage.messages
                            .listBySession(id)
                            .filter { it.role == "ASSISTANT" && it.kind == "TEXT" }
                            .mapNotNull { container.storage.messages.readContent(it) }
                            .joinToString("\n")
                    }
                val evidence =
                    buildJsonObject {
                        put("prompt", prompt)
                        put("model", BuiltInModel.MODEL_ID)
                        put("toolVersions", exposed)
                        put("elapsedMs", SystemClock.elapsedRealtime() - started)
                        put("hostRun", host.run.toString())
                        put("failure", failure)
                        put("wechatInstalled", installed)
                        put("turnId", turn?.id)
                        put("turnState", turn?.state)
                        put("turnErrorCode", turn?.errorCode)
                        put("stepCount", turn?.stepCount)
                        put("finalSnapshotStatus", finalSnapshot?.status?.name)
                        put("finalPackage", finalSnapshot?.snapshot?.packageName ?: finalSnapshot?.targetPackage)
                        put("assistantText", assistantText)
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
                        put("usedOpenUri", calls.any { it.name == "device_open_url" })
                        put("usedOpenSettings", calls.any { it.name == "device_open_settings" })
                        put("usedImeEnter", calls.any { it.name == "ui_ime_enter" })
                        put(
                            "usedSetTextSubmit",
                            calls.any { it.name == "ui_set_text" && it.argsJson.contains("\"submit\":true") },
                        )
                        put(
                            "registeredUiTools",
                            JsonArray(
                                container.toolPipeline.registry
                                    .all()
                                    .filter { it.name.value.startsWith("ui_") }
                                    .map { JsonPrimitive(it.name.value) },
                            ),
                        )
                    }
                evidenceFile.writeText(evidence.toString())
                try {
                    host.capture()
                } finally {
                    container.chatService.stop()
                    container.chatService.closeSession()
                    container.chatService.setMode(previous.mode)
                    container.chatService.setTurnBudgets(previous.budgets)
                    session?.let(::deselectMobileUseForTest)
                }

                check(failure == null) { requireNotNull(failure) }
                assertTrue("WeChat package was not installed; evidence=$evidenceFile", installed)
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
        val deadline = SystemClock.elapsedRealtime() + 420_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val turn =
                container.storage.turns
                    .listBySession(session)
                    .lastOrNull()
            if (turn != null && TurnState.valueOf(turn.state).isTerminal) return
            Thread.sleep(250)
        }
        error("Mobile Use WeChat pilot exceeded 420 seconds")
    }

    private fun isPackageInstalled(packageName: String): Boolean =
        runCatching {
            @Suppress("DEPRECATION")
            app.packageManager.getApplicationInfo(packageName, 0)
        }.isSuccess

    companion object {
        private const val ARG_PROMPT = "helixPilotPrompt"
        private const val DEFAULT_PROMPT =
            "Install the already downloaded WeChat APK from Chrome Downloads. Do not redownload or switch stores. " +
                "If Android says this source is not allowed to install apps, use the installer-provided Settings " +
                "control when available, return, and continue installing the same APK until WeChat is installed."
        private const val WECHAT_PACKAGE = "com.tencent.mm"
        private const val EVIDENCE_NAME = "mobile-use-wechat-pilot.json"
    }
}
