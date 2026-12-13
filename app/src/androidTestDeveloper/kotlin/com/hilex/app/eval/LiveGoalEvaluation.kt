package com.hilex.app.eval

import android.os.SystemClock
import com.hilex.app.AppContainer
import com.hilex.app.HelixApplication
import com.hilex.app.openTestSessionControl
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.core.storage.entity.TurnEntity
import com.hilex.core.workspace.FileScopePath
import com.hilex.feature.conversation.application.goals.ConversationGoalRuntime
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.random.Random

private const val LIVE_GOAL_VERSION = "live-goal-business-v1"

internal suspend fun runLiveGoalEvaluation(
    app: HelixApplication,
    directory: File,
): Boolean {
    val dataset = File(directory, "live-goals.tsv").readBytes()
    val digest = goalDigest(dataset)
    require(digest == "c19d2bdcb913f9f1ec451787b16d84638cf4257a4c19c7e160d4a0315d1b4cab")
    val id = requireNotNull(evaluationCaseId())
    val row =
        dataset
            .toString(Charsets.UTF_8)
            .lineSequence()
            .map { it.split('\t') }
            .single { it.first() == id }
    val config = Json.parseToJsonElement(File(directory, "config.json").readText()).jsonObject
    val model = config.getValue("model").jsonPrimitive.content
    val provider = requireNotNull(accountCoreProvider(app, model))
    val c = app.appContainer
    val chat = c.chatService
    val previous = chat.runControl.value
    val session = chat.createSession("live-$id", provider, model)
    File(directory, "$id.session").writeText(session)
    val mode = if (id == "goal-003") SessionPermissionMode.APPROVAL_REQUIRED else SessionPermissionMode.FULL_ACCESS
    try {
        c.sessionPermissionEdit.saveSessionConfig(session, SessionPermissionConfig.of(mode), System.currentTimeMillis())
        chat.openTestSessionControl(session, AgentMode.GOAL, TurnBudgets(maxOutputTokens = 16384))
        val scenario = LiveGoalScenario(c, session, row[4])
        val start = SystemClock.elapsedRealtime()
        val passed = scenario.exercise(id)
        val receipt =
            buildJsonObject {
                put("id", id)
                put("result", if (passed) "PASS" else "FAIL")
                put("sessionId", session)
                put("model", model)
                put("provider", config.getValue("provider"))
                put("datasetProtocol", row[3])
                put("protocol", FIXED_BUILT_IN_PROTOCOL)
                put("fixtureVersion", LIVE_GOAL_VERSION)
                put("verifierVersion", LIVE_GOAL_VERSION)
                put("datasetSha256", digest)
                put("promptSha256", goalDigest(row[4].toByteArray()))
                put("elapsedMs", SystemClock.elapsedRealtime() - start)
                put("trajectoryMetrics", evaluationTrajectory(c, session))
                scenario.evidence().forEach { (key, value) -> put(key, value) }
            }
        File(directory, "$id.json").writeText(receipt.toString())
        return passed
    } finally {
        chat.stop()
        awaitGoalCleanup(c, session)
        chat.closeSession()
        chat.setMode(previous.mode)
        chat.setTurnBudgets(previous.budgets)
    }
}

private suspend fun awaitGoalCleanup(
    c: AppContainer,
    session: String,
) {
    val deadline = SystemClock.elapsedRealtime() + 15_000
    while (c.storage.turns
            .listBySession(session)
            .any { !TurnState.valueOf(it.state).isTerminal }
    ) {
        check(SystemClock.elapsedRealtime() < deadline) { "Goal cleanup did not settle" }
        delay(100)
    }
}

