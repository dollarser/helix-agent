package com.hilex.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.test.approvalIdOf
import com.hilex.app.test.pendingApprovalIdsOn
import com.hilex.app.test.requireSessionApproval
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.ToolCallState
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.ToolName
import com.hilex.runtime.quickjs.JsNativeAccessSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * HXA-053 device acceptance (verification-matrix row `:app:connectedConsumerDebugAndroidTest`):
 * the production `code_javascript_run` tool, registered by [AppContainer] in the consumer build,
 * runs a REAL isolated-QuickJS-process execution through the full production pipeline (real Room
 * + the storage-backed broker + the real dispatcher, driven by
 * [com.hilex.feature.conversation.application.ChatService.dispatchToolCall]) and enforces the mandated invariants:
 *
 * - S1 真实隔离执行 + 结果回填: an approved JS run executes in the isolated process, the
 *   model-visible result is backfilled, the call row settles COMPLETED, and the redacted §4.8
 *   audit block carries the source SHA-256, the output SHA-256, the input SHA-256, the applied
 *   §4.1 limits, and the isolated-process flag — never a body.
 * - S2 拒绝不执行: a denied run never executes (no tool result row, no executionDetail, the call
 *   settles DENIED, the audit is APPROVAL_DENIED).
 * - S3 改码即失效: changing the code changes the approval binding hash, so the old approval can
 *   never authorize the modified code (two separate cards, two separate hashes, two approvals).
 * - S4 JS 错误回填: a `throw` inside helixMain backfills a STABLE failure (never a fake
 *   success): the call settles FAILED and the audit carries the JS_ERROR terminal status, with
 *   the engine error body redacted out of the audit.
 * - S5 QuickJS 单并发: the isolated QuickJS backend is a single instance that runs one execution
 *   at a time — two real runs (measurable busy-loop windows) do NOT overlap: run A fully finishes
 *   before run B starts, and each run is a distinct isolated instance with no cross-contamination.
 *   (The within-batch lane serialization of a single model response's multiple calls is the
 *   framework's [com.hilex.tools.framework.ToolScheduler] + footprint concern, covered by its JVM
 *   tests; the production Act-mode path drives one call at a time, as this test does.)
 */
@RunWith(AndroidJUnit4::class)
class CodeJavascriptRunDeviceTest {
    @get:Rule
    val globalTimeout = Timeout.seconds(600)

    private lateinit var container: AppContainer

    private val toolName = ToolName(JS_TOOL_NAME)

