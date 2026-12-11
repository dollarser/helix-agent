package com.hilex.app.eval

import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.openTestSessionControl
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.sendTestMessage
import com.hilex.app.ui.dismissFirstLaunchIfNeeded
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

/** Owner-opt-in real model; synthetic UI only, no manual navigation after submitting the task. */
class MobileUseCompletionModelDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun defaultCompletionKeepsVerifiedTargetVisible() = journey(stay = false)

    @Test fun explicitStayKeepsVerifiedTargetVisible() = journey(stay = true)

    @Suppress("LongMethod") // One bounded setup/task/assertion/restoration lifecycle.
    private fun journey(stay: Boolean) =
        runBlocking {
            val args = InstrumentationRegistry.getArguments()
            assumeTrue(args.getString("helixRealModel") == "true")
            val provider = builtInEvaluationProvider()
            val model = BuiltInModel.MODEL_ID
            val requireScreenshot = args.getString("helixRequireScreenshot") == "true"
            compose.dismissFirstLaunchIfNeeded()
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            val c = app.appContainer
            require(
                c.storage.providerConfigs
                    .resolve(provider)
                    .model == model,
            )
            val original = c.chatService.screen.value.openSessionId

            val selection = MobileUseEvaluationSelection(app)
            val accessibility = OwnedAccessibilityBackend(app)
            val plugin = c.pluginService.list().single { it.native?.pluginId == "mobile-use" }
            val title = "Completion-${UUID.randomUUID().toString().take(8)}"
            val session = c.chatService.createSession(title, provider, model)
            try {
                check(c.profileStore.profile == SafetyProfile.ADVANCED)
                accessibility.connectForMobileTools()
                c.pluginService.setEnabled(plugin.id, true)
                selection.useMainDisplay()
                selection.select(session, setOf(app.packageName, "${app.packageName}.test"), false)
                c.sessionPermissionEdit.saveSessionConfig(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    System.currentTimeMillis(),
                )
                c.chatService.openTestSessionControl(session, AgentMode.ACT, TurnBudgets(maxOutputTokens = 16_384))
                compose.waitUntil(10_000) { c.chatService.screen.value.openSessionId == session }
                compose.onNode(hasText(title) and hasAnyAncestor(hasTestTag("chat-title"))).assertIsDisplayed()
                app.startActivity(
                    Intent()
                        .setComponent(
                            ComponentName("${app.packageName}.test", AutomationEvaluationActivity::class.java.name),
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        .putExtra("modelJourney", true),
                )
                SystemClock.sleep(800)
                val prompt =
                    "这是合成测试，不操作其他应用或账号。" +
                        "把“测试输入”填写为“你好 Helix”，向下找到“完成测试”并点击一次，核实实际成功结果。" +
                        (if (requireScreenshot) "操作前先使用手机截图确认页面，读取实际图像后再操作。" else "") +
                        if (stay) "完成后请停留在测试结果页面，不要返回 Helix。" else ""
                c.chatService.sendTestMessage(session, prompt)
                await(240_000) {
                    c.storage.turns.listBySession(session).lastOrNull()?.let {
                        TurnState.valueOf(it.state).isTerminal
                    } == true
                }
                val turn =
                    c.storage.turns
                        .listBySession(session)
                        .last()
                val calls = c.storage.toolCalls.listByTurn(turn.id)
                val models = c.storage.modelCalls.listByTurn(turn.id)
                report(
                    "COMPLETION_MODEL explicitStay=$stay state=${turn.state} error=${turn.errorCode}",
                )
                report("COMPLETION_MODEL calls=${calls.map { it.name to it.state }} usage=${models.map { it.usage }}")
                calls.forEach { call ->
                    val result = c.storage.toolResults.byToolCall(call.callId)
                    report("COMPLETION_TOOL ${call.name} result=${result?.summary}")
                }
                c.storage.messages
                    .listBySession(session)
                    .filter { it.role == "ASSISTANT" && it.kind == "TEXT" }
                    .forEach { report("COMPLETION_REPLY ${c.storage.messages.readContent(it)}") }
                assertEquals(turn.errorCode, "COMPLETED", turn.state)
                if (requireScreenshot) {
                    assertTrue("Frame observation missing", calls.any { it.name == "ui_device" })
                    val captures = calls.filter { it.name == "ui_screenshot" && it.state == "COMPLETED" }
                    assertTrue("Successful screenshot missing", captures.isNotEmpty())
                    assertTrue(
                        "Screenshot pixels were not attached for the model",
                        captures.any {
                            c.storage.toolResults.byToolCall(it.callId)?.let { result ->
                                c.storage.toolResults
                                    .readContent(result)
                                    ?.contains("\"pixelsAttached\":true")
                            } == true
                        },
                    )
                }
                val uri = android.net.Uri.parse("content://${app.packageName}.test.capability-state/result")
                app.contentResolver.query(uri, null, null, null, null)!!.use {
                    assertTrue(it.moveToFirst())
                    assertEquals("TEST_DONE:你好 Helix", it.getString(0))
                    assertEquals("Complete exactly once", 1, it.getInt(1))
                }
                assertTrue("Unexpected completion launch", calls.none { it.name == "ui_launch" })
                assertTrue(
                    "Model did not observe the completed result",
                    calls.filter { it.name.startsWith("ui_") && it.state == "COMPLETED" }.any { call ->
                        c.storage.toolResults
                            .byToolCall(call.callId)
                            ?.let(c.storage.toolResults::readContent)
                            ?.contains("TEST_DONE:你好 Helix") == true
                    },
                )
                assertTrue(fixtureResultVisible("TEST_DONE:你好 Helix"))
                assertEquals(session, c.chatService.screen.value.openSessionId)
            } finally {
                try {
                    c.storage.turns
                        .listBySession(session)
                        .lastOrNull()
                        ?.let { c.chatService.stopTask(it.id) }
                } finally {
                    selection.close()
                    c.pluginService.setEnabled(plugin.id, plugin.enabled)
                    accessibility.close()
                    c.storage.sessions.archive(session, System.currentTimeMillis())
                    if (original != null) c.chatService.openSession(original) else c.chatService.closeSession()
                }
            }
        }

    private fun await(
        timeout: Long,
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(200)
        check(condition()) { "Timed out after $timeout ms" }
    }

    private fun report(message: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(
            0,
            android.os.Bundle().apply { putString("stream", "$message\n") },
        )
    }
}
