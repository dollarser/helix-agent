package com.hilex.app.eval

import android.content.ComponentName
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter
import com.hilex.extensions.mobileuse.automation.AutomationServiceState
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MobilePostActionPreviewDeviceTest {
    @Test fun requestedClickObservationCanBeExpandedWithFreshReads() {
        require(InstrumentationRegistry.getArguments().getString("helixPostActionPreview") == "true")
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
                        .setComponent(ComponentName(target, ScrollBoundaryFixtureActivity::class.java.name))
                        .putExtra("densePreview", true)
                        .putExtra("waitScopeTargets", true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                )
                fixture.await("bottom edge with dense visible content") {
                    session.output("mobile_screen")["nodes"]?.jsonArray?.any {
                        it.jsonObject["text"]?.jsonPrimitive?.content == "y=3500;calls=0"
                    } == true
                }
                verifyPreview(session, fixture, evidence)
            }
        } finally {
            val directory = File(app.filesDir, "mobile-preview-evidence").apply { mkdirs() }
            File(directory, "preview.json").writeText(evidence.toString(2))
        }
    }

    private fun verifyPreview(
        session: MobileInteractionSession,
        fixture: MobileInteractionFixture,
        evidence: JSONObject,
    ) {
        val args =
            fixture.json(
                """{"target":{"selector":{"description":"Preview label 0"}},"after":"snapshot"}""",
            )
        val result = session.output("mobile_click", args)
        evidence.put("click", JSONObject(result.toString()))
        assertEquals("sent", result.getValue("dispatch").jsonPrimitive.content)
        val preview = result.getValue("observation").jsonObject
        val returned = preview.getValue("nodes").jsonArray.size
        assertTrue(returned in 1..32)
        assertEquals(returned, preview.getValue("returnedNodeCount").jsonPrimitive.int)
        assertTrue(preview.getValue("capturedNodeCount").jsonPrimitive.int > 32)
        assertTrue(
            preview.getValue("truncationReasons").jsonArray.any {
                it.jsonPrimitive.content ==
                    "OUTPUT_LIMIT"
            },
        )
        val wider = session.output("mobile_screen")
        evidence.put("wider", JSONObject(wider.toString()))
        assertTrue(wider.getValue("nodes").jsonArray.size > 32)
        assertEquals(
            wider.getValue("nodes").jsonArray.size,
            wider.getValue("returnedNodeCount").jsonPrimitive.int,
        )
        val found = session.output("mobile_find", fixture.json("""{"selector":{"description":"Preview label 39"}}"""))
        evidence.put("target", JSONObject(found.toString()))
        assertEquals(1, found.getValue("nodes").jsonArray.size)
    }
}
