package com.helix.app.eval

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityManager
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Context
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.app.FloatingChatActivity
import com.helix.app.HelixApplication
import com.helix.app.chat.textAnswerStream
import com.helix.app.chat.toolCallStream
import com.helix.app.provider.LoopbackModelServer
import com.helix.app.provider.ProviderDraft
import com.helix.app.sendTestMessage
import com.helix.core.model.ExecutionTargetType
import com.helix.core.model.NoCancellation
import com.helix.core.model.NormalizedEndpoint
import com.helix.core.model.ProviderProtocol
import com.helix.core.model.SessionPermissionMode
import com.helix.core.policy.SessionPermissionConfig
import com.helix.extensions.mobileuse.automation.AutomationRuntimePresentation
import com.helix.extensions.mobileuse.automation.AutomationRuntimePresentationFactory
import com.helix.extensions.plugin.PluginTaskIdentity
import com.helix.provider.api.ProbeOutcome
import com.helix.tools.framework.ExecutableToolCall
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** A private floating task, real composer and durable conversation; only the model is a loopback fixture. */
class FloatingChatJourneyDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() =
        androidx.test.core.app.ApplicationProvider
            .getApplicationContext<HelixApplication>()
    private val container get() = app.appContainer

    @Test fun floatingConversationUsesSelectedModelAndReturnsToSameHistory() = journey(accessibilityOnly = false)

    @Test fun accessibilityWindowRestoresCompletedConversationWithoutDrawOverlays() = journey(accessibilityOnly = true)

    @Suppress("LongMethod")
    private fun journey(accessibilityOnly: Boolean) =
        runBlocking {
            val service = container.providerService
            val chat = container.chatService
            val storage = container.storage
            app.finishStartupPermissions()
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val provider =
                    service.create(
                        ProviderDraft(
                            null,
                            "悬浮测试模型",
                            ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                            NormalizedEndpoint.parse("http://127.0.0.1:${server.port}/v1"),
                            FIRST_MODEL,
                            "{}",
                            false,
                        ),
                        null,
                    )
                var session: String? = null
                try {
                    check(service.runConnectionTest(provider) is ProbeOutcome.Ok)
                    service.saveSelectedModels(provider, listOf(FIRST_MODEL, NEXT_MODEL))
                    val id = chat.createSession("悬浮测试会话", provider, FIRST_MODEL)
                    session = id
                    container.sessionPermissionEdit.saveSessionConfig(
                        id,
                        SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                        System.currentTimeMillis(),
                    )
                    chat.openSession(id)
                    compose.waitUntil(10_000) { chat.screen.value.openSessionId == id }
                    val task = answerFromNativeOverlay(id, server, accessibilityOnly)
                    open(task)
                    compose.onNodeWithTag("chat-send").assertIsNotEnabled()
                    selectModel(provider)
                    server.scriptedChat = { textAnswerStream(ANSWER) }
                    compose.onNodeWithTag("chat-input").performClick().performTextInput(QUESTION)
                    compose.onNodeWithTag("chat-send").performClick()
                    compose.waitUntil(20_000) {
                        storage.turns.listBySession(id).let {
                            it.size == 2 &&
                                it.all { turn -> turn.state == "COMPLETED" }
                        }
                    }
                    val request = Json.parseToJsonElement(requireNotNull(server.lastChatRequest.get())).jsonObject
                    assertEquals(NEXT_MODEL, request.getValue("model").jsonPrimitive.content)
                    assertTrue(
                        request.getValue("messages").jsonArray.any {
                            it.jsonObject["role"]?.jsonPrimitive?.content ==
                                "user" &&
                                it.jsonObject["content"].toString().contains(QUESTION)
                        },
                    )
                    waitForAnswer()
                    collapse()
                    open(task)
                    waitForAnswer()
                    assertEquals(NEXT_MODEL, storage.sessions.resolve(id).modelId)
                    assertEquals(2, storage.turns.listBySession(id).size)
                    verifyExplicitSkip(id, server)
                    collapse()
                } finally {
                    floatingTasks().forEach { it.finishAndRemoveTask() }
                    chat.stop()
                    compose.waitUntil(10_000) { !chat.screen.value.isSending }
                    chat.closeSession()
                    session?.let { storage.sessions.archive(it, System.currentTimeMillis()) }
                    service.delete(provider)
                }
            }
        }

    private suspend fun answerFromNativeOverlay(
        id: String,
        server: LoopbackModelServer,
        accessibilityOnly: Boolean,
    ): PluginTaskIdentity {
        val calls = AtomicInteger()
        val release = CountDownLatch(1)
        val storage = container.storage
        val chat = container.chatService
        val plugin = container.pluginService.list().single { it.native?.pluginId == "mobile-use" }
        val automation =
            InstrumentationRegistry.getInstrumentation().getUiAutomation(
                UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES,
            )

        val mode = overlayMode(automation)
        val flags = automation.serviceInfo.flags
        val backend = OwnedAccessibilityBackend(app)
        try {
            val grant = if (accessibilityOnly) "deny" else "allow"
            shell(automation, "cmd appops set ${app.packageName} SYSTEM_ALERT_WINDOW $grant")
            if (accessibilityOnly) backend.connect()
            assertEquals(!accessibilityOnly, android.provider.Settings.canDrawOverlays(app))
            automation.serviceInfo =
                automation.serviceInfo.apply {
                    this.flags =
                        flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                }
            container.pluginService.setEnabled(plugin.id, true)
            questionWire(server, calls, release)
            chat.sendTestMessage(id, "请询问我需要的格式")
            compose.waitUntil(15_000) { calls.get() == 2 }
            val task =
                PluginTaskIdentity(
                    id,
                    storage.turns
                        .listBySession(id)
                        .single()
                        .id,
                )
            val question = storage.messages.byTurn(task.turnId).single { it.kind == "user_question" }
            val presentation = requireNotNull(AutomationRuntimePresentationFactory.presentation())
            assertTrue(presentation.bind(boundCall(task)))
            tapNativeEntry(automation)
            val input = "answer:${question.id}"
            sendChoiceNow(question.id, automation)
            finishTurnWhileHidden(task, presentation, release)
            assertEquals(task.turnId, storage.sessionInputs.get(input)?.consumedTurnId)
            assertResumeAfterCompletion(task, automation)
            assertChoiceConsumed(server)
            collapse()
            return task
        } finally {
            release.countDown()
            backend.close()
            automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags }
            shell(automation, "cmd appops set ${app.packageName} SYSTEM_ALERT_WINDOW $mode")
            container.pluginService.setEnabled(plugin.id, plugin.enabled)
        }
    }

    private fun finishTurnWhileHidden(
        task: PluginTaskIdentity,
        presentation: AutomationRuntimePresentation,
        release: CountDownLatch,
    ) {
        val chat = container.chatService
        val storage = container.storage
        assertTrue(chat.screen.value.isSending)
        // Start the foreground-device operation while the original turn is live. Let the model finish
        // while the surface is suppressed; only a later explicit user click may reclaim focus.
        val lease =
            requireNotNull(presentation.hideForOperation(boundCall(task))) {
                "Physical removal not confirmed for active turn; expanded=${FloatingChatActivity.expanded.value}"
            }
        lease.use {
            assertFalse(FloatingChatActivity.expanded.value)
            assertTrue(floatingTasks().isEmpty())
            release.countDown()
            compose.waitUntil(20_000) {
                storage.turns.resolve(task.turnId).state == "COMPLETED" && !chat.screen.value.isSending
            }
        }
    }

    private fun shell(
        automation: UiAutomation,
        command: String,
    ): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).bufferedReader().use {
            it.readText()
        }

    private fun overlayMode(automation: UiAutomation): String =
        Regex("SYSTEM_ALERT_WINDOW: (allow|deny|ignore|default|foreground)")
            .find(shell(automation, "cmd appops get ${app.packageName} SYSTEM_ALERT_WINDOW"))
            ?.groupValues
            ?.get(1)
            ?: "default"

    private fun assertResumeAfterCompletion(
        task: PluginTaskIdentity,
        automation: UiAutomation,
    ) {
        tapNativeEntry(automation)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(COLLAPSE).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(
            task.turnId,
            container.storage.turns
                .listBySession(task.conversationId)
                .single()
                .id,
        )
    }

    private fun assertChoiceConsumed(server: LoopbackModelServer) {
        val messages =
            Json
                .parseToJsonElement(
                    requireNotNull(server.lastChatRequest.get()),
                ).jsonObject
                .getValue("messages")
                .jsonArray
        assertTrue(
            messages.any {
                it.jsonObject["role"]?.jsonPrimitive?.content == "user" &&
                    it.jsonObject["content"].toString().contains("简表")
            },
        )
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("已按简表继续处理", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("已按简表继续处理", substring = true).assertIsDisplayed()
    }

    private fun questionWire(
        server: LoopbackModelServer,
        calls: AtomicInteger,
        release: CountDownLatch,
    ) {
        server.scriptedChat = { body ->
            when (calls.incrementAndGet()) {
                1 -> {
                    val tools =
                        Json
                            .parseToJsonElement(body)
                            .jsonObject
                            .getValue("tools")
                            .jsonArray
                    val name =
                        tools
                            .map {
                                it.jsonObject
                                    .getValue("function")
                                    .jsonObject
                                    .getValue("name")
                            }.single { it.jsonPrimitive.content == "ask_user" }
                    toolCallStream(
                        "floating_choice",
                        name.toString(),
                        """{"question":"请选择格式","options":["简表","长文"]}""",
                    )
                }

                2 -> {
                    check(release.await(40, TimeUnit.SECONDS)) { "Floating answer was not submitted" }
                    textAnswerStream("已完成独立工作")
                }

                else -> {
                    textAnswerStream("已按简表继续处理")
                }
            }
        }
    }

    private fun boundCall(task: PluginTaskIdentity) =
        ExecutableToolCall(
            "fixture",
            "ui_snapshot",
            "1",
            JsonObject(emptyMap()),
            ExecutionTargetType.LOCAL_ANDROID,
            Instant.now().plusSeconds(60),
            NoCancellation,
            task.conversationId,
            task.turnId,
        )

    private fun tapNativeEntry(automation: UiAutomation) {
        fun nativeButton() =
            automation.windows
                .asSequence()
                .flatMap {
                    it.root
                        ?.findAccessibilityNodeInfosByText(
                            "查看会话",
                        ).orEmpty()
                        .asSequence()
                }.firstOrNull { it.isVisibleToUser && it.isClickable && it.packageName == app.packageName }
        compose.waitUntil(10_000) { nativeButton() != null }
        assertTrue(requireNotNull(nativeButton()).performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun sendChoiceNow(
        questionId: String,
        automation: UiAutomation,
    ) {
        val input = "answer:$questionId"
        compose.waitUntil(10_000) { compose.onAllNodesWithText("请选择格式").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, floatingTasks().size)
        compose.onNodeWithText("需要你的选择").assertIsDisplayed()
        compose.onNodeWithText("简表").performClick()
        val entry = "pending-question-$questionId"
        deferQuestionWithBack(entry)
        assertEquals(null, container.storage.messages.find("dismiss:$questionId"))
        assertEquals(null, container.storage.sessionInputs.get(input))
        collapse()
        tapNativeEntry(automation)
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(entry).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(entry).performClick()
        compose.onNodeWithText("简表").assertIsSelected()
        compose.onNodeWithText("发送回答").performClick()
        val sendNow = "session-input-send-now-$input"
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(sendNow).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(sendNow).performClick()
        compose.waitUntil(5000) {
            container.storage.sessionInputs
                .get(input)
                ?.delivery ==
                com.helix.core.model.input.SessionInputDelivery.STEER
        }
    }

    private fun deferQuestionWithBack(entry: String) {
        val taskId = requireNotNull(floatingTasks().single().taskInfo).taskId
        compose.onNodeWithText("需要你的选择").assertIsDisplayed()
        Espresso.pressBack()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("需要你的选择").fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithTag(entry).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("需要你的选择").assertDoesNotExist()
        compose.onNodeWithTag(entry).assertIsDisplayed()
        compose.onNodeWithText(COLLAPSE).assertIsDisplayed()
        assertEquals(taskId, requireNotNull(floatingTasks().single().taskInfo).taskId)
    }

    private fun verifyExplicitSkip(
        id: String,
        server: LoopbackModelServer,
    ) {
        val requests = AtomicInteger()
        server.scriptedChat = {
            if (requests.incrementAndGet() == 1) {
                toolCallStream("optional_choice", "\"ask_user\"", """{"question":"是否需要附录","options":["需要","不需要"]}""")
            } else {
                textAnswerStream("等待可选信息")
            }
        }
        compose.onNodeWithTag("chat-input").performTextInput("询问可选信息")
        compose.onNodeWithTag("chat-send").performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithText("是否需要附录").fetchSemanticsNodes().isNotEmpty() }
        val question =
            container.storage.messages
                .listBySession(id)
                .last { it.kind == "user_question" }
        val entry = "pending-question-${question.id}"
        deferQuestionWithBack(entry)
        assertEquals(null, container.storage.messages.find("dismiss:${question.id}"))
        compose.onNodeWithTag(entry).performClick()
        compose.onNodeWithText("跳过").performClick()
        compose.waitUntil(10_000) {
            container.storage.messages.find("dismiss:${question.id}") != null &&
                compose.onAllNodesWithTag(entry).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithText("需要你的选择").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag(entry).assertDoesNotExist()
        assertEquals(null, container.storage.sessionInputs.get("answer:${question.id}"))
        compose.waitUntil(15_000) { !container.chatService.screen.value.isSending }
        assertEquals(2, requests.get())
    }

    private fun open(task: PluginTaskIdentity) {
        assertFalse(
            app.packageManager.getActivityInfo(ComponentName(app, FloatingChatActivity::class.java), 0).exported,
        )
        InstrumentationRegistry.getInstrumentation().runOnMainSync { FloatingChatActivity.open(app, task) }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(COLLAPSE).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(COLLAPSE).assertIsDisplayed()
        assertEquals(1, floatingTasks().size)
    }

    private fun collapse() {
        compose.onNodeWithText(COLLAPSE).performClick()
        compose.waitUntil(10_000) { floatingTasks().isEmpty() && !FloatingChatActivity.expanded.value }
    }

    private fun floatingTasks() =
        (app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).appTasks.filter {
            it.taskInfo?.baseActivity == ComponentName(app, FloatingChatActivity::class.java)
        }

    private fun selectModel(provider: String) {
        val candidate = "chat-model-$provider-$NEXT_MODEL"
        compose.onNodeWithTag("chat-model-menu").performClick()
        compose.onNodeWithTag("chat-model-list").performScrollToNode(hasTestTag(candidate))
        compose.onNodeWithTag(candidate).performClick()
        compose.onNodeWithTag("chat-model-picker-save").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("chat-model-picker-save").fetchSemanticsNodes().isEmpty() &&
                container.chatService.screen.value.selectedModel
                    ?.model == NEXT_MODEL
        }
    }

    private fun waitForAnswer() {
        compose.waitUntil(
            10_000,
        ) { compose.onAllNodesWithText(ANSWER, substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(ANSWER, substring = true).assertIsDisplayed()
    }

    private companion object {
        const val FIRST_MODEL = "fixture-model-a"
        const val NEXT_MODEL = "fixture-model-b"
        const val COLLAPSE = "收起悬浮会话"
        const val QUESTION = "请确认这条悬浮输入。"
        const val ANSWER = "已收到悬浮输入。"
    }
}
