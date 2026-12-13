package com.hilex.app.eval

import android.content.ComponentName
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.audit.dispatchLog
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Opt-in native accessibility observations through the production Dispatcher; never dispatches clicks. */
class MobileWaitScopeDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val fixture = MobileInteractionFixture()
    private val target = InstrumentationRegistry.getInstrumentation().context.packageName

    @Test fun launchedFixtureWindowAndRequestedControlAreVerifiedSeparately() =
        kotlinx.coroutines.runBlocking {
            app.runtimeRecoveryReady.await()
            OwnedAccessibilityBackend(app).use { backend ->
                backend.connectForMobileTools()
                androidx.test.core.app.ActivityScenario.launch(com.hilex.app.MainActivity::class.java).use {
                    MobileInteractionSession(app, setOf(app.packageName, target)).use { session ->
                        val scope = buildJsonObject { put("packageName", target) }
                        val launch = session.output("ui_launch", scope)
                        assertEquals("DISPATCHED", launch.getValue("status").jsonPrimitive.content)
                        val visible =
                            session.output(
                                "ui_wait",
                                buildJsonObject {
                                    put("packageName", target)
                                    put("maxResults", 51)
                                    put("timeoutMillis", 10_000)
                                },
                            )
                        assertWaitSchema(visible)
                        assertEquals(50, visible.getValue("maxResults").jsonPrimitive.int)
                        assertEquals(
                            visible["status"].toString(),
                            "FOUND",
                            visible.getValue("waitStatus").jsonPrimitive.content,
                        )
                        assertEquals(target, visible.getValue("targetPackage").jsonPrimitive.content)
                        val selector =
                            buildJsonObject {
                                put("packageName", target)
                                put("text", "missing fixture button")
                                put("timeoutMillis", 700)
                            }
                        val missing = session.output("ui_wait", selector)
                        assertEquals("TIMED_OUT", missing.getValue("waitStatus").jsonPrimitive.content)
                    }
                }
            }
        }

    @Test fun oversizedWaitWindowReturnsBothFixtureMatches() =
        kotlinx.coroutines.runBlocking {
            app.runtimeRecoveryReady.await()
            OwnedAccessibilityBackend(app).use { backend ->
                backend.connectForMobileTools()
                MobileInteractionSession(app, setOf(target)).use { session ->
                    val visibleTargets = java.util.concurrent.CompletableFuture<Int>()
                    launchWaitFixture(
                        object : android.os.ResultReceiver(null) {
                            override fun onReceiveResult(
                                resultCode: Int,
                                resultData: android.os.Bundle?,
                            ) {
                                visibleTargets.complete(resultCode)
                            }
                        },
                    )
                    assertEquals(2, visibleTargets.get(20, java.util.concurrent.TimeUnit.SECONDS).toInt())
                    val output =
                        session.output(
                            "ui_wait",
                            buildJsonObject {
                                put("packageName", target)
                                put("text", "Wait duplicate target")
                                put("maxResults", 51)
                            },
                        )
                    assertWaitSchema(output)
                    InstrumentationRegistry.getArguments().getString("helixBackend")?.let { expected ->
                        assertEquals(expected, output.getValue("backend").jsonPrimitive.content)
                    }
                    assertEquals(50, output.getValue("maxResults").jsonPrimitive.int)
                    assertEquals(output.toString(), "FOUND", output.getValue("waitStatus").jsonPrimitive.content)
                    assertEquals(target, output.getValue("targetPackage").jsonPrimitive.content)
                    assertEquals(2, output.getValue("matchCount").jsonPrimitive.int)
                    assertEquals(2, output.getValue("returnedNodeCount").jsonPrimitive.int)
                    assertEquals(2, output.getValue("nodes").jsonArray.size)
                }
            }
        }

    @Test fun limitedDuplicateTargetsDoNotSuggestUniqueClick() =
        exercise("duplicate-targets") { session, evidence ->
            val selector = fixture.json("""{"text":"Wait duplicate target"}""")
            val before = session.output("mobile_find", buildJsonObject { put("selector", selector) })
            evidence.put("before", JSONObject(before.toString()))
            val nodes = before.getValue("nodes").jsonArray
            assertEquals(2, nodes.size)
            assertTrue(
                nodes.all {
                    it.jsonObject
                        .getValue("clickable")
                        .jsonPrimitive.boolean
                },
            )
            val targets =
                nodes.map {
                    it.jsonObject
                        .getValue("ref")
                        .jsonPrimitive.content
                }
            assertTrue(targets.all { it.isNotBlank() })
            assertEquals(2, targets.distinct().size)

            val partialName = fixture.json("""{"text":"Wait duplicate","match":"contains"}""")
            val found = session.output("mobile_find", buildJsonObject { put("selector", partialName) })
            val waited = session.output("ui_wait", partialName)
            assertEquals(2, found.getValue("observedMatches").jsonPrimitive.int)
            assertTrue(found.getValue("captureComplete").jsonPrimitive.boolean)
            assertFalse(found.getValue("hasMoreResults").jsonPrimitive.boolean)
            assertEquals(2, waited.getValue("matchCount").jsonPrimitive.int)
            assertFalse(waited.getValue("truncated").jsonPrimitive.boolean)
            assertFalse(waited.containsKey("suggestedClickToken"))
            assertWaitSchema(waited)

            fun waitForPackage(packageName: String) =
                session.output(
                    "ui_wait",
                    fixture.json("""{"text":"Wait duplicate target","maxResults":1,"packageName":"$packageName"}"""),
                )
            val mismatch = waitForPackage("com.other.app")
            assertEquals("PACKAGE_MISMATCH", mismatch.getValue("waitStatus").jsonPrimitive.content)
            assertTrue(mismatch.getValue("nodes").jsonArray.isEmpty())
            assertFalse(mismatch.containsKey("targetPackage"))
            assertWaitSchema(mismatch)
            val output = waitForPackage(target)
            evidence.put("wait", JSONObject(output.toString()))
            assertEquals("FOUND", output.getValue("waitStatus").jsonPrimitive.content)
            assertEquals(2, output.getValue("matchCount").jsonPrimitive.int)
            assertEquals(1, output.getValue("returnedNodeCount").jsonPrimitive.int)
            assertEquals(1, output.getValue("nodes").jsonArray.size)
            assertEquals(1, output.getValue("maxResults").jsonPrimitive.int)
            assertTrue(output.getValue("ambiguous").jsonPrimitive.boolean)
            assertLimitedCompleteCapture(output)
            assertFalse(output.containsKey("suggestedClickToken"))
            assertWaitSchema(output)
            val after = session.output("mobile_find", buildJsonObject { put("selector", selector) })
            evidence.put("after", JSONObject(after.toString()))
            // Each native click listener changes its label, so both unchanged labels also witness no click.
            assertEquals(2, after.getValue("observedMatches").jsonPrimitive.int)
            assertEquals(2, after.getValue("nodes").jsonArray.size)
        }

    @Test fun clickMatchMissesCorrelateWithPersistedPollEvidenceWithoutClicking() =
        exercise("click-match-misses") { session, evidence ->
            val labels = fixture.json("""{"text":"Wait duplicate target"}""")

            fun unchangedLabels() =
                session
                    .output("mobile_find", buildJsonObject { put("selector", labels) })
                    .getValue("observedMatches")
                    .jsonPrimitive.int
            assertEquals(2, unchangedLabels())
            val callIds = mutableSetOf<String>()
            for (wait in listOf(false, true)) {
                val args =
                    buildJsonObject {
                        put(
                            "target",
                            fixture.json("""{"selector":{"text":"Wait duplicate target","description":"absent"}}"""),
                        )
                        if (wait) put("timeoutMs", 1500)
                    }
                val outcome = session.dispatch("mobile_click", args)
                assertTrue("$outcome", outcome is ToolDispatchOutcome.ExecutionFailed)
                val failure = outcome as ToolDispatchOutcome.ExecutionFailed
                val reason = if (wait) "BOUNDED_WAIT_EXPIRED" else "IMMEDIATE_ZERO_MATCHES"
                val id = session.lastCallId
                assertTrue(callIds.add(id))
                assertTrue(failure.detail, failure.sideEffectFree && reason in failure.detail)
                val audit = dispatchLog(id).single { it.terminal }
                assertEquals(id, audit.callId)
                assertEquals(
                    "mobile_click",
                    audit.record
                        .getValue("toolName")
                        .jsonPrimitive.content,
                )
                val detail = audit.body.getValue("executionDetail").jsonObject
                assertEquals(setOf("clickMatchReason", "pollCount", "finalCaptureTruncated"), detail.keys)
                assertEquals(reason, detail.getValue("clickMatchReason").jsonPrimitive.content)
                assertFalse(detail.getValue("finalCaptureTruncated").jsonPrimitive.boolean)
                val polls = detail.getValue("pollCount").jsonPrimitive.int
                if (wait) assertTrue("polls=$polls", polls > 1) else assertEquals(1, polls)
                assertTrue(failure.detail, "pollCount=$polls." in failure.detail)
                assertTrue(failure.detail, "finalCaptureTruncated=false" in failure.detail)
                assertEquals(2, unchangedLabels())
                evidence.put(id, JSONObject(detail.toString()))
            }
        }

    @Test fun defaultLimitReportsCompleteCaptureAndLimitedQuery() =
        exercise("default-limit") { session, evidence ->
            val output =
                session.output(
                    "ui_wait",
                    fixture.json("""{"condition":"stable","stableMillis":200,"timeoutMillis":5000}"""),
                )
            evidence.put("wait", JSONObject(output.toString()))
            assertEquals("STABLE", output.getValue("waitStatus").jsonPrimitive.content)
            val captured = output.getValue("capturedNodeCount").jsonPrimitive.int
            assertTrue(captured > 20)
            assertEquals(captured, output.getValue("matchCount").jsonPrimitive.int)
            assertEquals(20, output.getValue("returnedNodeCount").jsonPrimitive.int)
            assertEquals(20, output.getValue("nodes").jsonArray.size)
            assertEquals(20, output.getValue("maxResults").jsonPrimitive.int)
            assertLimitedCompleteCapture(output)
            assertFalse(output.containsKey("suggestedClickToken"))
            assertWaitSchema(output)
        }

    private fun assertLimitedCompleteCapture(output: JsonObject) {
        assertFalse(output.getValue("captureTruncated").jsonPrimitive.boolean)
        assertTrue(output.getValue("queryTruncated").jsonPrimitive.boolean)
        assertTrue(output.getValue("truncated").jsonPrimitive.boolean)
    }

    private fun assertWaitSchema(output: JsonObject) {
        val descriptor = requireNotNull(app.appContainer.toolPipeline.resolveLatest("ui_wait"))
        assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(descriptor.outputSchema, output))
    }

    @Test fun exactFilenameSelectsOnlyTheIntendedRowAndDuplicateLabelsNeverClick() =
        exercise("filename-targets") { session, _ ->
            val file = "electronic_dance.mp3"
            val similar = "1oI7_electronic_dance.mp3"

            fun find(text: String) = session.output("mobile_find", fixture.json("""{"selector":{"text":"$text"}}"""))
            val duplicate = fixture.json("""{"target":{"selector":{"text":"Wait duplicate target"}}}""")
            val refused = session.dispatch("mobile_click", duplicate) as ToolDispatchOutcome.ExecutionFailed
            assertTrue(refused.detail, refused.sideEffectFree && "AMBIGUOUS_TARGET" in refused.detail)
            assertEquals(2, find("Wait duplicate target").getValue("observedMatches").jsonPrimitive.int)
            session.output("mobile_long_press", fixture.json("""{"target":{"selector":{"text":"$file"}}}"""))
            fixture.await("selected exact filename, not its suffix match") {
                find("Selected: $file").getValue("observedMatches").jsonPrimitive.int == 1 &&
                    find(similar).getValue("observedMatches").jsonPrimitive.int == 1
            }
        }

    @Test fun incompleteCaptureNeverDispatchesAnApparentlyUniqueFileAction() =
        exercise("incomplete-filename") { session, _ ->
            val selector = fixture.json("""{"text":"electronic_dance.mp3"}""")

            fun observation() = session.output("mobile_find", buildJsonObject { put("selector", selector) })
            val observed = observation()
            assertEquals(1, observed.getValue("observedMatches").jsonPrimitive.int)
            assertFalse(observed.getValue("captureComplete").jsonPrimitive.boolean)
            val args = buildJsonObject { put("target", buildJsonObject { put("selector", selector) }) }
            val refused = session.dispatch("mobile_long_press", args) as ToolDispatchOutcome.ExecutionFailed
            assertTrue(refused.detail, refused.sideEffectFree && "INCOMPLETE_OBSERVATION" in refused.detail)
            assertEquals(1, observation().getValue("observedMatches").jsonPrimitive.int)
        }

    private fun launchWaitFixture(
        ready: android.os.ResultReceiver? = null,
        fileTargets: Boolean = false,
        incomplete: Boolean = false,
    ) {
        app.startActivity(
            Intent()
                .setComponent(ComponentName(target, ScrollBoundaryFixtureActivity::class.java.name))
                .putExtra("densePreview", true)
                .putExtra("waitScopeTargets", true)
                .putExtra("waitScopeReady", ready)
                .putExtra("fileTargets", fileTargets)
                .putExtra("incompleteCapture", incomplete)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
    }

    private fun exercise(
        name: String,
        verify: (MobileInteractionSession, JSONObject) -> Unit,
    ) {
        require(InstrumentationRegistry.getArguments().getString("helixWaitScope") == "true")
        OwnedAccessibilityBackend(app).use { backend ->
            kotlinx.coroutines.runBlocking {
                app.runtimeRecoveryReady.await()
                backend.connectForMobileTools()
            }
            verifyWaitFixture(name, verify)
        }
    }

    private fun verifyWaitFixture(
        name: String,
        verify: (MobileInteractionSession, JSONObject) -> Unit,
    ) {
        val evidence = JSONObject()
        try {
            MobileInteractionSession(app, setOf(target)).use { session ->
                launchWaitFixture(
                    fileTargets = name in setOf("filename-targets", "incomplete-filename"),
                    incomplete =
                        name == "incomplete-filename",
                )
                fixture.await("dense native fixture ready") {
                    session.output("mobile_screen")["nodes"]?.jsonArray?.any {
                        it.jsonObject["description"]?.jsonPrimitive?.content == "Preview label 39"
                    } == true
                }
                verify(session, evidence)
                evidence.put("timings", session.timings)
            }
        } finally {
            val directory = File(app.filesDir, "mobile-wait-scope-evidence").apply { mkdirs() }
            File(directory, "$name.json").writeText(evidence.toString(2))
        }
    }
}
