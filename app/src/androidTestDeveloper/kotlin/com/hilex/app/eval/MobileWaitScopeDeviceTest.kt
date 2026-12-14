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

/** Opt-in native accessibility observations and target actions through the production Dispatcher. */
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
                    MobileInteractionSession(app).use { session ->
                        val launch = session.output("mobile_launch", buildJsonObject { put("package", target) })
                        assertEquals("sent", launch.getValue("dispatch").jsonPrimitive.content)
                        val visible =
                            session.output(
                                "mobile_wait",
                                fixture.json("""{"condition":"present","package":"$target","timeoutMs":10000}"""),
                            )
                        assertWaitSchema(visible)
                        assertEquals("FOUND", visible.getValue("status").jsonPrimitive.content)
                        assertTrue(
                            visible
                                .getValue("evidence")
                                .jsonObject
                                .getValue("windowVisible")
                                .jsonPrimitive.boolean,
                        )
                        val missing =
                            failedWait(
                                session,
                                fixture.json(
                                    """{"condition":"present","package":"$target",""" +
                                        """"selector":{"text":"missing fixture button"},"timeoutMs":700}""",
                                ),
                            )
                        assertEquals("WAIT_TIMEOUT", missing.getValue("status").jsonPrimitive.content)
                    }
                }
            }
        }

    @Test fun duplicateTargetsAreCountedWithoutClickingOrLeakingAnotherPackage() =
        exercise("duplicate-targets") { session, evidence ->
            val selector = fixture.json("""{"text":"Wait duplicate target"}""")
            val limited =
                session.output(
                    "mobile_find",
                    buildJsonObject {
                        put("selector", selector)
                        put("limit", 1)
                    },
                )
            assertEquals(2, limited.getValue("observedMatches").jsonPrimitive.int)
            assertEquals(1, limited.getValue("nodes").jsonArray.size)
            assertTrue(limited.getValue("captureComplete").jsonPrimitive.boolean)
            assertTrue(limited.getValue("hasMoreResults").jsonPrimitive.boolean)

            fun scoped(pkg: String) =
                buildJsonObject {
                    put("condition", "present")
                    put("package", pkg)
                    put("selector", selector)
                }
            val mismatch = failedWait(session, scoped("com.other.app"))
            assertEquals("PACKAGE_MISMATCH", mismatch.getValue("status").jsonPrimitive.content)
            assertFalse(mismatch.containsKey("observation"))
            val waited = session.output("mobile_wait", scoped(target))
            assertWaitSchema(waited)
            evidence.put("wait", JSONObject(waited.toString()))
            assertEquals("FOUND", waited.getValue("status").jsonPrimitive.content)
            assertEquals(
                2,
                waited
                    .getValue("evidence")
                    .jsonObject
                    .getValue("matches")
                    .jsonPrimitive.int,
            )
            val observation = waited.getValue("observation").jsonObject
            InstrumentationRegistry.getArguments().getString("helixBackend")?.let { expected ->
                assertEquals(expected, observation.getValue("backend").jsonPrimitive.content)
            }
            val refs =
                observation
                    .getValue("nodes")
                    .jsonArray
                    .map { it.jsonObject }
                    .filter { it["text"]?.jsonPrimitive?.content == "Wait duplicate target" }
                    .map { it.getValue("ref").jsonPrimitive.content }
            assertEquals(2, refs.distinct().size)
            assertTrue(refs.all { it.isNotBlank() })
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

    @Test fun absentRequiresACompleteObservation() =
        exercise("complete-absence") { session, evidence ->
            val result = session.output("mobile_wait", absentSelector())
            assertWaitSchema(result)
            assertEquals("ABSENT", result.getValue("status").jsonPrimitive.content)
            val facts = result.getValue("evidence").jsonObject
            assertEquals(0, facts.getValue("matches").jsonPrimitive.int)
            assertTrue(facts.getValue("captureComplete").jsonPrimitive.boolean)
            evidence.put("wait", JSONObject(result.toString()))
        }

    private fun absentSelector() =
        fixture.json("""{"condition":"absent","selector":{"text":"missing fixture button"}}""")

    private fun failedWait(
        session: MobileInteractionSession,
        args: JsonObject,
    ): JsonObject {
        val outcome = session.dispatch("mobile_wait", args) as ToolDispatchOutcome.ExecutionFailed
        return fixture.json(requireNotNull(outcome.result).payload).also(::assertWaitSchema)
    }

    private fun assertWaitSchema(output: JsonObject) {
        val descriptor = requireNotNull(app.appContainer.toolPipeline.resolveLatest("mobile_wait"))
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
            val absent = failedWait(session, absentSelector())
            assertEquals("INCOMPLETE_OBSERVATION", absent.getValue("status").jsonPrimitive.content)
            val args = buildJsonObject { put("target", buildJsonObject { put("selector", selector) }) }
            val refused = session.dispatch("mobile_long_press", args) as ToolDispatchOutcome.ExecutionFailed
            assertTrue(refused.detail, refused.sideEffectFree && "INCOMPLETE_OBSERVATION" in refused.detail)
            assertEquals(1, observation().getValue("observedMatches").jsonPrimitive.int)
        }

    private fun launchWaitFixture(
        fileTargets: Boolean = false,
        incomplete: Boolean = false,
    ) {
        app.startActivity(
            Intent()
                .setComponent(ComponentName(target, ScrollBoundaryFixtureActivity::class.java.name))
                .putExtra("densePreview", true)
                .putExtra("waitScopeTargets", true)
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
            MobileInteractionSession(app).use { session ->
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
