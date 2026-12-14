package com.hilex.app.eval

import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.submitLiveTestMessage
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
                requireWholePhoneForMobileModel(session)

                val turnId =
                    container.chatService.submitLiveTestMessage(
                        session,
                        "The current foreground screen is the Android installer for WeChat. " +
                            "Use mobile_screen with view=image to inspect the current frame visually. " +
                            "Then click the visible Install button using mobile_gesture with one short, single-point " +
                            "path in screenshot pixels and the image frame. " +
                            "Do not use coordinates unless they come from the screenshot you just inspected. " +
                            "After the gesture, observe the result and finish only after installation has completed.",
                    )
                val turn = awaitModelTurnOutcome(container.storage, turnId)
                val calls = container.storage.toolCalls.listByTurn(turn.id)
                assertEquals("turn did not complete", TurnState.COMPLETED.name, turn.state)
                println("VISUAL_INSTALL_CALLS=${calls.map { it.name + ":" + it.argsJson }}")
                assertVisualTrace(calls)
                assertTrue(
                    "image observation missing",
                    calls.any {
                        it.name == "mobile_screen" &&
                            org.json.JSONObject(it.argsJson).optString("view") == "image"
                    },
                )
                assertTrue("mobile_gesture missing", calls.any { it.name == "mobile_gesture" })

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
                session?.let { owned ->
                    stopAndJoinOwnedVisualCase(container, owned)
                    if (container.chatService.screen.value.openSessionId == owned) container.chatService.closeSession()
                    deselectMobileUseForTest(owned)
                }
                backend.close()
            }
        }

    private fun assertVisualTrace(calls: List<ToolCallEntity>) {
        var imageFrame: String? = null
        var successfulGestures = 0
        calls.forEach { call ->
            when (call.name) {
                "mobile_screen" -> {
                    if (org.json.JSONObject(call.argsJson).optString("view") != "image" || call.state != "COMPLETED") {
                        return@forEach
                    }
                    val result = resultContent(call)
                    assertEquals("SAVED", result["status"]?.jsonPrimitive?.content)
                    assertEquals(true, result["pixelsAttached"]?.jsonPrimitive?.booleanOrNull)
                    imageFrame = result.getValue("frame").jsonPrimitive.content
                }

                "mobile_gesture" -> {
                    if (call.state != "COMPLETED") return@forEach
                    val args = Json.parseToJsonElement(call.argsJson).jsonObject
                    assertEquals(
                        "paths",
                        args
                            .getValue("gesture")
                            .jsonObject
                            .getValue("kind")
                            .jsonPrimitive.content,
                    )
                    assertEquals(imageFrame, args.getValue("frame").jsonPrimitive.content)
                    val receipt = resultContent(call)
                    assertEquals("sent", receipt["dispatch"]?.jsonPrimitive?.content)
                    assertEquals("unverified", receipt["effect"]?.jsonPrimitive?.content)
                    imageFrame = null
                    successfulGestures++
                }
            }
        }
        assertTrue("no successful visual gesture", successfulGestures > 0)
        val lastGesture = calls.indexOfLast { it.name == "mobile_gesture" }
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
        val OBSERVATION_TOOLS = setOf("mobile_screen", "mobile_apps")
    }
}
