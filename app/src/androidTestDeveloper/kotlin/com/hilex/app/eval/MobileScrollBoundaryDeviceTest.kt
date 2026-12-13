package com.hilex.app.eval

import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.core.model.ToolDispatchOutcome
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MobileScrollBoundaryDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val fixture = MobileInteractionFixture()
    private val targetPackage = InstrumentationRegistry.getInstrumentation().context.packageName

    @Test fun unsupportedDirectionIsNotDispatchedAndValidBackwardStillScrolls() = exercise(false)

    @Test fun negativeAcknowledgementAfterRealChangeRemainsUncertain() = exercise(true)

    private fun exercise(negativeAck: Boolean) {
        require(InstrumentationRegistry.getArguments().getString("helixScrollBoundary") == "true")
        OwnedAccessibilityBackend(app).use { backend ->
            runBlocking { backend.connectAccessibilityOnly() }
            verifyScroll(negativeAck)
        }
    }

    private fun verifyScroll(negativeAck: Boolean) {
        val report = JSONObject()
        try {
            MobileInteractionSession(app, setOf(targetPackage)).use { session ->
                launch(negativeAck)
                val before = awaitBottom(session)
                report.put("before", JSONObject(before.toString()))
                val initial = target(session)
                assertEquals(listOf("backward", "up"), directions(initial).sorted())
                if (!negativeAck) {
                    val refused =
                        session.dispatch(
                            "ui_scroll",
                            args(initial, "forward"),
                        ) as ToolDispatchOutcome.ExecutionFailed
                    assertTrue(refused.detail.startsWith("ACTION_NOT_SUPPORTED:"))
                    assertTrue(refused.sideEffectFree)
                    assertFalse(refused.requiresReview)
                    report.put(
                        "refused",
                        JSONObject()
                            .put("detail", refused.detail)
                            .put("sideEffectFree", refused.sideEffectFree)
                            .put("requiresReview", refused.requiresReview),
                    )
                    assertEquals("y=3500;calls=0", receipt(session.output("mobile_screen")))
                }
                val result = session.dispatch("ui_scroll", args(target(session), "backward"))
                if (negativeAck) {
                    val uncertain = result as ToolDispatchOutcome.ExecutionFailed
                    assertTrue(uncertain.detail.startsWith("ACTION_FAILED: Android returned false"))
                    assertTrue(uncertain.detail.contains("The effect is unknown."))
                    assertFalse(uncertain.sideEffectFree)
                    assertTrue(uncertain.requiresReview)
                    report.put(
                        "uncertain",
                        JSONObject()
                            .put("sideEffectFree", uncertain.sideEffectFree)
                            .put("requiresReview", uncertain.requiresReview),
                    )
                } else {
                    assertTrue(result is ToolDispatchOutcome.Succeeded)
                }
                SystemClock.sleep(500)
                val after = session.output("mobile_screen")
                report.put("after", JSONObject(after.toString()))
                val value = receipt(after)
                assertTrue(value.endsWith(";calls=1"))
                assertTrue(value.substringAfter("y=").substringBefore(';').toInt() < 3500)
                if (negativeAck) assertEquals("y=0;calls=1", value)
            }
        } finally {
            val directory = File(app.filesDir, "mobile-scroll-evidence").apply { mkdirs() }
            File(directory, if (negativeAck) "negative-ack.json" else "boundary.json").writeText(report.toString(2))
        }
    }

    private fun awaitBottom(session: MobileInteractionSession): JsonObject {
        var before = JsonObject(emptyMap())
        try {
            fixture.await("native bottom edge") {
                before = session.output("mobile_screen")
                before["nodes"]?.jsonArray?.any {
                    it.jsonObject["text"]?.jsonPrimitive?.content == "y=3500;calls=0"
                } == true
            }
        } catch (failure: IllegalStateException) {
            throw AssertionError("Could not observe fixture bottom edge. Last fixture snapshot: $before", failure)
        }
        return before
    }

    private fun launch(negativeAck: Boolean) {
        app.startActivity(
            Intent()
                .setComponent(ComponentName(targetPackage, ScrollBoundaryFixtureActivity::class.java.name))
                .putExtra("negativeAck", negativeAck)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        SystemClock.sleep(1000)
    }

    private fun target(session: MobileInteractionSession): JsonObject =
        session
            .output(
                "mobile_find",
                fixture.json("""{"selector":{"description":"Boundary scroll target","state":{"scrollable":true}}}"""),
            ).getValue("nodes")
            .jsonArray
            .single()
            .jsonObject

    private fun directions(node: JsonObject) =
        node.getValue("scrollDirections").jsonArray.map { it.jsonPrimitive.content }

    private fun args(
        node: JsonObject,
        direction: String,
    ) = fixture.json("""{"token":"${node.getValue("token").jsonPrimitive.content}","direction":"$direction"}""")

    private fun receipt(snapshot: JsonObject) =
        snapshot
            .getValue("nodes")
            .jsonArray
            .map { it.jsonObject }
            .single { it["description"]?.jsonPrimitive?.content == "Scroll receipt" }
            .getValue("text")
            .jsonPrimitive.content
}
