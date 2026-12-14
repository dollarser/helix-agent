package com.hilex.app.eval

import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.audit.dispatchLog
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter
import com.hilex.extensions.mobileuse.automation.AutomationServiceState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MobileInteractionDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val fixture = MobileInteractionFixture()

    @Test fun fixtureRenders() {
        // Do not let instrumentation kill the fresh-install host while its first database creation is in flight.
        assertTrue(
            app.appContainer.storage.turns
                .listActive()
                .isEmpty(),
        )
        fixture.launch()
        assertTrue(fixture.number("ticks") > 0)
    }

    @Test fun privilegedPatternsAndWindowBoundaries() {
        require(InstrumentationRegistry.getArguments().getString("helixMobileCloseout") == "true")
        awaitComputerAdbHelper()
        fixture.launch()
        MobileInteractionSession(app).use { session ->
            val report = exercisePatterns(session)
            save("adb-patterns", report)
            exerciseWindows(session)
            save(
                "adb",
                report
                    .put(
                        "timings",
                        session.timings,
                    ).put("windows", "keyboard,WebView,notification,dialog,rotation passed"),
            )
        }
    }

    @Test fun privilegedClickAuditsChangedBounds() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("helixAdbHelper") == "true")
        awaitComputerAdbHelper()
        fixture.launch()
        MobileInteractionSession(app).use { session ->
            assertEquals(
                "adb",
                session
                    .output("mobile_screen", buildJsonObject { put("view", "summary") })
                    .getValue("clickMatchBackend")
                    .jsonPrimitive.content,
            )
            val token = semanticToken(session)
            val initialY = fixture.number("by")
            fixture.change("shift-button")
            fixture.await("button moved 24 pixels") { fixture.number("by") == initialY + 24 }

            val outcome = session.dispatch("mobile_click", fixture.json("""{"target":{"ref":"$token"}}"""))
            assertTrue("$outcome", outcome is ToolDispatchOutcome.ExecutionFailed)
            val failure = outcome as ToolDispatchOutcome.ExecutionFailed
            assertTrue(failure.detail, failure.sideEffectFree && failure.detail.startsWith("TARGET_CHANGED"))
            assertTrue(failure.detail, "NODE_FINGERPRINT" !in failure.detail)
            assertEquals(0.0, fixture.number("semanticClicks"), 0.0)

            val callId = session.lastCallId
            fixture.await("persisted click audit for $callId") {
                val row = dispatchLog(callId).singleOrNull { it.terminal } ?: return@await false
                val detail = row.body.getValue("executionDetail").jsonObject
                assertEquals("NODE_FINGERPRINT:bounds", detail["privilegedClickReason"]?.jsonPrimitive?.content)
                true
            }
        }
    }

    @Test fun accessibilityPatternsAndTargetRevalidation() {
        require(InstrumentationRegistry.getArguments().getString("helixMobileCloseout") == "true")
        val center = AutomationPermissionCenter(app)
        fixture.await("accessibility connection") { center.serviceState() == AutomationServiceState.CONNECTED }
        fixture.launch()
        MobileInteractionSession(app).use { session ->
            val device = session.output("mobile_screen", buildJsonObject { put("view", "summary") })
            assertEquals("accessibility", device.getValue("clickMatchBackend").jsonPrimitive.content)
            val report = exercisePatterns(session)
            save("accessibility", report.put("timings", session.timings))
            exerciseSemanticLease(session)
        }
    }

    @Test fun attachedImageTapReachesFixtureButtonOnce() = verifyImageTap(windowOnly = false)

    @Test fun selectedAppCaptureMapsCroppedWindowToDisplay() = verifyImageTap(windowOnly = true)

    private fun verifyImageTap(windowOnly: Boolean) {
        require(InstrumentationRegistry.getArguments().getString("helixMobileCloseout") == "true")
        val center = AutomationPermissionCenter(app)
        fixture.await("accessibility connection") { center.serviceState() == AutomationServiceState.CONNECTED }
        fixture.launch()
        MobileInteractionSession(app).use { session ->
            if (windowOnly) session.selectWindowCaptureScope(fixture.packageName)
            fixture.change("image-target")
            fixture.await("cropped target window") {
                session
                    .output("mobile_screen", buildJsonObject { put("view", "summary") })["windowBounds"]
                    ?.jsonObject
                    ?.integer("left")
                    ?.let { it == (app.resources.displayMetrics.widthPixels - 900) / 2 } == true
            }
            val image = capture(session)
            val bounds = image.getValue("screenBounds").jsonObject
            if (windowOnly) {
                assertTrue(bounds.toString(), bounds.integer("left") > 0 && bounds.integer("top") > 0)
            } else {
                assertEquals(0, bounds.integer("left"))
                assertEquals(0, bounds.integer("top"))
                assertEquals(app.resources.displayMetrics.widthPixels, bounds.integer("right"))
            }
            val width = image.integer("imageWidth")
            val height = image.integer("imageHeight")
            assertTrue(width < image.integer("width") && height < image.integer("height"))
            val args = mappedTouch(image)
            val before = fixture.number("semanticClicks")
            val receipt = session.output("mobile_gesture", args)
            assertEquals("sent", receipt.getValue("dispatch").jsonPrimitive.content)
            assertEquals("unverified", receipt.getValue("effect").jsonPrimitive.content)
            fixture.await("one button click") { fixture.number("semanticClicks") == before + 1 }
            assertStaleImage(session, args)
            assertEquals(before + 1, fixture.number("semanticClicks"), 0.0)
            save(
                if (windowOnly) "attached-window" else "attached-image",
                JSONObject()
                    .put("before", before)
                    .put("after", fixture.number("semanticClicks"))
                    .put("captureBounds", JSONObject(bounds.toString()))
                    .put("imageWidth", image.integer("imageWidth"))
                    .put("imageHeight", image.integer("imageHeight")),
            )
        }
    }

    private fun JsonObject.integer(key: String): Int = getValue(key).jsonPrimitive.int

    private fun mappedTouch(image: JsonObject): JsonObject {
        val x = image.integer("imageWidth") / 2
        val y = image.integer("imageHeight") / 2
        val frame = image.getValue("frame")
        return fixture.json(
            """{"frame":$frame,"gesture":{"kind":"paths","strokes":[
                {"startMs":0,"durationMs":100,"points":[{"x":$x,"y":$y}]}]}}""",
        )
    }

    private fun capture(session: MobileInteractionSession): JsonObject {
        val deadline = SystemClock.elapsedRealtime() + 12_000
        do {
            val capture = session.output("mobile_screen", fixture.json("""{"view":"image"}"""))
            val status = capture.getValue("status").jsonPrimitive.content
            if (status in setOf("TARGET_CHANGED", "STALE_TOKEN", "TARGET_OR_AUTHORIZATION_CHANGED")) {
                // IME/window animations can finish after the observation; reacquire reads only, never replay input.
                println("MOBILE_CAPTURE_REOBSERVE status=$status")
                SystemClock.sleep(650)
                continue
            }
            assertEquals("Screenshot refused: $capture", "SAVED", status)
            assertTrue(
                "Screenshot did not attach pixels: $capture",
                capture["pixelsAttached"]?.jsonPrimitive?.content == "true",
            )
            return capture
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Screenshot window kept changing for 3 seconds; no gesture dispatched")
    }

    private fun gesture(
        session: MobileInteractionSession,
        pattern: String,
    ) {
        val result = session.output("mobile_gesture", fixture.json("""{"gesture":$pattern}"""))
        assertEquals("sent", result.getValue("dispatch").jsonPrimitive.content)
        assertEquals("unverified", result.getValue("effect").jsonPrimitive.content)
    }

    private fun pointClick(
        session: MobileInteractionSession,
        xKey: String,
        yKey: String,
    ) {
        val point = """{"x":${fixture.number(xKey).toInt()},"y":${fixture.number(yKey).toInt()}}"""
        val action = session.output("mobile_click", fixture.json("""{"target":{"point":$point}}"""))
        assertEquals("sent", action.getValue("dispatch").jsonPrimitive.content)
        assertEquals("unverified", action.getValue("effect").jsonPrimitive.content)
    }

    @Suppress("LongMethod") // Each independently read fixture effect is part of the same authorized journey.
    private fun exercisePatterns(session: MobileInteractionSession): JSONObject {
        val center = fixture.point("cx", "cy")
        // Exercise actual scaling above ViewConfiguration.getScaledMinimumScalingSpan().
        assertTrue("Fixture span must exceed platform threshold", fixture.number("minSpan") < 600)
        gesture(session, """{"kind":"pinch","center":$center,"span":600,"scale":1.5,"durationMs":500}""")
        val enlarged = fixture.number("scale")
        assertTrue(
            "Scale detector did not enlarge: $enlarged, pointers=${fixture.number("maxPointers")}",
            enlarged in 1.3..1.7,
        )
        gesture(session, """{"kind":"pinch","center":$center,"span":900,"scale":0.7,"durationMs":500}""")
        val reduced = fixture.number("scale") / enlarged
        assertTrue("Scale detector did not reduce: $reduced", reduced in 0.6..0.8)
        gesture(session, """{"kind":"rotate","center":$center,"span":160,"degrees":90,"durationMs":500}""")
        val rotation = fixture.number("angle")
        assertEquals(90.0, rotation, 8.0)
        val cy = fixture.number("cy")
        val strokes =
            listOf(-50, 0, 50).joinToString(",") { offset ->
                val x = fixture.number("cx") + offset
                """{"startMs":0,"durationMs":400,"points":[{"x":$x,"y":$cy},{"x":$x,"y":${cy + 150}}]}"""
            }
        gesture(session, """{"kind":"paths","strokes":[$strokes]}""")
        assertEquals(3.0, fixture.number("maxPointers"), 0.0)
        assertEquals(150.0, fixture.number("threeDy"), 10.0)
        pointClick(session, "bx", "by")
        val expected =
            session.output(
                "mobile_wait",
                fixture.json("""{"selector":{"text":"Applied fixture"},"condition":"present","timeoutMs":3000}"""),
            )
        assertEquals("FOUND", expected.getValue("status").jsonPrimitive.content)
        assertEquals(1.0, fixture.number("semanticClicks"), 0.0)
        val timeout =
            session.dispatch(
                "mobile_wait",
                fixture.json("""{"selector":{"text":"Never appears"},"condition":"present","timeoutMs":300}"""),
            )
        assertTrue("$timeout", timeout is ToolDispatchOutcome.ExecutionFailed)
        val receipt = requireNotNull((timeout as ToolDispatchOutcome.ExecutionFailed).result)
        assertEquals("WAIT_TIMEOUT", JSONObject(receipt.payload).getString("status"))
        assertEquals(1.0, fixture.number("semanticClicks"), 0.0)
        val wx = fixture.number("wx")
        val wy = fixture.number("wy")
        val swipe =
            session.output(
                "mobile_swipe",
                fixture.json("""{"from":{"x":$wx,"y":${wy + 100}},"to":{"x":$wx,"y":${wy - 100}}}"""),
            )
        assertEquals("sent", swipe.getValue("dispatch").jsonPrimitive.content)
        fixture.await("WebView scroll") { fixture.number("webY") > 20 }
        return JSONObject()
            .put("platformMinimumSpan", fixture.number("minSpan"))
            .put("enlarged", enlarged)
            .put("reducedRatio", reduced)
            .put("rotation", rotation)
            .put("threeFingerDy", fixture.number("threeDy"))
            .put("delayedResult", "FOUND")
            .put("missingResult", "WAIT_TIMEOUT without replay")
            .put("webScrollY", fixture.number("webY"))
    }

    private fun exerciseWindows(session: MobileInteractionSession) {
        fixture.change("keyboard")
        fixture.await("IME shown") { fixture.number("ime") == 1.0 }
        val taps = fixture.number("taps")
        pointClick(session, "cx", "cy")
        assertEquals(taps + 1, fixture.number("taps"), 0.0)
        session.output("mobile_system", fixture.json("""{"action":"back"}"""))
        fixture.await("IME hidden") { fixture.number("ime") == 0.0 }
        val old = mappedTouch(capture(session))
        session.output("mobile_system", fixture.json("""{"action":"notifications"}"""))
        assertStaleImage(session, old)
        awaitPackage(session, "com.android.systemui")
        session.output("mobile_system", fixture.json("""{"action":"back"}"""))
        awaitPackage(session, fixture.packageName)
        val beforeDialog = mappedTouch(capture(session))
        fixture.change("dialog")
        SystemClock.sleep(500)
        assertStaleImage(session, beforeDialog)
        session.output("mobile_system", fixture.json("""{"action":"back"}"""))
        awaitPackage(session, fixture.packageName)
        val beforeRotation = mappedTouch(capture(session))
        fixture.change("rotate")
        fixture.await("landscape") {
            fixture.number("orientation").toInt() ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
        }
        assertStaleImage(session, beforeRotation)
    }

    private fun awaitPackage(
        session: MobileInteractionSession,
        name: String,
    ) {
        fixture.await("foreground package $name") {
            session
                .output(
                    "mobile_screen",
                    buildJsonObject { put("view", "summary") },
                )["package"]
                ?.jsonPrimitive
                ?.content ==
                name
        }
    }

    private fun assertStaleImage(
        session: MobileInteractionSession,
        args: JsonObject,
    ) {
        val before = fixture.number("taps")
        val outcome = session.dispatch("mobile_gesture", args)
        assertTrue("Old image touch was not refused: $outcome", outcome is ToolDispatchOutcome.ExecutionFailed)
        val failure = outcome as ToolDispatchOutcome.ExecutionFailed
        val codes = setOf("STALE_FRAME", "TARGET_CHANGED", "NO_ACTIVE_SESSION")
        assertTrue("Unexpected refusal: $failure", failure.sideEffectFree && codes.any(failure.detail::startsWith))
        assertEquals(before, fixture.number("taps"), 0.0)
    }

    private fun exerciseSemanticLease(session: MobileInteractionSession) {
        fixture.launch()
        val retained = semanticToken(session)
        val tick = fixture.number("ticks")
        fixture.await("unrelated comment update") { fixture.number("ticks") > tick }
        SystemClock.sleep(100)
        val result = session.output("mobile_click", fixture.json("""{"target":{"ref":"$retained"}}"""))
        assertEquals("sent", result.getValue("dispatch").jsonPrimitive.content)
        fixture.await("semantic click effect") { fixture.number("semanticClicks") == 1.0 }
        val changed = semanticToken(session)
        fixture.change("label")
        SystemClock.sleep(250)
        assertSemanticRefused(session, changed)
        assertEquals(1.0, fixture.number("semanticClicks"), 0.0)
        fixture.launch()
        val covered = semanticToken(session)
        fixture.change("cover")
        SystemClock.sleep(250)
        assertSemanticRefused(session, covered)
        assertEquals(0.0, fixture.number("semanticClicks"), 0.0)
        save(
            "semantic",
            JSONObject()
                .put("unrelatedComments", "sent and one verified click")
                .put("changedLabel", "STALE_REF")
                .put("cover", "STALE_REF"),
        )
    }

    private fun semanticToken(session: MobileInteractionSession): String {
        val deadline = SystemClock.elapsedRealtime() + 12_000
        var last = ""
        fixture.await("scheduled comment updates after launch") { fixture.number("ticks") >= 4 }
        do {
            val result = session.output("mobile_screen")
            last = result.toString()
            val node =
                result["nodes"]
                    ?.jsonArray
                    ?.map { it.jsonObject }
                    ?.singleOrNull { it["text"]?.jsonPrimitive?.content == "Apply fixture" }
            val bounds = node?.get("bounds")?.jsonObject
            if (bounds != null && bounds.integer("left") == 0 &&
                bounds.integer("right") == app.resources.displayMetrics.widthPixels
            ) {
                return node.getValue("ref").jsonPrimitive.content
            }
            check(
                result["status"]?.jsonPrimitive?.content in setOf("SUCCESS", "TARGET_CHANGED", "TARGET_UNAVAILABLE"),
            ) {
                "Semantic observation refused: $result"
            }
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Fixture semantic button did not become observable: $last")
    }

    private fun assertSemanticRefused(
        session: MobileInteractionSession,
        token: String,
    ) {
        val result = session.dispatch("mobile_click", fixture.json("""{"target":{"ref":"$token"}}"""))
        assertTrue("Expected stale semantic token: $result", result is ToolDispatchOutcome.ExecutionFailed)
        val failure = result as ToolDispatchOutcome.ExecutionFailed
        assertTrue(
            "Unexpected semantic refusal: $failure",
            failure.sideEffectFree && failure.detail.startsWith("STALE_REF"),
        )
    }

    private fun save(
        name: String,
        report: JSONObject,
    ) {
        val dir = File(app.filesDir, "mobile-interaction-evidence").apply { mkdirs() }
        File(dir, "$name.json").writeText(report.toString(2))
    }
}
