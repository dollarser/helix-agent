package com.hilex.app.eval

import android.app.UiAutomation
import android.graphics.Rect
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.audit.dispatchLog
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.provider.ScriptedTaskModelServer
import com.hilex.app.sendTestMessage
import com.hilex.core.model.AgentMode
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class StaleTokenTurnDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val c get() = app.appContainer
    private val fixture = MobileInteractionFixture()

    private val callbackFailure = AtomicReference<Exception>()

    @Test fun staleClickReobservesAndClicksNewTargetOnce() = runCase(clickImageTarget = true)

    @Test fun staleClickReobservesCompletedTaskWithoutClicking() = runCase(clickImageTarget = false)

    private fun runCase(clickImageTarget: Boolean) =
        runBlocking<Unit> {
            val requests = CopyOnWriteArrayList<String>()
            OwnedAccessibilityBackend(app).use { backend ->
                backend.connectAccessibilityOnly()
                ScriptedTaskModelServer(onArmedRequest = { requests.add(it) }).use { peer ->
                    peer.start()
                    val model = ScriptedTaskModelServer.MODEL_ID
                    val provider =
                        c.providerService.create(
                            ProviderDraft(
                                null,
                                "Stale click fixture",
                                ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                                NormalizedEndpoint.parse("http://127.0.0.1:${peer.port}/v1"),
                                model,
                                "{}",
                                false,
                            ),
                            null,
                        )
                    try {
                        check(c.providerService.runConnectionTest(provider) is ProbeOutcome.Ok)
                        val session = c.chatService.createSession("Stale click", provider, model)
                        try {
                            exercise(session, peer, requests, clickImageTarget)
                        } finally {
                            c.chatService.stop()
                            c.chatService.closeSession()
                            c.storage.deleteSessionPermanently(session)
                        }
                    } finally {
                        c.providerService.delete(provider)
                    }
                }
            }
        }

    private suspend fun exercise(
        session: String,
        peer: ScriptedTaskModelServer,
        requests: List<String>,
        clickImageTarget: Boolean,
    ) {
        val plugin = c.pluginService.list().single { it.native?.pluginId == "mobile-use" }
        c.pluginService.setEnabled(plugin.id, true)
        try {
            MobileUseEvaluationSelection(app).use { selection ->
                selection.select(session, emptySet(), wholePhone = true)
                selection.useMainDisplay()
                c.sessionPermissionEdit.saveSessionConfig(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    System.currentTimeMillis(),
                )
                requireWholePhoneForMobileModel(session)
                configureOwnedModelSession(c.storage, c.chatService, session, AgentMode.ACT)
                fixture.launch()
                awaitLabel("Apply fixture")
                assertEquals(0.0, fixture.number("semanticClicks"), 0.0)
                val staleProposalRequest = AtomicInteger()
                val finalText = if (clickImageTarget) "Clicked Image target once." else "The image dialog is open."
                peer.arm(recoverySteps(session, requests, staleProposalRequest, clickImageTarget), finalText)
                val goal = if (clickImageTarget) "click Image target once" else "leave the image dialog open"
                c.chatService.sendTestMessage(
                    session,
                    "Open the image dialog using Apply fixture if needed, then $goal.",
                )
                withTimeout(60_000) {
                    while (c.storage.turns.listBySession(session).singleOrNull()?.let {
                            TurnState.valueOf(it.state).isTerminal
                        } != true
                    ) {
                        delay(50)
                    }
                }
                callbackFailure.get()?.let { throw it }
                verify(session, requests, staleProposalRequest.get(), clickImageTarget, finalText)
            }
        } finally {
            c.pluginService.setEnabled(plugin.id, plugin.enabled)
        }
    }

    private fun recoverySteps(
        session: String,
        requests: List<String>,
        staleProposalRequest: AtomicInteger,
        clickImageTarget: Boolean,
    ): List<ScriptedTaskModelServer.Step> =
        buildList {
            add(step("mobile_screen") { "{}" })
            add(
                step("mobile_click") {
                    check(staleProposalRequest.compareAndSet(0, requests.size)) {
                        "Repeated stale click proposal"
                    }
                    val node = snapshotNode(session, requests.last(), "Apply fixture")
                    val token = node.getString("ref")
                    fixture.change("label")
                    awaitLabel("Different action")
                    clickArguments(token)
                },
            )
            add(
                step("mobile_screen") {
                    check(fixture.number("semanticClicks") == 0.0) { "Stale click reached the old target" }
                    fixture.change("image-target")
                    awaitImageDialogLayout()
                    "{}"
                },
            )
            if (clickImageTarget) {
                add(
                    step("mobile_click") {
                        val node = snapshotNode(session, requests.last(), "Image target")
                        clickArguments(node.getString("ref"))
                    },
                )
            }
        }

    private fun step(
        name: String,
        arguments: () -> String,
    ) = ScriptedTaskModelServer.Step(name) {
        try {
            arguments()
        } catch (error: Exception) {
            callbackFailure.compareAndSet(null, IllegalStateException("Scripted $name callback failed", error))
            throw error
        }
    }

    private fun clickArguments(token: String) = JSONObject().put("target", JSONObject().put("ref", token)).toString()

    private fun snapshotNode(
        session: String,
        request: String,
        label: String,
    ): JSONObject {
        val turn =
            c.storage.turns
                .listBySession(session)
                .single()
        val snapshot =
            c.storage.toolCalls
                .listByTurn(turn.id)
                .last { it.name == "mobile_screen" }
        val content = wireResult(session, request, snapshot)
        check(content.startsWith("[SUCCEEDED] ")) { "Snapshot failed: $content" }
        val observation = JSONObject(content.removePrefix("[SUCCEEDED] ").substringBefore("\nDelivery facts:"))
        check(observation.getString("package") == fixture.packageName)
        return observation.getJSONArray("nodes").objects().single {
            it.optString("text").equals(label, ignoreCase = true)
        }
    }

    private fun awaitImageDialogLayout() {
        val automation =
            InstrumentationRegistry.getInstrumentation().getUiAutomation(
                UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES,
            )
        val deadline = SystemClock.uptimeMillis() + 5_000
        var lastBounds: Rect? = null
        var unchangedSince = 0L
        fixture.await("settled image dialog button") {
            val root = automation.rootInActiveWindow
            val button =
                root?.findAccessibilityNodeInfosByText("Image target")?.singleOrNull {
                    it.packageName == fixture.packageName && it.isClickable && it.isVisibleToUser
                }
            val bounds = button?.let { Rect().apply(it::getBoundsInScreen) }
            val now = SystemClock.uptimeMillis()
            check(now < deadline) { "Image target did not settle in active window: $bounds" }
            if (bounds != lastBounds) {
                lastBounds = bounds
                unchangedSince = now
            }
            bounds != null && bounds.width() == 220 && bounds.height() == 100 &&
                now - unchangedSince >= 500
        }
    }

    private fun awaitLabel(label: String) {
        val automation =
            InstrumentationRegistry.getInstrumentation().getUiAutomation(
                UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES,
            )
        fixture.await("fixture button '$label'") {
            automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)?.any {
                it.packageName == fixture.packageName && it.text?.toString().equals(label, ignoreCase = true)
            } == true
        }
    }

    private suspend fun verify(
        session: String,
        requests: List<String>,
        staleProposalRequest: Int,
        clickImageTarget: Boolean,
        finalText: String,
    ) {
        val turn =
            c.storage.turns
                .listBySession(session)
                .single()
        assertEquals(TurnState.COMPLETED.name, turn.state)
        val calls =
            c.storage.toolCalls
                .listByTurn(turn.id)
                .filter { it.name != "tools_search" }
        val expected = listOf("mobile_screen", "mobile_click", "mobile_screen")
        assertEquals(if (clickImageTarget) expected + "mobile_click" else expected, calls.map { it.name })
        val stale = calls[1]
        assertEquals("FAILED", stale.state)
        assertEquals(1, dispatchLog(stale.id, turn.id).count { it.event == "tool.execution_started" })
        val feedback = wireResult(session, requests[staleProposalRequest], stale)
        assertTrue(feedback, "STALE_REF" in feedback)
        assertTrue(feedback, "observ" in feedback.lowercase())

        val observationWireId = wireId(session, calls[2])
        val observationRequest =
            requests.first { request ->
                JSONObject(request).getJSONArray("messages").objects().any {
                    it.optString("role") == "tool" && it.optString("tool_call_id") == observationWireId
                }
            }
        val newToken = snapshotNode(session, observationRequest, "Image target").getString("ref")
        assertTrue(
            newToken.isNotBlank() && newToken != JSONObject(stale.argsJson).getJSONObject("target").getString("ref"),
        )
        if (clickImageTarget) {
            val fresh = calls.last()
            assertTrue(stale.callId != fresh.callId && stale.id != fresh.id)
            assertEquals(newToken, JSONObject(fresh.argsJson).getJSONObject("target").getString("ref"))
            val receipt = wireResult(session, requests.last(), fresh)
            assertEquals(receipt, "COMPLETED", fresh.state)
            assertEquals(1, dispatchLog(fresh.id, turn.id).count { it.event == "tool.execution_started" })
            assertTrue(receipt, receipt.startsWith("[SUCCEEDED]"))
            fixture.await("image target click") { fixture.number("semanticClicks") == 1.0 }
        } else {
            assertEquals(observationRequest, requests.last())
        }
        awaitLabel("Image target")
        assertEquals(if (clickImageTarget) 1.0 else 0.0, fixture.number("semanticClicks"), 0.0)
        assertEquals("Ready", fixture.read("result"))
        assertEquals(finalText, c.accountCoreDisplayedAnswer(session, turn.id))
    }

    private fun wireId(
        session: String,
        call: ToolCallEntity,
    ): String =
        c.storage.messages
            .listBySession(session)
            .filter { it.turnId == call.turnId && it.role == "ASSISTANT" && it.kind == "TOOL_CALLS" }
            .flatMap { JSONArray(requireNotNull(c.storage.messages.readContent(it))).objects() }
            .single { it.getString("localId") == call.callId && it.getString("name") == call.name }
            .getString("id")

    private fun wireResult(
        session: String,
        request: String,
        call: ToolCallEntity,
    ): String {
        val wire = wireId(session, call)
        val messages = JSONObject(request).getJSONArray("messages").objects()
        val proposal =
            messages
                .filter { it.optString("role") == "assistant" }
                .flatMap { it.optJSONArray("tool_calls")?.objects().orEmpty() }
                .single { it.getString("id") == wire }
        if (call.name == "mobile_click") {
            val args = JSONObject(proposal.getJSONObject("function").getString("arguments"))
            check(
                args.getJSONObject("target").getString("ref") ==
                    JSONObject(call.argsJson).getJSONObject("target").getString("ref"),
            )
        }
        val content =
            messages
                .single {
                    it.optString("role") == "tool" && it.optString("tool_call_id") == wire
                }.getString("content")
        val delivery = JSONObject(content.substringAfterLast("\nDelivery facts: "))
        check(delivery.getString("callRef") == "${call.turnId}/${call.callId}")
        return content
    }

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
}
