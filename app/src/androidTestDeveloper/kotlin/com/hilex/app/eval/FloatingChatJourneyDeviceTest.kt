package com.hilex.app.eval

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityManager
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.hilex.app.FloatingChatActivity
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.chat.textAnswerStream
import com.hilex.app.chat.toolCallStream
import com.hilex.app.language.AppLanguageStore
import com.hilex.app.provider.LoopbackModelServer
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.sendTestMessage
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter
import com.hilex.extensions.mobileuse.automation.AutomationRuntimePresentation
import com.hilex.extensions.mobileuse.automation.AutomationRuntimePresentationFactory
import com.hilex.extensions.mobileuse.automation.AutomationServiceState
import com.hilex.extensions.plugin.PluginConversationLaunchResult
import com.hilex.extensions.plugin.PluginTaskIdentity
import com.hilex.provider.api.ProbeOutcome
import com.hilex.tools.deviceaccess.DeviceAccess
import com.hilex.tools.framework.ExecutableToolCall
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
import java.util.concurrent.CopyOnWriteArrayList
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

    @Test fun backgroundedMainActivityOffersEntryBeforeFirstToolAndAfterCompletion() =
        withFloatingSession { id, _, server ->
            val automation =
                InstrumentationRegistry
                    .getInstrumentation()
                    .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            val mode = overlayMode(automation)
            val flags = automation.serviceInfo.flags
            val plugin = container.pluginService.list().single { it.native?.pluginId == "mobile-use" }
            val selection = MobileUseEvaluationSelection(app)
            val requested = CountDownLatch(1)
            val release = CountDownLatch(1)
            try {
                assertTrue(
                    "Shizuku must be ready and granted",
                    DeviceAccess.shizukuReady() && DeviceAccess.shizukuGranted(),
                )
                assertEquals(AutomationServiceState.DISABLED, AutomationPermissionCenter(app).serviceState())
                shell(automation, "cmd appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow")
                assertTrue(android.provider.Settings.canDrawOverlays(app))
                automation.serviceInfo =
                    automation.serviceInfo.apply {
                        this.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                    }
                container.pluginService.setEnabled(plugin.id, true)
                selection.select(id, emptySet(), wholePhone = true)
                selection.useMainDisplay()
                server.scriptedChat = {
                    requested.countDown()
                    check(release.await(40, TimeUnit.SECONDS)) { "Main activity background check timed out" }
                    textAnswerStream(ANSWER)
                }
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    container.chatService.openSession(id)
                    compose.waitUntil(10_000) { compose.onNodeWithTag("chat-input").isDisplayed() }
                    verifyHomeJourney(id, scenario, automation, requested, release)
                }
            } finally {
                release.countDown()
                selection.close()
                container.pluginService.setEnabled(plugin.id, plugin.enabled)
                automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags }
                shell(automation, "cmd appops set ${app.packageName} SYSTEM_ALERT_WINDOW $mode")
            }
        }

    private fun verifyHomeJourney(
        id: String,
        scenario: ActivityScenario<MainActivity>,
        automation: UiAutomation,
        requested: CountDownLatch,
        release: CountDownLatch,
    ) {
        backgroundWithoutEntry(scenario, automation)
        foregroundMain(scenario, automation)
        compose.onNodeWithTag("chat-input").performTextInput(QUESTION)
        compose.onNodeWithTag("chat-send").performClick()
        assertTrue("Model request did not arrive", requested.await(15, TimeUnit.SECONDS))
        val turn =
            container.storage.turns
                .listBySession(id)
                .single()
        assertEquals(Lifecycle.State.RESUMED, scenario.state)
        val homeAt = android.os.SystemClock.elapsedRealtime()
        shell(automation, "input keyevent KEYCODE_HOME")
        compose.waitUntil(10_000) {
            nativeEntry(automation) != null
        }
        val visibleAfterMs = android.os.SystemClock.elapsedRealtime() - homeAt
        android.util.Log.i("FloatingChatJourney", "First entry observed ${visibleAfterMs}ms after Home command")
        compose.waitUntil(10_000) { scenario.state == Lifecycle.State.CREATED }
        release.countDown()
        compose.waitUntil(20_000) {
            container.storage.turns
                .resolve(turn.id)
                .state == "COMPLETED"
        }
        assertEquals(Lifecycle.State.CREATED, scenario.state)
        assertTrue(floatingTasks().isEmpty())
        assertResumeAfterCompletion(PluginTaskIdentity(id, turn.id), automation)
        waitForAnswer()
        assertTrue(container.chatService.isCurrentConversation(id))
        collapse()
        compose.waitUntil(10_000) { nativeEntry(automation, "关闭入口") != null }
        assertTrue(requireNotNull(nativeEntry(automation, "关闭入口")).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        compose.waitUntil(5_000) { nativeEntry(automation) == null }
        assertEntryStaysHidden(automation)

        foregroundMain(scenario, automation)
        compose.onNodeWithTag("chat-input").performTextInput("请在主屏会话中完成")
        compose.onNodeWithTag("chat-send").performClick()
        compose.waitUntil(20_000) {
            container.storage.turns.listBySession(id).let { turns ->
                turns.size == 2 && turns.all { it.state == "COMPLETED" }
            } && !container.chatService.screen.value.isSending
        }
        backgroundWithoutEntry(scenario, automation)
    }

    private fun backgroundWithoutEntry(
        scenario: ActivityScenario<MainActivity>,
        automation: UiAutomation,
    ) {
        shell(automation, "input keyevent KEYCODE_HOME")
        compose.waitUntil(10_000) { scenario.state == Lifecycle.State.CREATED }
        assertEntryStaysHidden(automation)
    }

    private fun foregroundMain(
        scenario: ActivityScenario<MainActivity>,
        automation: UiAutomation,
    ) {
        val activity = ComponentName(app, MainActivity::class.java).flattenToShortString()
        val launcher = "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER"
        shell(automation, "am start $launcher -f 0x10200000 -n $activity")
        compose.waitUntil(10_000) { scenario.state == Lifecycle.State.RESUMED }
        compose.waitUntil(10_000) { compose.onNodeWithTag("chat-input").isDisplayed() }
    }

    @Test fun switchingConversationBetweenFloatingCreateAndResumeFailsLaunch() {
        val chat = container.chatService
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val results = CopyOnWriteArrayList<PluginConversationLaunchResult>()
        val previous = chat.screen.value.openSessionId
        var replacement: String? = null
        val switchBeforeResume =
            ActivityLifecycleCallback { activity, stage ->
                if (activity is FloatingChatActivity && stage == Stage.CREATED) {
                    replacement = requireNotNull(chat.newUnassignedDraft())
                }
            }
        app.finishStartupPermissions()
        try {
            lateinit var target: String
            instrumentation.runOnMainSync { target = requireNotNull(chat.newUnassignedDraft()) }
            compose.waitUntil(10_000) { chat.screen.value.openSessionId == target }
            instrumentation.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(switchBeforeResume)
                FloatingChatActivity.open(app, PluginTaskIdentity(target, "turn"), results::add)
            }
            compose.waitUntil(10_000) { results.isNotEmpty() && !FloatingChatActivity.expanded.value }
            assertEquals(listOf(PluginConversationLaunchResult.FAILED), results.toList())
            assertTrue(chat.isCurrentConversation(requireNotNull(replacement)))
            assertTrue(floatingTasks().isEmpty())
        } finally {
            instrumentation.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(switchBeforeResume)
                FloatingChatActivity.collapse()
                previous?.let(chat::openSession) ?: chat.closeSession()
            }
        }
    }

    @Test fun refusedOrSilentLaunchReportsFailureButYieldWithdrawsItsTicket() {
        val task = PluginTaskIdentity("launch-fixture", "turn")
        val results = CopyOnWriteArrayList<PluginConversationLaunchResult>()
        var deny = true
        val platform =
            object : ContextWrapper(app) {
                override fun startActivity(intent: Intent) {
                    if (deny) throw SecurityException("Fixture: Android refused launch")
                    // Simulate BAL returning normally without creating an Activity.
                }
            }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var retryWait = 0L
        try {
            instrumentation.runOnMainSync {
                FloatingChatActivity.open(platform, task, results::add)
                assertFalse(FloatingChatActivity.expanded.value)
                deny = false
                FloatingChatActivity.open(platform, task, results::add)
                val resume = requireNotNull(FloatingChatActivity.yieldToDevice(platform))
                assertFalse(FloatingChatActivity.expanded.value)
                // Separate the two deadlines: the withdrawn ticket must not settle its successor.
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    val start = android.os.SystemClock.uptimeMillis()
                    resume.open {
                        retryWait = android.os.SystemClock.uptimeMillis() - start
                        results.add(it)
                    }
                }, 500)
            }
            compose.waitUntil(8_000) { results.size == 3 }
            assertTrue("Old timeout consumed the retry after $retryWait ms", retryWait >= 3000)
            assertFalse(FloatingChatActivity.expanded.value)
            assertEquals(
                listOf(
                    PluginConversationLaunchResult.FAILED,
                    PluginConversationLaunchResult.WITHDRAWN,
                    PluginConversationLaunchResult.FAILED,
                ),
                results.toList(),
            )
        } finally {
            instrumentation.runOnMainSync { FloatingChatActivity.collapse() }
        }
    }

    private fun journey(accessibilityOnly: Boolean) =
        withFloatingSession { id, provider, server ->
            val storage = container.storage
            answerFromNativeOverlay(id, server, accessibilityOnly) { task ->
                open(task)
                compose.onNodeWithTag("chat-send").assertIsNotEnabled()
                selectModel(provider)
                server.scriptedChat = { textAnswerStream(ANSWER) }
                enterDraft()
                collapse()
                open(task)
                compose.onNodeWithTag("chat-input").assertTextContains(QUESTION)
                // Restoring the visible text precedes attachment reconciliation and send readiness.
                compose.waitUntil(5_000) {
                    compose
                        .onAllNodes(
                            hasTestTag("chat-send") and isEnabled(),
                        ).fetchSemanticsNodes()
                        .isNotEmpty()
                }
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
                            it.jsonObject["content"].toString().contains(
                                kotlinx.serialization.json
                                    .JsonPrimitive(
                                        QUESTION,
                                    ).toString()
                                    .removeSurrounding("\""),
                            )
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
            }
        }

    private fun withFloatingSession(verify: suspend (String, String, LoopbackModelServer) -> Unit) =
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
                    verify(id, provider, server)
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
        continueConversation: suspend (PluginTaskIdentity) -> Unit,
    ) {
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
            if (accessibilityOnly) backend.connectAccessibilityOnly()
            assertEquals(!accessibilityOnly, android.provider.Settings.canDrawOverlays(app))
            automation.serviceInfo =
                automation.serviceInfo.apply {
                    this.flags =
                        flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                        AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                }
            assertNoBlockingSystemDialog(automation)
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
            if (accessibilityOnly) failCompletedResumeOnce(automation)
            assertResumeAfterCompletion(task, automation)
            assertChoiceConsumed(server)
            collapse()
            // Keep the selected overlay grant and plugin alive through all panel interactions.
            continueConversation(task)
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

    /** Disable only the private panel component, then retry from the same completed-turn control. */
    private fun failCompletedResumeOnce(automation: UiAutomation) {
        val manager = app.packageManager
        val panel = ComponentName(app, FloatingChatActivity::class.java)
        val original = manager.getComponentEnabledSetting(panel)
        try {
            manager.setComponentEnabledSetting(
                panel,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
            tapNativeEntry(automation)
            // The runner pins the app language after Application attachment. The overlay uses the
            // current stored choice; the original Application resources can still be in system English.
            val overlayContext =
                AppLanguageStore.wrapForLocale(
                    app,
                    AppLanguageStore.localeListFor(AppLanguageStore.stored(app)),
                )
            val message = overlayContext.getString(com.hilex.extensions.mobileuse.R.string.mobile_overlay_open_failed)
            compose.waitUntil(5_000) {
                automation.windows.any { window ->
                    window.root?.findAccessibilityNodeInfosByText(message)?.any {
                        it.isVisibleToUser &&
                            it.packageName == app.packageName
                    } ==
                        true
                }
            }
            assertFalse(FloatingChatActivity.expanded.value)
        } finally {
            manager.setComponentEnabledSetting(panel, original, PackageManager.DONT_KILL_APP)
        }
    }

    private fun assertResumeAfterCompletion(
        task: PluginTaskIdentity,
        automation: UiAutomation,
    ) {
        tapNativeEntry(automation)
        compose.waitUntil(10_000) {
            compose
                .onAllNodesWithContentDescription(COLLAPSE)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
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
            "mobile_screen",
            "1",
            JsonObject(emptyMap()),
            ExecutionTargetType.LOCAL_ANDROID,
            Instant.now().plusSeconds(60),
            NoCancellation,
            task.conversationId,
            task.turnId,
        )

    private fun assertNoBlockingSystemDialog(automation: UiAutomation) {
        val root = automation.rootInActiveWindow ?: return
        if (root.packageName == "android" &&
            root.findAccessibilityNodeInfosByViewId("android:id/aerr_close").isNotEmpty()
        ) {
            val title = root.findAccessibilityNodeInfosByViewId("android:id/alertTitle").firstOrNull()?.text
            throw AssertionError("Android error dialog owns focus before the floating chat journey: $title")
        }
    }

    private fun assertEntryStaysHidden(automation: UiAutomation) {
        val start = android.os.SystemClock.elapsedRealtime()
        do {
            assertTrue("Unexpected floating entry", nativeEntry(automation) == null)
            assertTrue(floatingTasks().isEmpty())
            android.os.SystemClock.sleep(50)
        } while (android.os.SystemClock.elapsedRealtime() - start < 2_000)
    }

    private fun nativeEntry(
        automation: UiAutomation,
        label: String = "查看会话",
    ) = automation.windows
        .asSequence()
        .flatMap {
            it.root
                ?.findAccessibilityNodeInfosByText(
                    label,
                ).orEmpty()
                .asSequence()
        }.firstOrNull { it.isVisibleToUser && it.isClickable && it.packageName == app.packageName }

    private fun tapNativeEntry(automation: UiAutomation) {
        compose.waitUntil(10_000) { nativeEntry(automation) != null }
        assertTrue(requireNotNull(nativeEntry(automation)).performAction(AccessibilityNodeInfo.ACTION_CLICK))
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
                com.hilex.core.model.input.SessionInputDelivery.STEER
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
        compose.waitUntil(5_000) { compose.onNodeWithTag(entry).isDisplayed() }
        compose.onNodeWithTag(entry).assertIsDisplayed()
        compose.onNodeWithContentDescription(COLLAPSE).assertIsDisplayed()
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
        val results = CopyOnWriteArrayList<PluginConversationLaunchResult>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            FloatingChatActivity.open(
                app,
                task,
                results::add,
            )
        }
        compose.waitUntil(10_000) { results.isNotEmpty() }
        assertEquals(listOf(PluginConversationLaunchResult.OPENED), results.toList())
        compose.waitUntil(10_000) {
            compose
                .onAllNodesWithContentDescription(
                    COLLAPSE,
                ).fetchSemanticsNodes(atLeastOneRootRequired = false)
                .size ==
                1
        }
        compose.onNodeWithContentDescription(COLLAPSE).assertIsDisplayed()
        assertEquals(1, floatingTasks().size)
    }

    private fun collapse() {
        compose.onNodeWithContentDescription(COLLAPSE).performClick()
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

    private fun enterDraft() {
        val field = compose.onNodeWithTag("chat-input").performClick()
        if (InstrumentationRegistry.getArguments().getString("floatingPinyin") == "true") {
            val keyboard =
                com.hilex.app.ui
                    .PinyinKeyboardFixture(compose)
            keyboard.enterPinyin("chat-input") {
                field.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
            }
            compose.waitUntil(
                5_000,
            ) { field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text == "你好" }
            field.assertTextContains("你好")
            val review =
                app.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            val draft = if (review) QUESTION.replace("第2行", "第行") else QUESTION
            field.performTextInput(draft.removePrefix("你好"))
            compose.waitForIdle()
            val automation =
                InstrumentationRegistry
                    .getInstrumentation()
                    .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            val visible = awaitEditorAboveIme(automation)
            if (review) reviewHistoryWhileTyping(automation, visible, keyboard)
            keyboard.capturePreedit("floating-multiline.png")
            Espresso.pressBack()
            compose.waitUntil(5_000) {
                automation.windows.none {
                    it.type ==
                        android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
                }
            }
            compose.waitUntil(5_000) { compose.onNodeWithContentDescription(COLLAPSE).isDisplayed() }
        } else {
            field.performTextInput(QUESTION)
        }
    }

    private fun awaitEditorAboveIme(automation: UiAutomation): android.graphics.Rect {
        val field = compose.onNodeWithTag("chat-input")
        val visible = android.graphics.Rect()
        compose.waitUntil(5_000) {
            val keyboard =
                automation.windows.any {
                    it.type ==
                        android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
                }
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                    .getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                    .filterIsInstance<FloatingChatActivity>()
                    .single()
                    .window.decorView
                    .getWindowVisibleDisplayFrame(
                        visible,
                    )
            }
            val coordinates = field.fetchSemanticsNode().layoutInfo.coordinates
            val bottom =
                coordinates
                    .localToScreen(
                        androidx.compose.ui.geometry
                            .Offset(0f, coordinates.size.height.toFloat()),
                    ).y
            keyboard && !visible.isEmpty && bottom <= visible.bottom
        }
        return visible
    }

    private fun reviewHistoryWhileTyping(
        automation: UiAutomation,
        visible: android.graphics.Rect,
        keyboard: com.hilex.app.ui.PinyinKeyboardFixture,
    ) {
        val field = compose.onNodeWithTag("chat-input")
        val history = compose.onNodeWithText("已按简表继续处理", substring = true)
        val cursor =
            androidx.compose.ui.text
                .TextRange(QUESTION.indexOf('2'))
        field.performTextInputSelection(cursor)
        assertEquals(cursor, field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])

        fun swipe(towardHistory: Boolean) {
            val x = visible.centerX()
            val nearTop = visible.top + visible.height() / 5
            val nearBottom = visible.bottom - visible.height() / 5
            val from = if (towardHistory) nearTop else nearBottom
            val to = if (towardHistory) nearBottom else nearTop
            shell(automation, "input swipe $x $from $x $to 450")
            compose.waitForIdle()
            assertTrue(
                automation.windows.any {
                    it.type ==
                        android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
                },
            )
            field.assertIsFocused()
        }
        repeat(8) { if (!history.isDisplayed()) swipe(true) }
        history.assertIsDisplayed()
        keyboard.capturePreedit("floating-history-ime.png")
        repeat(8) { if (!field.isDisplayed()) swipe(false) }
        field.assertIsDisplayed()
        assertEquals(cursor, field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_2)
        field.assertTextContains(QUESTION)
    }

    private fun waitForAnswer() {
        val answer = compose.onNodeWithText(ANSWER, substring = true)
        compose.waitUntil(10_000) { answer.isDisplayed() }
        answer.assertIsDisplayed()
    }

    private companion object {
        const val FIRST_MODEL = "fixture-model-a"
        const val NEXT_MODEL = "fixture-model-b"
        const val COLLAPSE = "收起悬浮会话"
        const val QUESTION = "你好，请确认这条悬浮输入。\n第2行继续说明。"
        const val ANSWER = "已收到悬浮输入。"
    }
}
