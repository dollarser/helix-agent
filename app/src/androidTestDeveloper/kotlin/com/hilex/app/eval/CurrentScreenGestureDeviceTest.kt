package com.hilex.app.eval

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.core.model.AgentMode
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.ToolName
import com.hilex.core.policy.DataOrigin
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter
import com.hilex.tools.framework.ToolDispatchRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicit coordinate fixture, supplied only after inspecting the emulator's current screenshot. */
class CurrentScreenGestureDeviceTest {
    @Test
    @Suppress("LongMethod") // One bounded action with original profile and grant restoration.
    fun tapObservedTargetThroughDispatcher() {
        val args = InstrumentationRegistry.getArguments()
        val snapshotOnly = args.getString("helixSnapshotOnly") == "true"
        assumeTrue(snapshotOnly || args.getString("helixObservedTap") == "true")
        val x = args.getString("x")?.toInt() ?: 0
        val y = args.getString("y")?.toInt() ?: 0
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val c = app.appContainer
        val center = AutomationPermissionCenter(app)
        val session = "observed-tap-${System.nanoTime()}"
        val turn = "$session-turn"

        c.storage.sessions.create(session, "Observed gesture fixture", null, null, System.currentTimeMillis())
        c.storage.turns.start(turn, session, System.currentTimeMillis())
        try {
            check(c.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
            c.pluginService.catalog.select(
                session,
                c.pluginService
                    .list()
                    .single { it.native?.pluginId == "mobile-use" }
                    .id,
                true,
            )
            c.sessionPermissionEdit.saveSessionConfig(
                session,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                System.currentTimeMillis(),
            )
            check(
                com.hilex.app.eval
                    .selectMobileUseForTest(session, emptySet(), true),
            )

            var sequence = 0

            fun dispatch(
                name: String,
                arguments: JsonObject,
            ): ToolDispatchOutcome =
                c.toolPipeline.dispatcher.dispatch(
                    ToolDispatchRequest(
                        toolCallId = "$session-${++sequence}-$name",
                        turnId = turn,
                        sessionId = session,
                        toolName = ToolName(name),
                        toolVersion = requireNotNull(c.toolPipeline.resolveLatest(name)).version,
                        args = arguments,
                        mode = AgentMode.ACT,
                        profile = SafetyProfile.ADVANCED,
                        executionTarget = ExecutionTargetType.LOCAL_ANDROID,
                        dataOrigin = DataOrigin.WORKSPACE,
                        scope = requireNotNull(center.conversationGrant(session)).scope,
                        uiToken = "chat:$turn",
                    ),
                )

            val device = readWhenReady("summary", "READY", ::dispatch)
            println("OBSERVED_DEVICE=$device")
            val semantic = readWhenReady("tree", "SUCCESS", ::dispatch)
            println("OBSERVED_SEMANTIC=${semantic.result.payload}")
            if (snapshotOnly) {
                assertTrue("$semantic", semantic is ToolDispatchOutcome.Succeeded)
                val result =
                    Json
                        .parseToJsonElement(
                            semantic.result.payload,
                        ).jsonObject
                assertTrue(result.getValue("status").jsonPrimitive.content == "SUCCESS")
                assertTrue(result.getValue("backend").jsonPrimitive.content in setOf("root", "shizuku"))
                args.getString("helixClickLabel")?.let { label ->
                    val found =
                        dispatch(
                            "mobile_find",
                            buildJsonObject { put("selector", buildJsonObject { put("text", label) }) },
                        )
                    assertTrue("$found", found is ToolDispatchOutcome.Succeeded)
                    val payload =
                        Json
                            .parseToJsonElement(
                                (found as ToolDispatchOutcome.Succeeded).result.payload,
                            ).jsonObject
                    val token =
                        requireNotNull(
                            payload
                                .getValue("nodes")
                                .jsonArray
                                .single()
                                .jsonObject["ref"],
                        ) {
                            "Missing unique click target: $payload"
                        }.jsonPrimitive.content
                    val clicked =
                        dispatch(
                            "mobile_click",
                            buildJsonObject { put("target", buildJsonObject { put("ref", token) }) },
                        )
                    assertTrue("$clicked", clicked is ToolDispatchOutcome.Succeeded)
                    println("SEMANTIC_NODE_ACTION=$clicked")
                }
                return
            }
            println("OBSERVED_DEVICE=$device")
            val capture = dispatch("mobile_screen", buildJsonObject { put("view", "image") })
            assertTrue("$capture", capture is ToolDispatchOutcome.Succeeded)
            val capturedFrame =
                Json
                    .parseToJsonElement((capture as ToolDispatchOutcome.Succeeded).result.payload)
                    .jsonObject
                    .getValue("frame")
                    .jsonPrimitive.content
            val gesture =
                dispatch(
                    "ui_gesture",
                    Json
                        .parseToJsonElement(
                            """{"frame":"$capturedFrame","coordinateSpace":"screen","strokes":[
                                {"points":[{"x":$x,"y":$y}],"durationMillis":100}]}""",
                        ).jsonObject,
                )
            println("OBSERVED_GESTURE=$gesture")
            assertTrue("$gesture", gesture is ToolDispatchOutcome.Succeeded)
        } finally {
            com.hilex.app.eval
                .deselectMobileUseForTest(session)
            c.storage.deleteSessionPermanently(session)
        }
    }

    private fun readWhenReady(
        view: String,
        expected: String,
        dispatch: (String, JsonObject) -> ToolDispatchOutcome,
    ): ToolDispatchOutcome.Succeeded {
        val deadline = android.os.SystemClock.elapsedRealtime() + 5_000
        var outcome: ToolDispatchOutcome
        do {
            outcome = dispatch("mobile_screen", buildJsonObject { put("view", view) })
            if (outcome is ToolDispatchOutcome.Succeeded) {
                val status =
                    Json
                        .parseToJsonElement(outcome.result.payload)
                        .jsonObject["status"]
                        ?.jsonPrimitive
                        ?.content
                if (status == expected) return outcome
            }
            android.os.SystemClock.sleep(100)
        } while (android.os.SystemClock.elapsedRealtime() < deadline)
        error("$view did not become $expected: $outcome")
    }
}