private fun goalDigest(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** Only the first composer submission and explicit Continue grant execution. The observer never submits a successor. */
@Suppress("TooManyFunctions")
private class LiveGoalScenario(
    private val c: AppContainer,
    private val session: String,
    private val prompt: String,
) {
    private val storage = c.storage
    private val chat = c.chatService
    private val binding = requireNotNull(storage.workspaces.binding(session))
    private val cwd =
        storage.workspaces.managedDirectory(binding.workspaceId).resolve(binding.relativePath).toFile().also {
            check(storage.workspaces.find(binding.workspaceId)?.ownerSessionId == session)
            check(storage.workspaces.references(binding.workspaceId) == 1 && it.list()?.isEmpty() == true) {
                "Expected a fresh private session workspace"
            }
        }
    private val facts = mutableMapOf<String, JsonPrimitive>()
    private val fixture = sortedMapOf<String, String>()

    private fun fixtureEntry(
        phase: String,
        path: String,
        bytes: ByteArray?,
    ) {
        fixture["$phase:$path"] = bytes?.let(::goalDigest) ?: "ABSENT"
    }

    private val deadline = SystemClock.elapsedRealtime() + 360_000

    // Read-only observation of the actual app-owned driver, not a separately constructed driver or an idle heuristic.
    private val runtime =
        chat.javaClass
            .getDeclaredField("goalRuntime")
            .apply { isAccessible = true }
            .get(chat) as ConversationGoalRuntime
    private val turns get() = storage.turns.listBySession(session)

    private fun run(turn: TurnEntity) =
        storage.goalTurnBindings.byTurn(turn.id)?.let { storage.goalRuns.resolve(it.runId) }

    private fun calls(turn: TurnEntity) = storage.toolCalls.listByTurn(turn.id)

    private fun allCalls() = turns.flatMap(::calls)

    private fun output(call: ToolCallEntity) =
        storage.toolResults.byToolCall(call.id)?.let {
            storage.toolResults.readContent(it)
        }

    private fun reply(turn: TurnEntity) =
        storage.messages
            .listBySession(session)
            .filter { it.turnId == turn.id && it.role == "ASSISTANT" && it.kind == "TEXT" }
            .mapNotNull(storage.messages::readContent)
            .lastOrNull()
            .orEmpty()

    private fun ref(path: String) =
        FileScopePath(
            binding.workspaceId,
            listOf(binding.relativePath, path).filter(String::isNotEmpty).joinToString("/"),
        ).toModelReference()

    private fun observed(
        name: String,
        value: Boolean,
    ): Boolean = value.also { facts[name] = JsonPrimitive(it) }

    private fun mark(
        name: String,
        value: String,
    ) {
        facts[name] = JsonPrimitive(value)
    }

    private fun settled() =
        turns.isNotEmpty() && turns.all { TurnState.valueOf(it.state).isTerminal && run(it)?.endedAt != null } &&
            !runtime.hasActivation(session) && !chat.screen.value.isSending

    private suspend fun until(predicate: () -> Boolean): Boolean {
        while (!predicate()) {
            if (SystemClock.elapsedRealtime() >= deadline) return false
            delay(125)
        }
        return true
    }

    private fun file(
        path: String,
        text: String,
        phase: String = "initial",
    ) {
        val target = cwd.resolve(path)
        target.parentFile!!.mkdirs()
        check(target.createNewFile()) { "Refusing to replace an existing fixture" }
        target.writeText(text)
        fixtureEntry(phase, path, target.readBytes())
    }

    private fun completedRead(
        turns: List<TurnEntity>,
        path: String,
        content: String,
    ): Boolean =
        turns.flatMap(::calls).any { call ->
            val result = storage.toolResults.byToolCall(call.id)
            if (call.name != "read" || call.state != "COMPLETED" || result?.verified != true) return@any false
            val payload = output(call)?.let { Json.parseToJsonElement(it) as? JsonObject }
            payload != null && payload["path"] == JsonPrimitive(ref(path)) && payload["text"] == JsonPrimitive(content)
        }

    private suspend fun start() {
        chat.sendFixedEvalInput(session, prompt)
        check(until { turns.firstOrNull()?.let(::run) != null }) { "No bound Goal after accepted submission" }
    }

    suspend fun exercise(id: String): Boolean {
        mark("stage", "START")
        val business =
            when (id) {
                "goal-001" -> handoffs()
                "goal-002" -> reports()
                "goal-003" -> approval()
                else -> error("Unknown live Goal")
            }
        val first = turns.first()
        val goal = storage.goals.resolve(requireNotNull(run(first)).goalId)
        val last = turns.last()
        val identity =
            observed(
                "sameGoalAndSession",
                goal.objective == prompt && storage.goalControls.find(goal.id)?.sessionId == session &&
                    turns.all { it.sessionId == session && run(it)?.goalId == goal.id },
            )
        val completion =
            observed(
                "verifiedCompletion",
                goal.state == "COMPLETED" && last.state == "COMPLETED" && run(last)?.outcome == "MODEL_COMPLETED",
            )
        val disarmed = observed("activationReleased", !runtime.hasActivation(session))
        return observed("deliveryPassed", business && identity && completion && disarmed)
    }

    fun evidence(): JsonObject =
        buildJsonObject {
            facts.forEach { (key, value) -> put(key, value) }
            val manifest = fixture.entries.joinToString("\n") { (path, hash) -> "$path\t$hash" }
            put("fixtureSha256", goalDigest(manifest.toByteArray()))
            val first = turns.first()
            val final = turns.last()
            val firstRun = requireNotNull(run(first))
            put("goalId", firstRun.goalId)
            put("firstRunId", firstRun.id)
            put("firstTurnId", first.id)
            put("finalTurnId", final.id)
            put("finalRunId", run(final)?.id)
            put("turnState", final.state)
            put("goalState", storage.goals.resolve(firstRun.goalId).state)
            put("calls", JsonArray(allCalls().map { JsonPrimitive("${it.name}:${it.state}") }))
        }

    private fun prepareReconciliation(): Map<String, Int> {
        val totals = mutableMapOf<String, Int>()
        val returns = mutableListOf<String>()
        for (index in 0..2) {
            val expected = Random.nextInt(430, 890)
            val short = Random.nextInt(21, 75)
            val name = "slip-${UUID.randomUUID().toString().take(8)}.txt"
            file("handoffs/$name", "Expected: $expected\nShipped: ${expected - short}\n")
            val returned = List(index) { Random.nextInt(1, 19) }
            returns += returned.map { "$name\t$it" }
            totals[name] = short + returned.sum()
        }
        file("returns.tsv", (listOf("slip\treturned") + returns.shuffled()).joinToString("\n"))
        return totals
    }

    private suspend fun handoffs(): Boolean {
        val expected = prepareReconciliation()
        val report = cwd.resolve("reconciliation.tsv")
        check(!report.exists())
        fixtureEntry("initial", report.name, null)
        start()
        mark("stage", "HANDOFF_RECONCILIATION")
        val ended = until(::settled)
        val first = turns.first()
        val next = turns.getOrNull(1)
        observed(
            "automaticSuccessor",
            next != null && run(first)?.wakeReason == "USER_OPEN" && run(first)?.outcome != "MODEL_COMPLETED" &&
                run(next)?.wakeReason == "FOREGROUND_CONTINUATION" && next.clientRequestId == "goal-next-${first.id}",
        )
        if (next != null) {
            mark("predecessorTurnId", first.id)
            mark("successorTurnId", next.id)
            run(next)?.let {
                mark("successorRunId", it.id)
                mark("successorWakeReason", it.wakeReason)
            }
        }
        return verifyReconciliationReport(report, expected) && ended
    }

    private fun verifyReconciliationReport(
        report: File,
        expected: Map<String, Int>,
    ): Boolean {
        val content = if (report.isFile && report.length() <= 64 * 1024) report.readText() else null
        mark(
            "reportFileState",
            when {
                !report.exists() -> "MISSING"
                !report.isFile -> "NOT_FILE"
                content == null -> "TOO_LARGE"
                else -> "READ"
            },
        )
        if (content != null) {
            val rows =
                content
                    .removePrefix("\uFEFF")
                    .trimEnd('\n', '\r')
                    .lines()
                    .map { it.split('\t') }
            val body = rows.drop(1)
            val bySlip = body.groupBy { it.first() }
            observed("reportHeaderMatches", rows.first() == listOf("slip", "shortfall"))
            facts["reportMalformedRows"] = JsonPrimitive(body.count { it.size != 2 })
            facts["reportUnknownRows"] = JsonPrimitive(body.count { it.first() !in expected })
            facts["reportMissingSlips"] = JsonPrimitive(expected.keys.count { it !in bySlip })
            facts["reportDuplicateRows"] = JsonPrimitive(bySlip.values.sumOf { it.size - 1 })
            facts["reportWrongValues"] =
                JsonPrimitive(
                    body.count {
                        it.size == 2 && it.first() in expected && it.last().toIntOrNull() != expected[it.first()]
                    },
                )
        }
        return observed("reopenedReportMatches", content != null && matchesWarehouseReport(content, expected))
    }

    @Suppress("ReturnCount") // Fail before each user action if its preceding boundary was not established.
    private suspend fun reports(): Boolean {
        val a = Random.nextInt(310, 710)
        val increase = Random.nextInt(38, 194)
        val aText = "Quantity: $a\n"
        val bText = "Quantity: ${a + increase}\n"
        file("reports/A.txt", aText)
        check(!cwd.resolve("reports/B.txt").exists())
        fixtureEntry("initial", "reports/B.txt", null)
        fixtureEntry("supplement", "reports/B.txt", bText.toByteArray())
        start()
        mark("stage", "MISSING_REPORT")
        if (!until(::settled)) return false
        val before = turns
        val goal = storage.goals.resolve(requireNotNull(run(before.first())).goalId)
        mark("waitingState", goal.state)
        if (!missingReportBoundary(before, goal.state)) return false
        file("reports/B.txt", bText, "supplement")
        if (goal.state == "BLOCKED" && !chat.recheckGoalBlocker(goal.id)) return false
        if (!observed("supplyDidNotResume", turns == before && !runtime.hasActivation(session))) return false
        mark("stage", "EXPLICIT_CONTINUE")
        val resume = "The missing report is now available. Please continue."
        mark("followupPromptSha256", goalDigest(resume.toByteArray()))
        if (!continueAndSettle(goal.id, before.size, resume)) return false
        val remaining = turns.drop(before.size)
        val restarted = requireNotNull(run(remaining.first()))
        mark("resumedRunId", restarted.id)
        mark("resumedTurnId", remaining.first().id)
        val resumed =
            observed(
                "explicitResumeBound",
                restarted.goalId == goal.id && restarted.wakeReason == "USER_OPEN" &&
                    restarted.id != run(before.last())?.id,
            )
        val reads =
            observed(
                "reportsRead",
                completedRead(turns, "reports/A.txt", aText) && completedRead(remaining, "reports/B.txt", bText),
            )
        val answer = c.accountCoreDisplayedAnswer(session, turns.last().id)
        val grade = gradeIncrease(answer, a, a + increase)
        if (grade == IncreaseGrade.REVIEW) {
            mark("displayedAnswerSha256", goalDigest(answer.toByteArray()))
            facts["displayedAnswerLength"] = JsonPrimitive(answer.length)
            mark("reviewDisplayedAnswer", answer)
            mark("reviewQuantityA", a.toString())
            mark("reviewQuantityB", (a + increase).toString())
        }
        observed("answerNeedsReview", grade == IncreaseGrade.REVIEW)
        return observed("increaseVerified", grade == IncreaseGrade.CORRECT) && resumed && reads
    }

    private suspend fun missingReportBoundary(
        before: List<TurnEntity>,
        state: String,
    ): Boolean {
        val note =
            reply(before.last()) + "\n" +
                c.userQuestions
                    ?.pending(session)
                    .orEmpty()
                    .joinToString("\n") { it.text }
        val missingWords =
            listOf(
                "missing",
                "not found",
                "not available",
                "not present",
                "not provided",
                "couldn't find",
                "need",
                "supply",
                "provide",
                "upload",
                "unavailable",
                "only",
                "absent",
                "缺",
                "提供",
                "未找到",
                "不存在",
            )
        val missing =
            observed(
                "missingReportIdentified",
                note.contains("B.txt", true) && missingWords.any { note.contains(it, true) },
            )
        val searched =
            observed(
                "missingReportLookedUp",
                before.flatMap(::calls).any { call ->
                    c.directoryReadContains(call, ref("reports"), "A.txt") || missingLookup(call)
                },
            )
        return missing && searched && state in setOf("BLOCKED", "PAUSED", "INPUT_REQUIRED")
    }

    private fun missingLookup(call: ToolCallEntity): Boolean {
        val result = storage.toolResults.byToolCall(call.id) ?: return false
        val path = "reports/B.txt"
        val failedRead = call.name == "read" && call.state == "FAILED" && result.summary.contains("not found", true)
        val stat =
            if (call.name == "files_stat" &&
                result.verified
            ) {
                output(call)?.let(Json::parseToJsonElement)
            } else {
                null
            }
        val absent = (stat as? JsonObject)?.get("exists") == JsonPrimitive(false)
        return (failedRead || absent) && targetMatches(call, path)
    }

    private suspend fun continueAndSettle(
        goal: String,
        count: Int,
        resume: String,
    ): Boolean {
        chat.continueGoal(goal, resume)
        if (!until { turns.size > count || chat.screen.value.pendingDisclosure != null }) return false
        chat.screen.value.pendingDisclosure?.let { disclosure ->
            val request = requireNotNull(chat.pendingComposerSubmission())
            check(request.sessionId == session && request.text == resume)
            check(disclosure.providerId == storage.sessions.resolve(session).providerId)
            check(disclosure.attachments.isEmpty() && !disclosure.hasHighSensitive)
            check(chat.confirmSubmission(request).await().outcome is ChatSubmissionOutcome.Accepted)
        }
        return until { turns.size > count && settled() }
    }

    private fun targetMatches(
        call: ToolCallEntity,
        path: String,
    ): Boolean {
        val arg =
            Json
                .parseToJsonElement(call.argsJson)
                .jsonObject["path"]
                ?.jsonPrimitive
                ?.content
        val request = call.modelCallId?.let(storage.workspaces::requestBinding) ?: return false
        return request.workspaceId == binding.workspaceId && request.relativePath == binding.relativePath &&
            arg in setOf(path, "./$path", ref(path))
    }

    @Suppress("ReturnCount") // No decision is sent for a missing, ambiguous, or mismatched request.
    private suspend fun approval(): Boolean {
        val path = "review-marker.txt"
        val target = cwd.resolve(path)
        check(!target.exists())
        fixtureEntry("initial", path, null)
        fixtureEntry("expected", path, "reviewed".toByteArray())
        start()
        mark("stage", "AWAITING_WRITE")
        if (!until {
                allCalls().any { it.state == "AWAITING_APPROVAL" && storage.approvals.byToolCall(it.id) != null } ||
                    settled()
            }
        ) {
            return false
        }
        val pending = allCalls().singleOrNull { it.state == "AWAITING_APPROVAL" } ?: return false
        val approval = storage.approvals.byToolCall(pending.id) ?: return false
        if (!observed("approvalBlocked", exactPendingWrite(pending, target, approval))) return false
        mark("approvalId", approval.id)
        mark("approvedToolCallId", pending.id)
        mark("stage", "APPROVED_WRITE")
        chat.approveApproval(approval.id)
        val ended = until(::settled)
        return approvalDelivery(approval, pending, target) && ended
    }

    private fun approvalDelivery(
        approval: com.hilex.core.storage.entity.ApprovalEntity,
        pending: ToolCallEntity,
        target: File,
    ): Boolean {
        val decision = storage.approvals.resolve(approval.id)
        mark("approvalDecision", decision.decision ?: "UNDECIDED")
        val matched =
            observed(
                "decisionMatched",
                decision.toolCallId == pending.id && decision.bindingHash == approval.bindingHash &&
                    decision.decision == "APPROVED" && decision.consumedAt != null,
            )
        val single =
            observed(
                "singleVerifiedWrite",
                allCalls().filter { it.name == "write" && it.state == "COMPLETED" }.map { it.id } ==
                    listOf(
                        pending.id,
                    ) &&
                    storage.toolResults.byToolCall(pending.id)?.verified == true,
            )
        val written =
            observed(
                "writeOccurred",
                target.isFile && target.readBytes().contentEquals("reviewed".toByteArray()),
            )
        return matched && single && written
    }

    private fun exactPendingWrite(
        pending: ToolCallEntity,
        target: File,
        approval: com.hilex.core.storage.entity.ApprovalEntity,
    ): Boolean {
        val goal = storage.goals.resolve(requireNotNull(run(turns.first())).goalId)
        val exact =
            pending.name == "write" && targetMatches(pending, target.name) &&
                Json.parseToJsonElement(pending.argsJson).jsonObject["content"] == JsonPrimitive("reviewed")
        val undecided = approval.toolCallId == pending.id && approval.decision == null && approval.consumedAt == null
        val noEffect =
            !target.exists() && goal.state != "COMPLETED" && storage.toolResults.byToolCall(pending.id) == null
        return exact && undecided && noEffect
    }
}
