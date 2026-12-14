package com.hilex.app.eval

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter
import com.hilex.extensions.mobileuse.automation.AutomationServiceState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runners.MethodSorters
import java.io.File

/** Bounded local reproduction: callback completion and received touch/long-click effects are separate facts. */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class MobileLongPressDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val fixture = MobileInteractionFixture()

    @Test fun accessibilityHoldAndSemanticSelectionHaveDistinctOutcomes() {
        require(InstrumentationRegistry.getArguments().getString("helixLongPress") == "true")
        val center = AutomationPermissionCenter(app)
        fixture.await("accessibility connection") { center.serviceState() == AutomationServiceState.CONNECTED }
        val report = JSONArray()
        try {
            MobileInteractionSession(app).use { session ->
                for (duration in listOf(700, 900, 1300, 1800)) {
                    report.put(holdDocument(session, duration))
                }
            }
        } finally {
            val directory = File(app.filesDir, "mobile-long-press-evidence").apply { mkdirs() }
            File(directory, "documents.json").writeText(report.toString(2))
        }
        assertEquals(4, report.length())
        val last = report.getJSONObject(report.length() - 1)
        val reference = LongPressReferenceInput.compare(last.getInt("x"), last.getInt("y"))
        File(app.filesDir, "mobile-long-press-evidence/reference.json").writeText(reference.toString(2))
        for (index in 0 until report.length()) {
            val dispatch = report.getJSONObject(index).getJSONObject("dispatch")
            assertEquals("sent", dispatch.getString("dispatch"))
            assertEquals("unverified", dispatch.getString("effect"))
        }
        verifySemanticSelection()
    }

    private fun prepareDocument(session: MobileInteractionSession): JsonObject {
        app.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(
                    Uri.parse("content://com.android.externalstorage.documents/root/primary"),
                    "vnd.android.document/root",
                ).setPackage("com.google.android.documentsui")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        SystemClock.sleep(1000)
        LongPressReferenceInput.openFixtureDirectory()
        var snapshot: JsonObject? = null
        fixture.await("DocumentsUI file after folder navigation") {
            snapshot = session.output("mobile_screen")
            snapshot?.get("nodes")?.jsonArray?.any {
                it.jsonObject["text"]?.jsonPrimitive?.content == "helix_long_press_fixture.jpg"
            } == true
        }
        SystemClock.sleep(300)
        return checkNotNull(snapshot)
    }

    private fun holdDocument(
        session: MobileInteractionSession,
        duration: Int,
    ): JSONObject {
        val nodes = prepareDocument(session).getValue("nodes").jsonArray.map { it.jsonObject }
        val label = nodes.single { it["text"]?.jsonPrimitive?.content == "helix_long_press_fixture.jpg" }
        val target =
            if (duration == 700) {
                label
            } else {
                nodes.single { node ->
                    node["resourceId"]?.jsonPrimitive?.content == "com.google.android.documentsui:id/item_root" &&
                        node.screenRect().contains(label.screenRect())
                }
            }
        val bounds = target.getValue("bounds").jsonObject

        fun coordinate(key: String) =
            bounds
                .getValue(key)
                .jsonPrimitive.content
                .toInt()
        val x = (coordinate("left") + coordinate("right")) / 2
        val y = (coordinate("top") + coordinate("bottom")) / 2
        val device = observeDevice(session)
        assertEquals("accessibility", device.getValue("clickMatchBackend").jsonPrimitive.content)
        val result = holdPoint(session, """{"x":$x,"y":$y}""", duration)
        val expectation =
            """{"condition":"present","selector":{"text":"selected","match":"contains"},"timeoutMs":1000}"""
        val outcome = session.dispatch("mobile_wait", fixture.json(expectation))
        val wait =
            when (outcome) {
                is ToolDispatchOutcome.Succeeded -> {
                    outcome.result.payload
                }

                is ToolDispatchOutcome.ExecutionFailed -> {
                    requireNotNull(outcome.result).payload.also {
                        check(JSONObject(it).getString("status") == "WAIT_TIMEOUT")
                    }
                }

                else -> {
                    error("Unexpected wait outcome: $outcome")
                }
            }
        val after = session.output("mobile_screen")
        return JSONObject()
            .put("durationMs", duration)
            .put("x", x)
            .put("y", y)
            .put("dispatch", JSONObject(result.toString()))
            .put("wait", JSONObject(wait.toString()))
            .put("snapshot", JSONObject(after.toString()))
    }

    private fun holdPoint(
        session: MobileInteractionSession,
        point: String,
        duration: Int,
    ): JsonObject =
        session.output(
            "mobile_gesture",
            fixture.json(
                """{"gesture":{"kind":"paths","strokes":[{"startMs":0,"durationMs":$duration,"points":[$point]}]}}""",
            ),
        )

    private fun verifySemanticSelection() {
        MobileInteractionSession(app).use { session ->
            observeDevice(session)
            SystemClock.sleep(1000)
            val snapshot = session.output("mobile_screen")
            File(app.filesDir, "mobile-long-press-evidence/semantic-before.json").writeText(snapshot.toString())
            assertTrue(
                snapshot.getValue("nodes").jsonArray.none {
                    it.jsonObject["text"]?.jsonPrimitive?.content == "1 selected"
                },
            )
            val target =
                snapshot.getValue("nodes").jsonArray.map { it.jsonObject }.single {
                    it["resourceId"]?.jsonPrimitive?.content == "com.google.android.documentsui:id/item_root"
                }
            assertTrue(target.getValue("actions").jsonArray.any { it.jsonPrimitive.content == "mobile_long_press" })
            val token = target.getValue("ref").jsonPrimitive.content
            val action = session.output("mobile_long_press", fixture.json("""{"target":{"ref":"$token"}}"""))
            val expectation =
                """{"condition":"present","selector":{"text":"1 selected","match":"exact"},"timeoutMs":3000}"""
            val wait = session.output("mobile_wait", fixture.json(expectation))
            val evidence =
                JSONObject()
                    .put("before", JSONObject(snapshot.toString()))
                    .put("action", JSONObject(action.toString()))
                    .put("after", JSONObject(wait.toString()))
            File(app.filesDir, "mobile-long-press-evidence/semantic.json").writeText(evidence.toString(2))
            assertEquals("sent", action.getValue("dispatch").jsonPrimitive.content)
            assertEquals("FOUND", wait.getValue("status").jsonPrimitive.content)
        }
    }

    private fun JsonObject.screenRect(): android.graphics.Rect {
        val bounds = getValue("bounds").jsonObject

        fun edge(key: String) =
            bounds
                .getValue(key)
                .jsonPrimitive.content
                .toInt()
        return android.graphics.Rect(edge("left"), edge("top"), edge("right"), edge("bottom"))
    }

    private fun observeDevice(session: MobileInteractionSession): JsonObject {
        var observed: JsonObject? = null
        fixture.await("read-only device target ready") {
            observed = session.output("mobile_screen", buildJsonObject { put("view", "summary") })
            observed?.get("status")?.jsonPrimitive?.content == "READY"
        }
        return checkNotNull(observed)
    }

    @Test fun physicalPointClickAndLongPressReachDistinctNativeCallbacks() {
        require(InstrumentationRegistry.getArguments().getString("helixLongPress") == "true")
        OwnedAccessibilityBackend(app).use { backend ->
            kotlinx.coroutines.runBlocking {
                app.runtimeRecoveryReady.await()
                backend.connectForMobileTools()
            }
            MobileInteractionSession(app).use { session ->
                fixture.launch()
                fixture.change("reset-touch")
                fixture.await("touch counters cleared") {
                    fixture.number("semanticClicks") == 0.0 && fixture.number("longPresses") == 0.0
                }
                val x = fixture.number("bx").toInt()
                val y = fixture.number("by").toInt()
                val target = fixture.json("""{"target":{"point":{"x":$x,"y":$y}}}""")
                session.output("mobile_click", target)
                fixture.await("native click") { fixture.number("semanticClicks") == 1.0 }
                observeDevice(session)
                session.output("mobile_long_press", target)
                fixture.await("native long click") { fixture.number("longPresses") == 1.0 }
                assertEquals(1.0, fixture.number("semanticClicks"), 0.0)
            }
        }
    }

    @Test fun accessibilityHoldReachesNativeLongClick() {
        require(InstrumentationRegistry.getArguments().getString("helixLongPress") == "true")
        val center = AutomationPermissionCenter(app)
        fixture.await("accessibility connection") { center.serviceState() == AutomationServiceState.CONNECTED }
        val report = JSONArray()
        try {
            MobileInteractionSession(app).use { session ->
                fixture.launch()
                observeDevice(session)
                SystemClock.sleep(1000)
                for (duration in listOf(700, 900, 1300, 1800)) {
                    fixture.change("reset-touch")
                    fixture.await("cleared touch evidence") { fixture.read("touchEvents") == "[]" }
                    val device = observeDevice(session)
                    assertEquals("accessibility", device.getValue("clickMatchBackend").jsonPrimitive.content)
                    val result = holdPoint(session, fixture.point("bx", "by"), duration)
                    SystemClock.sleep(100)
                    report.put(
                        JSONObject()
                            .put("durationMs", duration)
                            .put("dispatch", result.getValue("dispatch").jsonPrimitive.content)
                            .put("longPresses", fixture.number("longPresses"))
                            .put("clicks", fixture.number("semanticClicks"))
                            .put("events", JSONArray(fixture.read("touchEvents"))),
                    )
                }
            }
        } finally {
            val directory = File(app.filesDir, "mobile-long-press-evidence").apply { mkdirs() }
            File(directory, "native.json").writeText(report.toString(2))
        }
        assertEquals(4, report.length())
        for (index in 0 until report.length()) {
            val result = report.getJSONObject(index)
            assertEquals("sent", result.getString("dispatch"))
            assertTrue(result.toString(), result.getDouble("longPresses") == 1.0 && result.getDouble("clicks") == 0.0)
        }
    }
}
