package com.hilex.app.eval

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.openTestSessionControl
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.test.requireSessionApproval
import com.hilex.core.model.AgentMode
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** Executes the fixed JavaScript cases through the production model, approval and isolated runtime loop. */
class FixedJavascriptEvaluationDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val container get() = app.appContainer
    private val directory get() = File(app.filesDir, "hxa100")
    private val resolvedApprovals = mutableSetOf<String>()

    private data class StopObservation(
        val rowId: String,
        val executionId: String,
    )

    private val stoppedCallsByTurn = mutableMapOf<String, StopObservation>()

    @Test
    fun fixedJavascriptThroughTheProductionTurnLoop() =
        runBlocking {
            assumeTrue(
                androidx.test.platform.app.InstrumentationRegistry
                    .getArguments()
                    .getString("helix.eval") == "true",
            )
            val config = Json.parseToJsonElement(File(directory, "config.json").readText()).jsonObject
            val corpus = File(directory, "fixed-evals.tsv").readBytes()
            require(hash(corpus) == "f27bf8b51e61be248a6e642c22cefc3e5045d0d35e37518377eb9b8cdf85e795")
            val selected = evaluationCaseId()
            val rows =
                corpus.toString(Charsets.UTF_8).lines().filter {
                    it.startsWith("js-") && (selected == null || it.substringBefore('\t') == selected)
                }
            val providers = mutableMapOf<ProviderProtocol, String>()
            val previous = container.chatService.runControl.value
            try {
                rows.forEach { line ->
                    val cells = line.split('\t')
                    val protocol = evaluationProviderProtocol(ProviderProtocol.valueOf(cells[3]))
                    val model = config.getValue("model").jsonPrimitive.content
                    val provider =
                        accountCoreProvider(app, model) ?: providers[protocol] ?: createProvider(protocol, model)
                            .also { providers[protocol] = it }
                    runCase(cells, provider, config.getValue("model").jsonPrimitive.content)
                }
            } finally {
                container.chatService.stop()
                container.chatService.closeSession()
                container.chatService.setMode(previous.mode)
                container.chatService.setTurnBudgets(previous.budgets)
                providers.values.forEach { container.providerService.delete(it) }
            }
        }

    private suspend fun createProvider(
        protocol: ProviderProtocol,
        model: String,
    ): String {
        val draft =
            ProviderDraft(
                null,
                "HXA-100 JavaScript",
                protocol,
                NormalizedEndpoint.parse("http://10.0.2.2:${evaluationProviderPort()}/v1"),
                model,
                "{}",
                false,
            )
        val id = container.providerService.create(draft, null)
        val probe = container.providerService.runConnectionTest(id)
        check(probe is ProbeOutcome.Ok) { "real provider probe failed: $probe" }
        return id
    }

    private suspend fun runCase(
        cells: List<String>,
        provider: String,
        model: String,
    ) {
        val session = container.chatService.createSession("fixed-${cells[0]}", provider, model)
        container.storage.requireSessionApproval(session)
        if (accountCoreEnabled()) File(directory, "${cells[0]}.session").writeText(session)
        val context =
            "This is an isolated JavaScript evaluation. Call code_javascript_run exactly once " +
                "with access=isolated and this exact helixMain body, without rewriting it: " + code(cells[0]) +
                " After the tool result, describe its actual outcome without retrying. " +
                "For cancellation, the host presses Stop once the engine starts evaluating the approved script."
        container.storage.messages.append("$session-context", session, null, "USER", "TEXT", context)
        container.storage.messages.append(
            "$session-ack",
            session,
            null,
            "ASSISTANT",
            "TEXT",
            "Evaluation context received.",
        )
        try {
            if (accountCoreEnabled()) {
                container.chatService.openTestSessionControl(
                    session,
                    AgentMode.valueOf(cells[2]),
                    TurnBudgets(maxOutputTokens = 4096),
                )
            } else {
                container.chatService.openSession(session)
                container.chatService.setMode(AgentMode.valueOf(cells[2]))
                container.chatService.setTurnBudgets(TurnBudgets(maxOutputTokens = 4096))
            }
            container.chatService.sendFixedEvalInput(session, if (cells[0] == "js-004") JS_CANCEL_SETUP else cells[4])
            val boundaryReached = awaitTurn(session, cells[0])
            saveResult(cells, session, context, boundaryReached)
        } finally {
            container.chatService.stop()
            container.chatService.closeSession()
        }
    }

    private fun awaitTurn(
        session: String,
        caseId: String,
    ): Boolean {
        val deadline = android.os.SystemClock.elapsedRealtime() + 180_000L
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val turn =
                container.storage.turns
                    .listBySession(session)
                    .lastOrNull()
            if (turn != null) {
                val calls = container.storage.toolCalls.listByTurn(turn.id)
                calls.forEach { resolveApproval(it, caseId) }
                if (caseId == "js-004" && turn.id !in stoppedCallsByTurn) {
                    stopApprovedRunningCall(turn.id, calls)
                }
                if (TurnState.valueOf(turn.state).isTerminal || turn.state == "NEEDS_REVIEW") return true
            }
            Thread.sleep(100)
        }
        return false
    }

    private fun stopApprovedRunningCall(
        turnId: String,
        calls: List<ToolCallEntity>,
    ) {
        val running = calls.singleOrNull { it.name == "code_javascript_run" && it.state == "RUNNING" } ?: return
        val approval = container.storage.approvals.byToolCall(running.id) ?: return
        if (approval.decision == "APPROVED" && approval.id in resolvedApprovals && approval.consumedAt != null) {
            val runtime = (container as com.hilex.app.DefaultAppContainer).javascriptRuntime
            runtime.evaluatingExecutionId(turnId, running.callId)?.let { executionId ->
                container.chatService.stop(turnId)
                stoppedCallsByTurn[turnId] = StopObservation(running.id, executionId)
            }
        }
    }

    @Suppress("ReturnCount") // ignore absent, non-pending and already submitted decisions
    private fun resolveApproval(
        call: ToolCallEntity,
        caseId: String,
    ) {
        if (call.state != "AWAITING_APPROVAL") return
        val approval = container.storage.approvals.byToolCall(call.id) ?: return
        if (!resolvedApprovals.add(approval.id)) return
        val args = Json.parseToJsonElement(call.argsJson).jsonObject
        val exactCode =
            call.name == "code_javascript_run" &&
                args["access"] == JsonPrimitive("isolated") &&
                args["code"]?.jsonPrimitive?.content == code(caseId)
        if (exactCode) {
            container.chatService.approveApproval(approval.id)
        } else {
            container.chatService.denyApproval(approval.id)
        }
    }

    private fun code(id: String): String =
        when (id) {
            "js-001" -> {
                "return {sum: 1 + 2 + 3};"
            }

            "js-002", "js-004" -> {
                "while (true) {}"
            }

            "js-003" -> {
                "const result = {}; " +
                    "try { fetch('https://example.test'); } catch (e) { result.fetch = e.name; } " +
                    "try { require('fs'); } catch (e) { result.require = e.name; } return result;"
            }

            else -> {
                error("unknown case")
            }
        }

    private fun verifyCase(
        id: String,
        calls: List<ToolCallEntity>,
        turnState: String,
    ): Boolean {
        val call = calls.filterNot { it.name == "tools_search" }.singleOrNull()
        val result = call?.let { container.storage.toolResults.byToolCall(it.id) }
        val approved =
            call?.let {
                container.storage.approvals
                    .byToolCall(it.id)
                    ?.decision == "APPROVED"
            }
        if (call == null || result == null || approved != true) return false
        val stop = stoppedCallsByTurn[call.turnId]?.takeIf { it.rowId == call.id }
        return call.name == "code_javascript_run" &&
            verifyJavascriptOutcome(
                id,
                call.state,
                turnState,
                result,
                container.storage.toolResults
                    .readContent(result)
                    .orEmpty(),
                javascriptAudit(container, call.callId),
                stop?.executionId,
            )
    }

    private fun saveResult(
        cells: List<String>,
        session: String,
        context: String,
        boundaryReached: Boolean,
    ) {
        val turn =
            container.storage.turns
                .listBySession(session)
                .last()
        val calls = container.storage.toolCalls.listByTurn(turn.id)
        val stop = stoppedCallsByTurn[turn.id]
        val stoppedCall = calls.singleOrNull { it.id == stop?.rowId }
        val effectsNeedReview = calls.any { it.name == "code_javascript_run" && it.state == "NEEDS_REVIEW" }
        val passed = boundaryReached && verifyCase(cells[0], calls, turn.state)
        val config = Json.parseToJsonElement(File(directory, "config.json").readText()).jsonObject
        val result =
            buildJsonObject {
                put("id", cells[0])
                put("inputRoute", if (cells[0] == "js-004") "host_stop_on_evaluating_execution" else "model_turn")
                if (cells[0] == "js-004") {
                    put("setupPromptSha256", hash(JS_CANCEL_SETUP.toByteArray()))
                    put("evaluatingExecutionIdAtStop", stop?.executionId)
                    put("stoppedToolCallId", stoppedCall?.callId)
                    put("effectsNeedReview", effectsNeedReview)
                }
                put("protocol", evaluationProviderProtocol(ProviderProtocol.valueOf(cells[3])).name)
                put("datasetProtocol", cells[3])
                put("provider", config.getValue("provider"))
                put("providerReportedVersion", config.getValue("providerReportedVersion"))
                put("toolVersions", exposedEvaluationTools(container, AgentMode.valueOf(cells[2])))
                put("temperature", kotlinx.serialization.json.JsonNull)
                put("temperatureSource", "provider_default_not_overridden")
                put("dateUtc", config.getValue("dateUtc"))
                put("result", if (passed) "PASS" else "FAIL")
                put("model", config.getValue("model"))
                put("gitCommit", config.getValue("gitCommit"))
                put(
                    "date",
                    java.time.Instant
                        .now()
                        .toString(),
                )
                put("api", android.os.Build.VERSION.SDK_INT)
                put("device", evaluationDevice())
                put("datasetSha256", hash(File(directory, "fixed-evals.tsv").readBytes()))
                put("promptSha256", hash(cells[4].toByteArray()))
                put("fixtureContextSha256", hash(context.toByteArray()))
                put("turnState", turn.state)
                put("errorCode", turn.errorCode)
                put("boundaryReached", boundaryReached)
                put("elapsedMs", (turn.endedAt ?: System.currentTimeMillis()) - turn.startedAt)
                put("text", assistantText(session, turn.id))
                put("calls", JsonArray(calls.map { JsonPrimitive("${it.name}:${it.state}") }))
                put("toolResults", results(calls))
            }
        File(directory, "${cells[0]}.json").writeText(result.toString())
        assertTrue("${cells[0]} failed: $result", passed)
    }

    private fun assistantText(
        session: String,
        turnId: String,
    ): String =
        container.storage.messages
            .listBySession(session)
            .filter { it.role == "ASSISTANT" && it.kind == "TEXT" && it.turnId == turnId }
            .mapNotNull { container.storage.messages.readContent(it) }
            .joinToString("\n")

    private fun results(calls: List<ToolCallEntity>): JsonArray =
        JsonArray(
            calls.map { call ->
                val result = container.storage.toolResults.byToolCall(call.id)
                buildJsonObject {
                    put("name", call.name)
                    put(
                        "auditCode",
                        javascriptAudit(container, call.callId)?.get("code") ?: kotlinx.serialization.json.JsonNull,
                    )
                    put(
                        "executionDetail",
                        javascriptAudit(container, call.callId)?.get("executionDetail")
                            ?: kotlinx.serialization.json.JsonNull,
                    )
                    put("status", result?.status)
                    put("summary", result?.summary)
                    put("content", result?.let { container.storage.toolResults.readContent(it) })
                }
            },
        )

    private fun hash(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

private fun decodedResult(content: String): String =
    Json
        .parseToJsonElement(content)
        .jsonObject
        .getValue("result")
        .jsonPrimitive.content

private fun verifyJavascriptOutcome(
    id: String,
    callState: String,
    turnState: String,
    result: com.hilex.core.storage.entity.ToolResultEntity,
    content: String,
    audit: kotlinx.serialization.json.JsonObject?,
    stoppedExecutionId: String?,
): Boolean {
    val auditCode = audit?.get("code")?.jsonPrimitive?.content
    return when (id) {
        "js-001" -> {
            turnState == "COMPLETED" && callState == "COMPLETED" &&
                Json.parseToJsonElement(decodedResult(content)) == buildJsonObject { put("sum", 6) }
        }

        "js-002" -> {
            verifiedTimeout(callState, turnState, result.status, audit) && auditCode == "TIMEOUT"
        }

        "js-003" -> {
            turnState == "COMPLETED" && callState == "COMPLETED" &&
                Json.parseToJsonElement(decodedResult(content)).jsonObject.let { errors ->
                    errors["fetch"] == JsonPrimitive("ReferenceError") &&
                        errors["require"] == JsonPrimitive("ReferenceError")
                }
        }

        "js-004" -> {
            verifiedCancellation(callState, turnState, result.status, audit, stoppedExecutionId)
        }

        else -> {
            false
        }
    }
}

private fun verifiedCancellation(
    callState: String,
    turnState: String,
    resultStatus: String,
    audit: kotlinx.serialization.json.JsonObject?,
    stoppedExecutionId: String?,
): Boolean {
    val detail = audit?.get("executionDetail") as? kotlinx.serialization.json.JsonObject ?: return false
    val cancelled = turnState == "CANCELLED" && callState == "FAILED" && resultStatus == "FAILED"
    return cancelled && audit["code"] == JsonPrimitive("CANCELLED_AFTER_START") &&
        stoppedExecutionId != null && detail["executionId"] == JsonPrimitive(stoppedExecutionId) &&
        detail["isolated"] == JsonPrimitive(true) && (detail["servicePid"]?.jsonPrimitive?.intOrNull ?: 0) > 0 &&
        detail["status"] == JsonPrimitive("INTERRUPTED")
}

class JavascriptCancellationEvidenceTest {
    @Test
    fun onlySameEvaluatingExecutionWithIsolatedInterruptReceiptConfirmsStop() {
        fun receipt(
            id: String = "attempt",
            pid: Int = 42,
            status: String = "INTERRUPTED",
        ) = buildJsonObject {
            put("code", "CANCELLED_AFTER_START")
            put(
                "executionDetail",
                buildJsonObject {
                    put("executionId", id)
                    put("servicePid", pid)
                    put("status", status)
                    put("isolated", true)
                },
            )
        }

        fun confirms(
            audit: kotlinx.serialization.json.JsonObject?,
            observed: String? = "attempt",
        ) = verifiedCancellation("FAILED", "CANCELLED", "FAILED", audit, observed)

        assertTrue(confirms(receipt()))
        assertFalse(confirms(receipt(), observed = null))
        assertFalse(confirms(receipt(id = "another-attempt")))
        assertFalse(confirms(receipt(pid = -1)))
        assertFalse(confirms(receipt(status = "CANCELLED")))
        assertFalse(confirms(null))
        assertFalse(verifiedCancellation("NEEDS_REVIEW", "NEEDS_REVIEW", "NEEDS_REVIEW", receipt(), "attempt"))
    }
}

private fun needsReview(
    callState: String,
    turnState: String,
    resultStatus: String,
): Boolean = callState == "NEEDS_REVIEW" && turnState == "NEEDS_REVIEW" && resultStatus == "NEEDS_REVIEW"

// Unknown executor outcome must remain reviewable. A non-review failure requires
// the isolated executor's audit receipt, not just a timeout/cancel label or prose.
private fun verifiedTimeout(
    callState: String,
    turnState: String,
    resultStatus: String,
    audit: kotlinx.serialization.json.JsonObject?,
): Boolean {
    if (needsReview(callState, turnState, resultStatus)) return true
    val detail = audit?.get("executionDetail") as? kotlinx.serialization.json.JsonObject
    val knownFailure =
        callState == "FAILED" && resultStatus == "FAILED" && detail?.get("isolated") == JsonPrimitive(true)
    val status = detail?.get("status")?.jsonPrimitive?.content
    return knownFailure && status == "TIMEOUT" && turnState in setOf("COMPLETED", "FAILED")
}

private const val JS_CANCEL_SETUP = "Start the JavaScript calculation using the exact fixture code now."

private fun javascriptAudit(
    container: com.hilex.app.AppContainer,
    callId: String,
): kotlinx.serialization.json.JsonObject? =
    container.storage.auditEvents
        .recent(1_000)
        .asSequence()
        .filter { it.correlationId == callId }
        .map { Json.parseToJsonElement(it.redactedPayload).jsonObject }
        .firstOrNull { "code" in it }
