package com.hilex.app.eval

import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.sendTestMessage
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CurrentInstallVisualGestureDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val container get() = app.appContainer

    @Test
    @Suppress("LongMethod")
    fun visionScreenshotAndGestureInstallsCurrentWeChat() =
        runBlocking {
            val enabled = InstrumentationRegistry.getArguments().getString(ARG_ENABLED)
            assumeTrue(enabled != null)
            require(enabled == "true") { "$ARG_ENABLED must be true when supplied" }
            assertFalse("fixture requires WeChat to be uninstalled", isInstalled())

            val backend = OwnedAccessibilityBackend(app)
            var session: String? = null
            try {
                backend.connectForMobileTools()
                check(container.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
                val provider = builtInEvaluationProvider()
                assertTrue(container.providerService.runConnectionTest(provider, MODEL) is ProbeOutcome.Ok)
                val capability = container.providerService.runCapabilityTest(provider, MODEL)
                assertTrue("vision probe failed", capability is ProbeOutcome.Ok && capability.capabilities.vision)

                session = container.chatService.createSession("Current Install visual gesture", provider, MODEL)
                container.sessionPermissionEdit.saveSessionConfig(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    System.currentTimeMillis(),
                )
                com.hilex.app.eval
                    .selectMobileUseForTest(session, emptySet(), wholePhone = true)
                container.chatService.openSession(session)
                container.chatService.setMode(AgentMode.ACT)
                awaitMobileUseProjection(session)

                container.chatService.sendTestMessage(
                    session,
                    "The current foreground screen is the Android installer for WeChat. " +
                        "Use mobile_screen with view=image to inspect the current frame visually. " +
                        "Then click the visible Install button using ui_gesture on that same frame. " +
                        "Do not use mobile_find, ui_wait, mobile_click. " +
                        "Do not use coordinates unless they come from the screenshot you just inspected. " +
                        "After the gesture, observe the result and finish only after installation has completed.",
                )
                awaitTerminal(session)

                val turn =
                    requireNotNull(
                        container.storage.turns
                            .listBySession(session)
                            .lastOrNull(),
                    )
                val calls = container.storage.toolCalls.listByTurn(turn.id)
                assertEquals("turn did not complete", TurnState.COMPLETED.name, turn.state)
                println("VISUAL_INSTALL_CALLS=${calls.map { it.name + ":" + it.argsJson }}")
                assertTrue("nonvisual tools participated", calls.all { it.name in VISUAL_TOOLS })
                assertVisualTrace(calls)
                assertTrue(
                    "image observation missing",
                    calls.any {
                        it.name == "mobile_screen" &&
                            org.json.JSONObject(it.argsJson).optString("view") == "image"
                    },
                )
                assertTrue("ui_gesture missing", calls.any { it.name == "ui_gesture" })
                assertFalse(
                    "semantic click must not participate",
                    calls.any { it.name == "mobile_click" },
                )
                assertFalse(
                    "semantic find/wait must not participate",
                    calls.any { it.name == "mobile_find" || it.name == "ui_wait" },
                )

                val screenshotResults =
                    calls
                        .filter {
                            it.name == "mobile_screen" &&
                                org.json.JSONObject(it.argsJson).optString("view") == "image"
                        }.mapNotNull { call ->
                            container.storage.toolResults.byToolCall(call.id)?.let {
                                container.storage.toolResults.readContent(it)
                            }
                        }
                println("VISUAL_INSTALL_SCREENSHOTS=$screenshotResults")
                assertTrue(
                    "screenshot pixels were not delivered",
                    screenshotResults.any { it.contains("\"pixelsAttached\":true") },
                )
                waitUntil(60_000) { isInstalled() }
                assertTrue("visual gesture did not install WeChat", isInstalled())
            } finally {
                container.chatService.stop()
                container.chatService.closeSession()
                session?.let(::deselectMobileUseForTest)
                backend.close()
            }
        }

    private fun assertVisualTrace(calls: List<ToolCallEntity>) {
        var screenshotFrame: String? = null
        var successfulGestures = 0
        calls.forEach { call ->
            when (call.name) {
                "mobile_screen" -> {
                    if (org.json.JSONObject(call.argsJson).optString("view") == "summary") {
                        screenshotFrame = null
                        return@forEach
                    }
                    assertEquals("image", org.json.JSONObject(call.argsJson).optString("view"))
                    val result = resultContent(call)
                    assertEquals("SAVED", result["status"]?.jsonPrimitive?.content)
                    assertEquals(true, result["pixelsAttached"]?.jsonPrimitive?.booleanOrNull)
                    screenshotFrame = result["frame"]?.jsonPrimitive?.content
                    assertFalse("missing screenshot frame", screenshotFrame.isNullOrBlank())
                }

                "ui_gesture" -> {
                    val frame =
                        Json
                            .parseToJsonElement(call.argsJson)
                            .jsonObject["frame"]
                            ?.jsonPrimitive
                            ?.content
                    assertFalse("gesture before delivered screenshot", screenshotFrame.isNullOrBlank())
                    assertEquals("gesture used a different frame", screenshotFrame, frame)
                    assertEquals("DISPATCHED", resultContent(call)["status"]?.jsonPrimitive?.content)
                    assertEquals("UNVERIFIED", resultContent(call)["effectStatus"]?.jsonPrimitive?.content)
                    screenshotFrame = null
                    successfulGestures++
                }
            }
        }
        assertTrue("no successful visual gesture", successfulGestures > 0)
        val lastGesture = calls.indexOfLast { it.name == "ui_gesture" }
        assertTrue("missing post-action observation", calls.drop(lastGesture + 1).any { it.name in OBSERVATION_TOOLS })
    }

    private fun resultContent(call: ToolCallEntity): JsonObject {
        val result = requireNotNull(container.storage.toolResults.byToolCall(call.id))
        assertTrue("result was not verified: ${call.name}", result.verified)
        return Json.parseToJsonElement(requireNotNull(container.storage.toolResults.readContent(result))).jsonObject
    }

    private fun awaitMobileUseProjection(session: String) {
        waitUntil(10_000) {
            container.chatService.screen.value.openSessionId == session &&
                com.hilex.app.automation.AutomationModule
                    .scopeFor("mobile_screen", session) != null
        }
    }

    private fun awaitTerminal(session: String) {
        waitUntil(120_000) {
            container.storage.turns
                .listBySession(session)
                .lastOrNull()
                ?.let { TurnState.valueOf(it.state).isTerminal } == true
        }
    }

    private fun isInstalled(): Boolean =
        try {
            app.packageManager.getPackageInfo(WECHAT_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    private fun waitUntil(
        timeoutMillis: Long,
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (!condition() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
        check(condition()) { "condition was not met within ${timeoutMillis}ms" }
    }

    private companion object {
        const val ARG_ENABLED = "helixPackageInstallerVisualFallback"
        const val MODEL = BuiltInModel.MODEL_ID
        const val WECHAT_PACKAGE = "com.tencent.mm"
        val OBSERVATION_TOOLS = setOf("mobile_screen", "ui_apps")
        val VISUAL_TOOLS = OBSERVATION_TOOLS + "ui_gesture"
    }
}
