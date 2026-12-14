package com.hilex.app.eval

import android.content.ComponentName
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter
import com.hilex.extensions.mobileuse.automation.AutomationServiceState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MobileEditableHintDeviceTest {
    @Suppress("LongMethod") // One clear/restore journey compares platform semantics with an independent native value.
    @Test
    fun clearingNativeFieldExposesEmptyValueEvenWhenPlatformTextStillShowsHint() {
        require(InstrumentationRegistry.getArguments().getString("helixEditableHint") == "true")
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val fixture = MobileInteractionFixture()
        val target = InstrumentationRegistry.getInstrumentation().context.packageName
        val center = AutomationPermissionCenter(app)
        fixture.await("accessibility connection") { center.serviceState() == AutomationServiceState.CONNECTED }
        val evidence = JSONObject()
        try {
            MobileInteractionSession(app).use { session ->
                app.startActivity(
                    Intent()
                        .setComponent(ComponentName(target, EditableHintFixtureActivity::class.java.name))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                )
                val automation =
                    InstrumentationRegistry.getInstrumentation().getUiAutomation(
                        android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES,
                    )
                automation.waitForIdle(500, 5000)
                val before = awaitFullWidthField(session, fixture, app.resources.displayMetrics.widthPixels)
                evidence.put("before", JSONObject(before.toString()))
                assertEquals(".md", before.getValue("editableValue").jsonPrimitive.content)
                assertEquals("false", before.getValue("isShowingHintText").jsonPrimitive.content)
                val ref = before.getValue("ref").jsonPrimitive.content
                val action =
                    session.output(
                        "mobile_set_text",
                        fixture.json("""{"target":{"ref":"$ref"},"value":"","after":"snapshot"}"""),
                    )
                assertEquals("sent", action.getValue("dispatch").jsonPrimitive.content)
                evidence.put("action", JSONObject(action.toString()))
                val after = requireNotNull(field(session, fixture))
                evidence.put("after", JSONObject(after.toString()))
                assertEquals("", after.getValue("editableValue").jsonPrimitive.content)
                assertEquals("", after.getValue("text").jsonPrimitive.content)
                assertEquals(".md", after.getValue("hintText").jsonPrimitive.content)
                assertEquals("true", after.getValue("isShowingHintText").jsonPrimitive.content)
                val actual = session.output("mobile_find", fixture.json("""{"selector":{"text":"length=0;value="}}"""))
                evidence.put("nativeValueReceipt", JSONObject(actual.toString()))
                assertEquals(1, actual.getValue("nodes").jsonArray.size)
                val preview =
                    action
                        .getValue(
                            "observation",
                        ).jsonObject
                        .getValue("nodes")
                        .jsonArray
                        .map { it.jsonObject }
                assertTrue(
                    preview.any {
                        it["editableValue"]?.jsonPrimitive?.content == "" &&
                            it["isShowingHintText"]?.jsonPrimitive?.content == "true"
                    },
                )
                automation.waitForIdle(500, 5000)
                val fresh = requireNotNull(field(session, fixture)).getValue("ref").jsonPrimitive.content
                val restore =
                    session.output(
                        "mobile_set_text",
                        fixture.json("""{"target":{"ref":"$fresh"},"value":".md"}"""),
                    )
                assertEquals("sent", restore.getValue("dispatch").jsonPrimitive.content)
                assertFalse(restore.containsKey("observation"))
                fixture.await("native receipt for restored extension") {
                    val readback =
                        session.output("mobile_find", fixture.json("""{"selector":{"text":"length=3;value=.md"}}"""))
                    readback.getValue("nodes").jsonArray.size == 1
                }
                val restored = requireNotNull(field(session, fixture))
                evidence.put("restored", JSONObject(restored.toString()))
                assertEquals(".md", restored.getValue("editableValue").jsonPrimitive.content)
                assertEquals("false", restored.getValue("isShowingHintText").jsonPrimitive.content)
            }
        } finally {
            val directory = File(app.filesDir, "mobile-hint-evidence").apply { mkdirs() }
            File(directory, "hint.json").writeText(evidence.toString(2))
        }
    }

    private fun awaitFullWidthField(
        session: MobileInteractionSession,
        fixture: MobileInteractionFixture,
        width: Int,
    ): JsonObject {
        var ready: JsonObject? = null
        fixture.await("full-width editable field after the activity transition") {
            val node = field(session, fixture) ?: return@await false
            val bounds = node["bounds"]?.jsonObject ?: return@await false
            // A sliding window can be visible while its field still extends beyond the display.
            val settled = bounds["left"] == JsonPrimitive(0) && bounds["right"] == JsonPrimitive(width)
            ready = node.takeIf { settled && it["visibleToUser"] == JsonPrimitive(true) && "offscreen" !in it }
            ready != null
        }
        return requireNotNull(ready)
    }

    private fun field(
        session: MobileInteractionSession,
        fixture: MobileInteractionFixture,
    ): JsonObject? =
        session
            .output(
                "mobile_find",
                fixture.json("""{"selector":{"description":"Fixture extension","state":{"editable":true}}}"""),
            )["nodes"]
            ?.jsonArray
            ?.singleOrNull()
            ?.jsonObject
}