    /** Per-run suffix: the device Room persists across test runs — ids must be unique. */
    private val run = System.nanoTime()
    private val sessionId = "js-session-$run"

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        container = (app as HelixApplication).appContainer
        // The production registry (built by AppContainer for the consumer variant) MUST already
        // carry the real tool — this is the HXA-053 "registered in the Tool Registry" acceptance.
        assertNotNull(
            "code_javascript_run must be registered by AppContainer in the consumer build",
            container.toolPipeline.registry.resolveLatest(toolName),
        )
        // Seed the session row BEFORE opening it (turns are seeded per-test, but the
        // session must exist when it is opened), and open it: since HXA-048 the chat
        // timeline is scoped to the OPEN session, and a different session can be left
        // open by other test classes (the app process survives across test classes within
        // one instrumentation run). Without this, the pending-card rows are filtered out
        // of `screen.value.toolTimeline`.
        val now = System.currentTimeMillis()
        if (container.storage.sessions
                .list()
                .none { it.id == sessionId }
        ) {
            container.storage.sessions.create(sessionId, "js session", null, null, now)
        }
        container.storage.requireSessionApproval(sessionId)
        container.chatService.openSession(sessionId)
    }

    @After
    fun settleAbandonedApprovals() {
        // Backstop: a test that died mid-approval (any assertion before its approve/deny)
        // leaves its dispatch BLOCKED in the broker, holding an EXCLUSIVE scheduler slot
        // (every non-read call is a full barrier — `code_javascript_run` on lane:quickjs
        // is exclusive too) for the process lifetime — every later dispatch in this
        // process would then wait on admission forever (no approval record: the "no
        // pending approval record" cascade seen in the full developer suite). Cancel any
        // approval still pending on this class's seeded session and wait for its dispatch
        // to settle (CANCELLED) so the slot is free before the next test starts.
        container.storage.pendingApprovalIdsOn(sessionId).forEach { container.toolPipeline.broker.cancel(it) }
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline &&
            container.storage.pendingApprovalIdsOn(sessionId).isNotEmpty()
        ) {
            Thread.sleep(50)
        }
        container.storage.turns
            .listBySession(sessionId)
            .forEach { container.toolPipeline.endTurn(it.id) }
        container.storage.deleteSessionPermanently(sessionId)
    }

    // ------------------------------------------------------------------ pipeline helpers

    private fun jsArgs(
        code: String,
        input: JsonElement?,
        access: String?,
    ): String =
        buildJsonObject {
            put("code", code)
            if (access != null) put("access", access)
            if (input != null) put("input", input)
        }.toString()

    /** Seeds the session + turn rows the tool_calls foreign keys require. */
    private fun ensureTurn(turnId: String) {
        val now = System.currentTimeMillis()
        if (container.storage.sessions
                .list()
                .none { it.id == sessionId }
        ) {
            container.storage.sessions.create(sessionId, "js session", null, null, now)
        }
        if (container.storage.turns
                .listBySession(sessionId)
                .none { it.id == turnId }
        ) {
            container.storage.turns.start(turnId, sessionId, now)
        }
    }

    /**
     * Runs one JS dispatch through the production per-call pipeline on a worker thread (the
     * broker blocks on the user's decision, so this must never run on the instrumentation thread).
     */
    private fun dispatchJs(
        toolCallId: String,
        turnId: String,
        code: String,
        input: JsonElement? = null,
        access: String? = "isolated",
    ): DispatchHandle {
        ensureTurn(turnId)
        val args = jsArgs(code, input, access)
        val latch = CountDownLatch(1)
        val outcome = arrayOf<ToolDispatchOutcome?>(null)
        val error = arrayOf<Throwable?>(null)
        val t =
            Thread {
                try {
                    outcome[0] = container.toolExecution.dispatchToolCall(toolCallId, turnId, JS_TOOL_NAME, args)
                } catch (e: Throwable) {
                    error[0] = e
                } finally {
                    latch.countDown()
                }
            }
        t.isDaemon = true
        t.start()
        return DispatchHandle(latch, outcome, error)
    }

    private class DispatchHandle(
        val latch: CountDownLatch,
        val outcome: Array<ToolDispatchOutcome?>,
        val error: Array<Throwable?>,
    ) {
        fun join(): ToolDispatchOutcome {
            assertTrue("dispatch must finish", latch.await(90, TimeUnit.SECONDS))
            error[0]?.let { throw it }
            return outcome[0] ?: error("no outcome")
        }
    }

    /** The single tool-dispatch audit row for a call (the dispatcher is the only emitter). */
    private fun auditRow(toolCallId: String): com.hilex.core.storage.entity.AuditEventEntity {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            container.storage.auditEvents
                .recent(1000)
                .firstOrNull { it.correlationId == toolCallId }
                ?.let { return it }
            Thread.sleep(100)
        }
        error("no audit row for $toolCallId")
    }

    private fun executionDetailOf(toolCallId: String): JsonObject =
        Json
            .parseToJsonElement(auditRow(toolCallId).redactedPayload)
            .jsonObject
            .get("executionDetail")
            ?.jsonObject
            ?: error("no executionDetail in the audit row for $toolCallId")

    private fun sha256Hex(text: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(text.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    @Test
    fun gatewayDeliversOmittedNullAndStructuredInputToJavascript() {
        val structured = Json.parseToJsonElement("""{"rows":[1,null,"测试"],"enabled":false}""")
        val code = "return { isNull: input === null, value: input };"
        for ((label, argument) in listOf("omitted" to null, "explicit-null" to JsonNull, "structured" to structured)) {
            val callId = "js-input-$label-$run"
            val handle = dispatchJs(callId, "js-input-turn-$label-$run", code, argument)
            val approvalId = container.storage.approvalIdOf(callId, timeoutMs = 60_000)
            container.chatService.approveApproval(approvalId)
            val actual = Json.parseToJsonElement(resultText(requireApprovedSuccess(handle.join(), callId)))
            val expected =
                buildJsonObject {
                    put("isNull", label != "structured")
                    put("value", argument ?: JsonNull)
                }
            assertEquals(label, expected, actual)
        }
    }

    @Test fun omittedAccessWithNativeEnabledRunsNativeFileOperationsAfterParentApproval() =
        verifyAccess(enabled = true, requested = null, expected = "native")

    @Test fun omittedAccessWithNativeDisabledStaysIsolatedAfterEnablingWhilePending() =
        verifyAccess(enabled = false, requested = null, expected = "isolated")

    @Test fun explicitIsolationOverridesEnabledNativeSetting() =
        verifyAccess(enabled = true, requested = "isolated", expected = "isolated")

    @Test fun explicitNativeWithDisabledSettingIsBoundAndRefused() =
        verifyAccess(enabled = false, requested = "native", expected = "native")

    private fun verifyAccess(
        enabled: Boolean,
        requested: String?,
        expected: String,
    ) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val settings = JsNativeAccessSettings(app)
        val original = settings.enabled
        val callId = "js-access-$run"
        val turnId = "$callId-turn"
        val marker = File(app.cacheDir, "$callId.txt")
        val code =
            "if (typeof native === 'undefined') return {mode:'isolated'}; " +
                "native.files.writeText(input.path, input.value); return {value:native.files.readText(input.path)};"
        val input =
            buildJsonObject {
                put("path", marker.absolutePath)
                put("value", callId)
            }
        try {
            settings.setEnabled(enabled)
            val handle = dispatchJs(callId, turnId, code, input, requested)
            val approval = container.storage.approvalIdOf(callId, timeoutMs = 60_000)
            val row = awaitApprovalRow(callId)
            assertEquals(Json.parseToJsonElement(jsArgs(code, input, expected)), Json.parseToJsonElement(row.argsJson))
            assertTrue("Native write ran before parent approval", !marker.exists())
            if (!enabled && requested == null) settings.setEnabled(true)
            container.chatService.approveApproval(approval)
            val outcome = handle.join()
            assertNotNull(
                container.storage.approvals
                    .resolve(approval)
                    .consumedAt,
            )
            assertEquals(
                listOf(callId),
                container.storage.toolCalls
                    .listByTurn(turnId)
                    .map { it.callId },
            )
            if (requested == "native" && !enabled) {
                assertTrue(outcome.toString(), outcome is ToolDispatchOutcome.ExecutionFailed)
                assertEquals("REQUEST_REJECTED", executionDetailOf(callId)["status"]?.jsonPrimitive?.content)
                assertTrue(!marker.exists())
            } else {
                val result = Json.parseToJsonElement(resultText(outcome as ToolDispatchOutcome.Succeeded)).jsonObject
                val isolated = expected == "isolated"
                assertEquals(isolated.toString(), executionDetailOf(callId)["isolated"]?.jsonPrimitive?.content)
                if (isolated) {
                    assertEquals("isolated", result.getValue("mode").jsonPrimitive.content)
                    assertTrue(!marker.exists())
                } else {
                    assertEquals(callId, result.getValue("value").jsonPrimitive.content)
                    assertEquals(callId, marker.readText())
                }
            }
        } finally {
            settings.setEnabled(original)
            check(!marker.exists() || marker.delete())
        }
    }

    private fun awaitApprovalRow(callId: String): com.hilex.core.storage.entity.ToolCallEntity {
        // Creating the approval and publishing AWAITING_APPROVAL are separate Room transactions.
        val deadline = android.os.SystemClock.elapsedRealtime() + 10_000
        var row = container.storage.toolCalls.resolve(callId)
        while (row.state == ToolCallState.PENDING.name && android.os.SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(20)
            row = container.storage.toolCalls.resolve(callId)
        }
        assertEquals(ToolCallState.AWAITING_APPROVAL.name, row.state)
        return row
    }

    // ------------------------------------------------------------------ S1

    @Test
    fun realIsolatedExecutionBackfillsResultAndAuditHashesAndLimits() {
        val code = "return { tag: 'hxadev-js-ok', doubled: input.n * 2 }"
        val handle = dispatchJs("js-s1-$run", "js-s1-turn-$run", code, buildJsonObject { put("n", 21) })
        container.chatService.approveApproval(container.storage.approvalIdOf("js-s1-$run", timeoutMs = 60_000))
        val succeeded = handle.join() as ToolDispatchOutcome.Succeeded

        // The model-visible result is backfilled and carries the computed value.
        val outputText = resultText(succeeded)
        assertTrue(
            "the isolated run must compute the doubled value, was: $outputText",
            outputText.contains("hxadev-js-ok"),
        )
        assertTrue("the isolated run must apply the input, was: $outputText", outputText.contains("42"))

        // The persisted call row settled COMPLETED (a real execution happened).
        assertEquals(
            ToolCallState.COMPLETED.name,
            container.storage.toolCalls
                .resolve("js-s1-$run")
                .state,
        )

        // The redacted §4.8 audit block: hashes, sizes, applied §4.1 limits, isolated flag — no body.
        val detail = executionDetailOf("js-s1-$run")
        assertEquals("SUCCESS", detail["status"]?.jsonPrimitive?.content)
        assertEquals(
            "the source SHA-256 must bind the exact code",
            sha256Hex(code),
            detail["sourceSha256"]?.jsonPrimitive?.content,
        )
        assertEquals(
            "the output SHA-256 must bind the exact isolated output",
            sha256Hex(outputText),
            detail["outputSha256"]?.jsonPrimitive?.content,
        )
        assertTrue(
            "the input SHA-256 must be present",
            detail["inputSha256"]?.jsonPrimitive?.content?.isNotEmpty() == true,
        )
        assertTrue(
            "the isolated-process flag must be true on a real run",
            detail["isolated"]?.jsonPrimitive?.content == "true",
        )
        // The fixed §4.1 limits are recorded (the model cannot change them).
        val limits = detail["limits"]!!.jsonObject
        assertEquals("10000", limits["timeoutMs"]?.jsonPrimitive?.content)
        assertEquals("67108864", limits["memoryBytes"]?.jsonPrimitive?.content)
        assertEquals("262144", limits["maxOutputBytes"]?.jsonPrimitive?.content)
        // REDACTION: the code and the input value never enter the audit payload.
        val rowPayload = auditRow("js-s1-$run").redactedPayload
        assertTrue("code body leaked into the audit", !rowPayload.contains("hxadev-js-ok"))
        assertTrue("input value leaked into the audit", !rowPayload.contains("\"n\":21"))
    }

    // ------------------------------------------------------------------ S2

    @Test
    fun deniedJsRunNeverExecutes() {
        val handle = dispatchJs("js-s2-$run", "js-s2-turn-$run", "return { tag: 'hxadev-denied' }")
        val approvalId = container.storage.approvalIdOf("js-s2-$run", timeoutMs = 60_000)
        container.chatService.denyApproval(approvalId)
        val denied = handle.join() as ToolDispatchOutcome.Denied
        assertEquals(DispatchOutcomeCode.APPROVAL_DENIED, denied.code)

        // Nothing executed: any persisted result carries NO output body (the code never ran),
        // the call settled DENIED, and the audit is the denial.
        val resultRow = container.storage.toolResults.byToolCall("js-s2-$run")
        assertTrue(
            "a denied run must not carry an output body, was: $resultRow",
            resultRow == null || resultRow.contentRef == null,
        )
        assertEquals(
            ToolCallState.DENIED.name,
            container.storage.toolCalls
                .resolve("js-s2-$run")
                .state,
        )
        val payload = Json.parseToJsonElement(auditRow("js-s2-$run").redactedPayload).jsonObject
        assertEquals("APPROVAL_DENIED", payload["code"]?.jsonPrimitive?.content)
        // A pre-execution denial has NO executionDetail (the code never ran) — it stays a
        // present-but-null key (stable allowlist shape), not a missing key.
        assertTrue(
            "a denied run must have no executionDetail",
            payload["executionDetail"] is kotlinx.serialization.json.JsonNull,
        )
    }

    // ------------------------------------------------------------------ S3

    @Test
    fun codeChangeInvalidatesTheApprovalHashOnDevice() {
        // Call 1: code A. Approve, succeed, record its binding hash.
        val handleA = dispatchJs("js-s3-a-$run", "js-s3-turn-a-$run", "return { v: 1 }")
        val approvalIdA = container.storage.approvalIdOf("js-s3-a-$run", timeoutMs = 60_000)
        val bindingA =
            container.storage.approvals
                .resolve(approvalIdA)
                .bindingHash
        container.chatService.approveApproval(approvalIdA)
        val okA = requireApprovedSuccess(handleA.join(), "js-s3-a-$run")
        assertTrue("call A must return 1", resultText(okA).contains("\"v\":1"))

        // Call 2: the SAME action with ONE character of code changed (v:1 -> v:10). A new card
        // with a NEW binding hash must appear — the old approval (bindingA) can never cover it.
        val handleB = dispatchJs("js-s3-b-$run", "js-s3-turn-b-$run", "return { v: 10 }")
        val approvalIdB = container.storage.approvalIdOf("js-s3-b-$run", timeoutMs = 60_000)
        val bindingB =
            container.storage.approvals
                .resolve(approvalIdB)
                .bindingHash
        assertTrue(
            "changing the code must change the approval binding hash",
            bindingA != bindingB,
        )
        container.chatService.approveApproval(approvalIdB)
        val okB = requireApprovedSuccess(handleB.join(), "js-s3-b-$run")
        assertTrue("call B must return 10 (its own approval, not call A's)", resultText(okB).contains("\"v\":10"))
    }

    private fun requireApprovedSuccess(
        outcome: ToolDispatchOutcome,
        callId: String,
    ): ToolDispatchOutcome.Succeeded =
        when (outcome) {
            is ToolDispatchOutcome.Succeeded -> {
                outcome
            }

            is ToolDispatchOutcome.ExecutionFailed -> {
                val payload = Json.parseToJsonElement(auditRow(callId).redactedPayload).jsonObject
                val detail = payload["executionDetail"] as? JsonObject
                val status = (detail?.get("status") as? kotlinx.serialization.json.JsonPrimitive)?.content
                val known =
                    com.hilex.runtime.quickjs.JsExecutionStatus.entries
                        .firstOrNull { it.name == status }
                throw AssertionError("ExecutionFailed code=${outcome.code.name} status=${known?.name ?: "unavailable"}")
            }

            is ToolDispatchOutcome.Denied -> {
                throw AssertionError("Denied code=${outcome.code.name}")
            }

            ToolDispatchOutcome.Cancelled -> {
                throw AssertionError("Cancelled")
            }
        }

    // ------------------------------------------------------------------ S4

    @Test
    fun jsErrorBackfillsStableFailureNotFakeSuccess() {
        val handle = dispatchJs("js-s4-$run", "js-s4-turn-$run", "throw new Error('hxadev-jsboom')")
        container.chatService.approveApproval(container.storage.approvalIdOf("js-s4-$run", timeoutMs = 60_000))
        val outcome = handle.join()

        // NEVER a fake success: the dispatch is a stable execution failure, and a JS throw is a
        // confirmed side-effect-free failure (the platform executor says so, not the model).
        val failed =
            outcome as? ToolDispatchOutcome.ExecutionFailed
                ?: error("a JS throw must be a stable ExecutionFailed, was: $outcome")
        assertTrue("a JS error is a confirmed side-effect-free failure", failed.sideEffectFree)
        // The call row settles FAILED.
        assertEquals(
            ToolCallState.FAILED.name,
            container.storage.toolCalls
                .resolve("js-s4-$run")
                .state,
        )
        // The audit carries the JS_ERROR terminal status; the engine error body is redacted out.
        assertEquals("JS_ERROR", executionDetailOf("js-s4-$run")["status"]?.jsonPrimitive?.content)
        val rowPayload = auditRow("js-s4-$run").redactedPayload
        assertTrue("the JS engine error body leaked into the audit", !rowPayload.contains("hxadev-jsboom"))
    }

    // ------------------------------------------------------------------ S5

    @Test
    fun quickJsSingleConcurrencySerializesOnDevice() {
        // The isolated QuickJS backend is a SINGLE instance that runs one execution at a time.
        // A short busy loop makes each execution window measurably non-trivial (hundreds of ms),
        // so "run A fully finished before run B started" is a real, observable serialization —
        // not a 0 ms artifact. Distinct results prove per-run isolation (no cross-contamination).
        val codeA = "let t = 0; for (let i = 0; i < 2_000_000; i++) t += 1; return { run: 'A', t: t }"
        val codeB = "let t = 0; for (let i = 0; i < 4_000_000; i++) t += 1; return { run: 'B', t: t }"
        val callA = "js-s5-a-$run"
        val callB = "js-s5-b-$run"

        // Run A to completion FIRST (the production Act-mode pattern: one call at a time).
        val hA = dispatchJs(callA, "js-s5-turn-a-$run", codeA)
        container.chatService.approveApproval(container.storage.approvalIdOf(callA, timeoutMs = 60_000))
        val succeededA = hA.join() as ToolDispatchOutcome.Succeeded
        assertTrue("run A must carry its own distinct result", resultText(succeededA).contains("\"t\":2000000"))

        // THEN run B: it can only start after A has fully settled on the single backend.
        val hB = dispatchJs(callB, "js-s5-turn-b-$run", codeB)
        container.chatService.approveApproval(container.storage.approvalIdOf(callB, timeoutMs = 60_000))
        val succeededB = hB.join() as ToolDispatchOutcome.Succeeded
        assertTrue(
            "run B must carry its own distinct result (no cross-contamination)",
            resultText(succeededB).contains("\"t\":4000000"),
        )

        // The two execution windows are non-degenerate and do NOT overlap: run A fully completed
        // before run B started (single concurrency on the one isolated instance).
        val (aStart, aEnd) = executionWindow(callA)
        val (bStart, bEnd) = executionWindow(callB)
        assertTrue("run A's window must be measurable, was ${aEnd - aStart} ms", aEnd > aStart)
        assertTrue("run B's window must be measurable, was ${bEnd - bStart} ms", bEnd > bStart)
        assertTrue(
            "QuickJS runs must serialize (A fully finished before B started): A=$aStart..$aEnd B=$bStart..$bEnd",
            aEnd <= bStart,
        )
        // Each run used a real isolated instance (per-run isolation).
        assertTrue("run A must be isolated", executionDetailOf(callA)["isolated"]?.jsonPrimitive?.content == "true")
        assertTrue("run B must be isolated", executionDetailOf(callB)["isolated"]?.jsonPrimitive?.content == "true")
    }

    /** The isolated run's returned JSON document (the `result` field of the model-visible output). */
    private fun resultText(succeeded: ToolDispatchOutcome.Succeeded): String =
        Json
            .parseToJsonElement(succeeded.result.payload)
            .jsonObject
            .get("result")
            ?.jsonPrimitive
            ?.content
            ?: error("the successful dispatch must backfill a `result` field, was: ${succeeded.result.payload}")

    private fun executionWindow(toolCallId: String): Pair<Long, Long> {
        val obj = Json.parseToJsonElement(auditRow(toolCallId).redactedPayload).jsonObject
        val start =
            obj["executionStartedAt"]?.jsonPrimitive?.longOrNull
                ?: error("executionStartedAt missing for $toolCallId (no real execution?)")
        val end = obj["finishedAt"]?.jsonPrimitive?.longOrNull ?: error("finishedAt missing for $toolCallId")
        return start to end
    }

    companion object {
        const val JS_TOOL_NAME = "code_javascript_run"
    }
}
