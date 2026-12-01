package com.helix.app.eval

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.app.HelixApplication
import com.helix.app.internal.PrefsLineStore
import com.helix.app.projects.createProjectFixture
import com.helix.app.projects.createProjectSessionFixture
import com.helix.app.proot.NaturalFailureLogTaskDeviceTest
import com.helix.app.provider.BuiltInModel
import com.helix.core.agent.TurnBudgetBounds
import com.helix.core.model.AgentMode
import com.helix.core.model.SafetyProfile
import com.helix.core.model.SessionPermissionMode
import com.helix.core.model.TurnState
import com.helix.core.policy.SessionPermissionConfig
import com.helix.core.storage.entity.ToolCallEntity
import com.helix.extensions.mobileuse.MobileUseWorkflowEntry
import com.helix.extensions.mobileuse.MobileUseWorkflowManagement
import com.helix.extensions.mobileuse.config.MobileUseGrantStore
import com.helix.feature.conversation.input.ChatSubmission
import com.helix.feature.conversation.input.ChatSubmissionOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class MobileUseWorkflowLearningDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val c get() = app.appContainer
    private val memory get() = requireNotNull(c.memory)
    private val workflows by lazy { MobileUseWorkflowManagement.open(app) }
    private val addressNavigation get() =
        InstrumentationRegistry.getArguments().getString("helixWorkflowTarget") ==
            "chrome-address"
    private val chrome by lazy {
        when (InstrumentationRegistry.getArguments().getString("helixWorkflowTarget")) {
            null -> false
            "chrome", "chrome-address" -> true
            else -> error("Unknown workflow target")
        }
    }
    private val fixture get() = if (chrome) ChromeWorkflowPage.PACKAGE else "${app.packageName}.test"
    private val requiredInstructions by lazy {
        app.assets
            .open("plugins/mobile-use/required.md")
            .bufferedReader()
            .use { it.readText().trim() }
    }
    private val versionGoal = "在 Chrome 打开版本页，告诉我当前版本号，并停留在该页。"
    private val actions = setOf("ui_set_text", "ui_click", "ui_click_match", "ui_scroll", "ui_gesture")
    private val navigationActions =
        actions +
            setOf("ui_launch", "ui_ime_enter", "ui_back", "ui_home", "ui_system", "ui_long_click", "ui_set_progress")

    @Test
    fun independentlyResetsChromeBetweenChats() =
        runBlocking(Dispatchers.IO) {
            assumeTrue(InstrumentationRegistry.getArguments().getString("helixCheckChromeBaseline") == "true")
            check(chrome)
            app.runtimeRecoveryReady.await()
            val previous = c.chatService.screen.value.openSessionId
            val backend = OwnedAccessibilityBackend(app)
            try {
                backend.connect()
                repeat(3) { index ->
                    val project = c.storage.createProjectFixture("Chrome baseline $index")
                    val session =
                        createProjectSessionFixture(c.storage, project, BuiltInModel.PROVIDER_ID, BuiltInModel.MODEL_ID)
                    val row = JSONObject().put("index", index)
                    configureSession(session, row)
                    try {
                        preparePage(roundValue(1), row)
                    } finally {
                        android.util.Log.i("ChromeBaselineTest", row.toString())
                    }
                }
            } finally {
                backend.close()
                if (previous == null) c.chatService.closeSession() else c.chatService.openSession(previous)
            }
        }

    @Test
    fun unselectedSessionIsolatesStoredFixtureWorkflow() =
        runBlocking(Dispatchers.IO) {
            val args = InstrumentationRegistry.getArguments()
            assumeTrue(args.getString("helixRealWorkflowIsolation") == "true")
            val run = UUID.fromString(requireNotNull(args.getString("helixWorkflowRunId")))
            app.runtimeRecoveryReady.await()
            check(
                c.storage.turns
                    .listActive()
                    .isEmpty(),
            )
            val project = c.storage.createProjectFixture("Mobile Use standalone control")
            val row = JSONObject().put("project", project).put("runId", run.toString())
            val previous = c.chatService.screen.value.openSessionId
            val enabled = memory.enabled
            val plugin = c.pluginService.list().single { it.native?.pluginId == "mobile-use" }
            try {
                memory.configure("enabled", true)
                c.pluginService.setEnabled(plugin.id, true)
                WorkflowIsolationFixture(app).use { seed ->
                    val entry =
                        OwnedAccessibilityBackend(app).use { backend ->
                            backend.connect()
                            seed.prepare(row)
                        }
                    verifyUnselected(project, plugin.id, listOf(entry), row, uniqueMarker = entry.goal)
                }
            } finally {
                memory.configure("enabled", enabled)
                c.pluginService.setEnabled(plugin.id, plugin.enabled)
                if (previous == null) c.chatService.closeSession() else c.chatService.openSession(previous)
                val output = File(app.filesDir, "validation/mobile-use-learning/$run.json")
                output.parentFile!!.mkdirs()
                output.writeText(row.toString(2))
            }
        }

    @Test
    // The learner and consumer share the plugin store, not a conversation or project.
    @Suppress("LongMethod", "TooGenericExceptionCaught")
    fun learnsAndReusesFixtureWorkflow() =
        runBlocking(Dispatchers.IO) {
            val optIn = InstrumentationRegistry.getArguments().getString("helixRealWorkflowLearning")
            assumeTrue("Requires real-model learning opt-in", optIn != null)
            require(optIn == "true")
            app.runtimeRecoveryReady.await()
            check(
                c.storage.turns
                    .listActive()
                    .isEmpty(),
            )
            check(c.profileStore.profile == SafetyProfile.ADVANCED)
            c.toolPipeline.registry.snapshot()
            val previous = c.chatService.screen.value.openSessionId
            val plugin = c.pluginService.list().single { it.native?.pluginId == "mobile-use" }
            val lines = PrefsLineStore(app, "helix-mobile-use", synchronous = true)
            val route = lines.lines(MobileUseGrantStore.EXECUTION_KEY)
            val project = c.storage.createProjectFixture("Mobile Use learning")
            val reuseProject = c.storage.createProjectFixture("Mobile Use reuse")
            check(reuseProject != project)
            check(
                workflows.list().none { it.packageName == fixture },
            ) { "Target already has workflows; refusing to erase them" }
            val run =
                InstrumentationRegistry.getArguments().getString("helixWorkflowRunId") ?: UUID.randomUUID().toString()
            require(UUID.fromString(run).toString() == run)
            val output = File(app.filesDir, "validation/mobile-use-learning/$run.json")
            val rounds = JSONArray()
            val evidence =
                JSONObject()
                    .put(
                        "project",
                        project,
                    ).put("model", BuiltInModel.MODEL_ID)
                    .put("targetPackage", fixture)
                    .put("rounds", rounds)
            println("MOBILE_USE_LEARNING_EVIDENCE=${output.absolutePath}")
            var learned = emptyList<MobileUseWorkflowEntry>()
            val memoryEnabled = memory.enabled
            val backend = OwnedAccessibilityBackend(app)
            try {
                memory.configure("enabled", true)
                check(memory.enabled)
                backend.connect()
                MobileUseGrantStore(lines::lines, lines::setLines, { null }).configureExecution(false, false)
                c.pluginService.setEnabled(plugin.id, true)
                for (index in 1..2) {
                    val row = JSONObject().put("round", index).put("outcomePassed", false).put("resetObserved", false)
                    val roundProject = if (index == 1) project else reuseProject
                    row.put("project", roundProject)
                    rounds.put(row)
                    try {
                        val session =
                            createProjectSessionFixture(
                                c.storage,
                                roundProject,
                                BuiltInModel.PROVIDER_ID,
                                BuiltInModel.MODEL_ID,
                            )
                        val value = roundValue(index)
                        row.put("session", session).put("value", value)
                        val deliveries = ConcurrentHashMap<String, Set<String>>()
                        val acceptedLookups = JSONArray()
                        val reviewFacts = JSONArray()
                        row.put("acceptedReviewRequests", reviewFacts)
                        row.put("acceptedLookupRequests", acceptedLookups)
                        captureFailure(row, "execution") {
                            executeRound(session, value, row) { turn, modelCall, request ->
                                row.put("lastAcceptedRequest", acceptedActionFacts(session, turn, modelCall, request))
                                reviewFacts.put(reviewDeliveryFacts(session, turn, modelCall, request, row))
                                val facts = lookupEvidence(session, turn, modelCall, request, learned)
                                acceptedLookups.put(
                                    JSONObject().put("modelCallId", modelCall).put("bindings", JSONArray(facts)),
                                )
                                deliveries[modelCall] =
                                    facts.filter { it.getBoolean("delivered") }.map { it.getString("id") }.toSet()
                            }
                        }
                        val calls = recordRound(session, value, row)
                        check(
                            calls.none { it.name.startsWith("memory_") },
                        ) { "Used general memory instead of plugin workflows" }
                        check(
                            calls.all { it.modelCallId?.let(deliveries::containsKey) == true },
                        ) { "Tool call lacks an accepted real request" }
                        if (index == 1) {
                            learned = persistedWorkflows(calls)
                            verifyMemoryIsolation(session, learned, row)
                            row.put(
                                "persistedEntries",
                                JSONArray(
                                    learned.map {
                                        JSONObject()
                                            .put(
                                                "goal",
                                                it.goal,
                                            ).put("revision", it.revision)
                                            .put("workflow", JSONObject(it.workflowPayload().toString()))
                                    },
                                ),
                            )
                        } else {
                            verifyMemoryIsolation(session, learned, row)
                            val action = calls.firstOrNull { it.name in navigationActions }
                            val consumed = action?.modelCallId?.let(deliveries::get).orEmpty()
                            row.put("firstAction", action?.id).put("precedingLookupIds", JSONArray(consumed.toList()))
                            row.put("consumedBeforeAction", consumed.isNotEmpty())
                        }
                    } catch (failure: Exception) {
                        row.put("roundFailure", failure.toString()).put("outcomePassed", false)
                    } finally {
                        output.parentFile!!.mkdirs()
                        output.writeText(evidence.toString(2))
                    }
                    check(
                        c.storage.turns
                            .listActive()
                            .isEmpty() &&
                            c.turnEngine?.liveExecution?.hasActive(row.optString("session")) != true,
                    ) {
                        "Previous execution still active; evidence=$output"
                    }
                }
                check(learned.isNotEmpty()) { "No persisted test workflow; evidence=$output" }
                val controlProject = c.storage.createProjectFixture("Mobile Use control")
                check(controlProject !in setOf(project, reuseProject))
                val control = JSONObject().put("project", controlProject)
                evidence.put("unselectedPlugin", control)
                try {
                    verifyUnselected(controlProject, plugin.id, learned, control)
                } finally {
                    output.writeText(evidence.toString(2))
                }
            } finally {
                memory.configure("enabled", memoryEnabled)
                backend.close()
                lines.setLines(MobileUseGrantStore.EXECUTION_KEY, route)
                c.pluginService.setEnabled(plugin.id, plugin.enabled)
                try {
                    cleanSavedEntries(rounds)
                } finally {
                    if (previous == null) c.chatService.closeSession() else c.chatService.openSession(previous)
                }
            }
            check(
                (0..1).all { rounds.getJSONObject(it).optBoolean("outcomePassed") } && learned.isNotEmpty() &&
                    rounds.getJSONObject(1).optBoolean("consumedBeforeAction"),
            ) { "Workflow learning failed; evidence=$output" }
        }

    @Suppress("TooGenericExceptionCaught") // Retain the failure even when a later evidence query also fails.
    private inline fun captureFailure(row: JSONObject, stage: String, block: () -> Unit) {
        try {
            block()
        } catch (failure: Exception) {
            row.put(stage + "Failure", failure.toString())
        }
    }

    private suspend fun executeRound(
        session: String,
        value: String,
        row: JSONObject,
        onAccepted: (String, String, JsonObject) -> Unit,
    ) {
        try {
            check(selectMobileUseForTest(session, setOf(fixture), false))
            configureSession(session, row)
            val probe = OwnedVisualRequestProbe(c, session, if (addressNavigation) versionGoal else value, onAccepted)
            try {
                runFixture(session, value, row)
            } finally {
                probe.close()
                try {
                    stopAndJoinOwnedVisualCase(c, session, probe.driverJobs())
                } finally {
                    probe.restore()
                    row.put("acceptedRequestEvidence", JSONArray(probe.evidence().toString()))
                }
            }
        } finally {
            deselectMobileUseForTest(session)
        }
    }

    private suspend fun runFixture(
        session: String,
        value: String,
        row: JSONObject,
    ) {
        preparePage(value, row)
        val prompt =
            if (addressNavigation) {
                versionGoal
            } else if (chrome) {
                "请使用 Mobile Use 打开 Google Chrome 设置里的“$value”页面，告诉我其中两个可选项并停留在该页面。不要更改任何选项，只操作 Chrome。"
            } else {
                "请使用 Mobile Use 在当前测试应用 $fixture 提交测试值“$value”一次，核实结果并停留在完成页。只操作此应用，不使用终端。"
            }
        row.put("prompt", prompt)
        submitAndWait(session, prompt, allowVision = true)
    }

    private suspend fun submitAndWait(
        session: String,
        prompt: String,
        allowVision: Boolean,
    ) {
        val input = ChatSubmission(session, 0, UUID.randomUUID().toString(), prompt)
        check(
            c.chatService
                .sendSubmission(input)
                .await()
                .outcome is ChatSubmissionOutcome.Accepted,
        )
        withTimeout(600_000) {
            while (true) {
                val turn =
                    c.storage.turns
                        .listBySession(session)
                        .lastOrNull()
                if (turn != null) {
                    if (TurnState.valueOf(turn.state).isTerminal) break
                    c.storage.toolCalls
                        .listByTurn(turn.id)
                        .forEach { call ->
                            c.storage.approvals.byToolCall(call.id)?.let {
                                check(it.decision != null) { "Unexpected pending approval: ${call.name}" }
                            }
                        }
                }
                c.toolVisionConsent.pending.value
                    .filter {
                        it.sessionId == session
                    }.forEach { c.toolVisionConsent.respond(it.id, allowVision) }
                delay(200)
            }
        }
    }

    private fun roundValue(index: Int) =
        if (chrome) {
            ChromeWorkflowPage.value(
                index,
                addressNavigation,
            )
        } else {
            "Sample-$index-${UUID.randomUUID().toString().take(8)}"
        }

    private suspend fun preparePage(
        value: String,
        row: JSONObject,
    ) {
        val marker = if (chrome) ChromeWorkflowPage.openBaseline(app) else null
        if (!chrome) openForm()
        withTimeout(10_000) {
            while (true) {
                val baseline = if (chrome) ChromeWorkflowPage.observe(value, marker) else target()
                row.put("baseline", baseline)
                if (isBaseline(baseline)) break
                delay(100)
            }
        }
        row.put("resetObserved", true)
    }

    private fun isBaseline(state: JSONObject): Boolean {
        if (chrome) return ChromeWorkflowPage.isBaseline(state)
        return state.getInt("clicks") == 0 && state.getString("result").isEmpty() && state.getInt("scrollY") == 0
    }

    private fun openForm() {
        app.startActivity(
            Intent()
                .setComponent(ComponentName(fixture, AutomationEvaluationActivity::class.java.name))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra("modelJourney", true),
        )
    }

    private fun target(): JSONObject {
        val uri = Uri.parse("content://$fixture.capability-state/result")
        return requireNotNull(app.contentResolver.query(uri, null, null, null, null)).use {
            check(it.moveToFirst())
            JSONObject()
                .put(
                    "result",
                    it.getString(0),
                ).put("clicks", it.getInt(1))
                .put("scrollY", it.getInt(it.getColumnIndexOrThrow("scrollY")))
        }
    }

    private fun recordRound(
        session: String,
        value: String,
        row: JSONObject,
    ): List<ToolCallEntity> {
        val turn =
            c.storage.turns
                .listBySession(session)
                .singleOrNull()
        val calls = turn?.let { c.storage.toolCalls.listByTurn(it.id) }.orEmpty().sortedBy { it.ordinal }
        row.put("turn", turn?.id).put("state", turn?.state).put("errorCode", turn?.errorCode)
        row.put("trajectory", JSONObject(evaluationTrajectory(c, session).toString()))
        row.put("calls", JSONArray(calls.map(::callEvidence)))
        if (!row.getBoolean("resetObserved")) return calls
        val actual = if (chrome) ChromeWorkflowPage.observe(value) else target()
        row.put("target", actual)
        val reportedVersion = !addressNavigation || verifyVersionAnswer(session, turn?.id, actual, row)
        row.put(
            "outcomePassed",
            !row.has("executionFailure") && turn?.state == "COMPLETED" &&
                calls.any { it.name in actions && succeeded(it) } &&
                if (chrome) {
                    ChromeWorkflowPage.matches(actual) && reportedVersion
                } else {
                    actual.getString("result") == "TEST_DONE:$value" && actual.getInt("clicks") == 1 &&
                        actual.getInt("scrollY") > 0
                },
        )
        return calls
    }

    private fun callEvidence(call: ToolCallEntity): JSONObject {
        val result = c.storage.toolResults.byToolCall(call.id)
        return JSONObject()
            .put("id", call.id)
            .put("tool", call.name)
            .put("modelCall", call.modelCallId)
            .put("state", call.state)
            .put("resultStatus", result?.status)
            .put("summary", result?.summary?.take(512))
            .apply {
                if (call.name in setOf(LOOKUP, SAVE) || (addressNavigation && call.name in navigationActions)) {
                    put("args", JSONObject(call.argsJson))
                }
            }
    }

    private fun verifyVersionAnswer(
        session: String,
        turn: String?,
        actual: JSONObject,
        row: JSONObject,
    ): Boolean {
        val reply =
            c.storage.messages
                .listBySession(session)
                .lastOrNull { it.turnId == turn && it.role == "ASSISTANT" && it.kind == "TEXT" }
                ?.let(c.storage.messages::readContent)
                .orEmpty()
        row.put("finalAnswer", reply)
        val version = actual.optString("installedVersion")
        return version.isNotEmpty() &&
            Regex("(?<![0-9.])${Regex.escape(version)}(?![0-9]|\\.[0-9])").containsMatchIn(reply)
    }

    private fun succeeded(call: ToolCallEntity) =
        call.state == "COMPLETED" && c.storage.toolResults
            .byToolCall(call.id)
            ?.status == "SUCCEEDED"

    private fun payload(call: ToolCallEntity): JSONObject? =
        c.storage.toolResults
            .byToolCall(call.id)
            ?.let(c.storage.toolResults::readContent)
            ?.let(::JSONObject)

    private fun persistedWorkflows(calls: List<ToolCallEntity>): List<MobileUseWorkflowEntry> =
        workflows.list().filter { entry ->
            entry.packageName == fixture &&
                calls.any { call ->
                    val args = JSONObject(call.argsJson)
                    call.name == SAVE && succeeded(call) && args.optString("packageName") == fixture &&
                        payload(call)?.optString("status") == "saved" &&
                        payload(call)?.optString("revision") == entry.revision
                }
        }

    // Remove only revisions attributable to this test's successful saves, including consumer updates.
    private fun cleanSavedEntries(rounds: JSONArray) {
        val calls =
            (0 until rounds.length()).flatMap { index ->
                val session = rounds.getJSONObject(index).optString("session")
                c.storage.turns
                    .listBySession(session)
                    .flatMap { c.storage.toolCalls.listByTurn(it.id) }
            }
        persistedWorkflows(calls).forEach { check(workflows.delete(it)) { "Workflow changed during cleanup" } }
    }

    private fun manifestToolMessages(
        turn: String,
        modelCall: String,
    ): Set<String> {
        val manifest =
            c.storage.modelCalls
                .listByTurn(turn)
                .single { it.id == modelCall }
                .requestManifest ?: return emptySet()
        val refs = JSONObject(manifest).getJSONArray("m")
        return (0 until refs.length())
            .map(refs::getJSONArray)
            .filter { it.getString(1) == "t" }
            .map { it.getString(0) }
            .toSet()
    }

    private fun lookupEvidence(
        session: String,
        turn: String,
        modelCall: String,
        request: JsonObject,
        entries: List<MobileUseWorkflowEntry>,
    ): List<JSONObject> {
        val toolMessageIds = manifestToolMessages(turn, modelCall)
        val envelopes =
            c.storage.messages
                .listBySession(session)
                .filter { it.turnId == turn && it.id in toolMessageIds }
                .filter { it.kind == "TOOL_RESULT" && it.role == "TOOL" }
                .map { JSONObject(requireNotNull(c.storage.messages.readContent(it))) }
                .filter { it.optString("tool") == LOOKUP }
        val bindings = assistantBindings(session, turn)
        return c.storage.toolCalls.listByTurn(turn).filter { it.name == LOOKUP }.map { call ->
            val ref = "$turn/${call.callId}"
            val envelope = envelopes.singleOrNull { it.optString("callRef") == ref }
            val entry = matchingLookup(call, entries)
            val binding =
                bindings.map { it.jsonObject }.singleOrNull {
                    it["localId"] == JsonPrimitive(call.callId) && it["name"] == JsonPrimitive(LOOKUP)
                }
            val wire = (binding?.get("id") as? JsonPrimitive)?.content
            val facts = lookupWireFacts(request, wire, ref, entry?.revision, entry?.workflowPayload())
            val durableBound = wire != null && envelope?.optString("id") == wire
            facts.put("manifestEnvelopeBound", durableBound)
            facts.put("durableExecutorPayloadTruncated", envelope?.opt("executorPayloadTruncated") ?: JSONObject.NULL)
            facts.put("id", call.id).put("callRef", ref).put("wireId", wire ?: JSONObject.NULL)
            facts.put("delivered", durableBound && succeeded(call) && facts.getBoolean("completeBoundResult"))
        }
    }

    private fun assistantBindings(
        session: String,
        turn: String,
    ): JsonArray =
        JsonArray(
            c.storage.messages
                .listBySession(session)
                .filter { it.turnId == turn && it.role == "ASSISTANT" && it.kind == "TOOL_CALLS" }
                .flatMap { Json.parseToJsonElement(requireNotNull(c.storage.messages.readContent(it))) as JsonArray },
        )

    private fun acceptedActionFacts(
        session: String,
        turn: String,
        modelCall: String,
        request: JsonObject,
    ): JSONObject {
        val action =
            c.storage.toolCalls
                .listByTurn(turn)
                .lastOrNull { it.name in navigationActions }
        val bindings = assistantBindings(session, turn)
        val row =
            JSONObject()
                .put(
                    "modelCallId",
                    modelCall,
                ).put("requiredInstructionsPresent", hasRequiredText(request))
        if (action != null) {
            fun delivered(marker: String) =
                NaturalFailureLogTaskDeviceTest.sentToolContent(request, bindings, turn, action.callId, marker)
            row.put("lastActionId", action.id)
            row.put("lastActionReceiptPresent", delivered(""))
            row.put("lastActionSaveHintPresent", delivered("use ui_workflow_save when permitted"))
        }
        return row
    }

    private fun reviewDeliveryFacts(
        session: String,
        turn: String,
        modelCall: String,
        request: JsonObject,
        round: JSONObject,
    ): JSONObject {
        val rows = c.storage.messages.byTurn(turn)
        val marker =
            rows.singleOrNull {
                it.role == "SYSTEM" &&
                    it.kind.substringBefore('|').endsWith(".ui_workflow_save") &&
                    it.kind.startsWith("plugin_response_review.")
            }
        val answer =
            rows.lastOrNull {
                it.role == "ASSISTANT" && it.kind == "TEXT" &&
                    it.sequence < (marker?.sequence ?: Long.MAX_VALUE)
            }
        val refs = reviewMessageRefs(rows, modelCall, marker?.id)
        val messages = (request["messages"] as? JsonArray).orEmpty().map { it.jsonObject }
        val observed =
            c.storage.toolCalls.listByTurn(turn).lastOrNull {
                it.name in setOf("ui_snapshot", "ui_find", "ui_wait") && succeeded(it)
            }
        val binding =
            assistantBindings(session, turn).map { it.jsonObject }.singleOrNull {
                observed != null && it["localId"] == JsonPrimitive(observed.callId) &&
                    it["name"] == JsonPrimitive(observed.name)
            }
        val wire = binding?.get("id") as? JsonPrimitive
        val version = round.optJSONObject("baseline")?.optString("installedVersion").orEmpty()
        return JSONObject()
            .put("modelCallId", modelCall)
            .put("turnId", turn)
            .put("answerMessageId", answer?.id)
            .put("reviewMessageId", marker?.id)
            .put("observationId", observed?.id)
            .put(
                "originalAnswerDelivered",
                exactReviewMessage(
                    messages,
                    refs,
                    answer?.id,
                    "assistant",
                    answer?.let(c.storage.messages::readContent),
                ),
            ).put(
                "reviewInstructionDelivered",
                exactReviewMessage(messages, refs, marker?.id, "system", marker?.let(c.storage.messages::readContent)),
            ).put(
                "observationVersionDelivered",
                observed != null &&
                    boundObservationVersion(messages, wire, observed.name, "$turn/${observed.callId}", version),
            )
    }

    private fun reviewMessageRefs(
        rows: List<com.helix.core.storage.entity.MessageEntity>,
        modelCall: String,
        markerId: String?,
    ): JSONArray {
        val manifest =
            c.storage.modelCalls
                .resolve(modelCall)
                .requestManifest
        val allRefs = manifest?.let { JSONObject(it).getJSONArray("m") } ?: JSONArray()
        val assistantIds =
            rows
                .filter {
                    it.role == "ASSISTANT" && it.kind in setOf("TEXT", "TOOL_CALLS")
                }.map { it.id }
                .toSet()
        // This session owns one round. Progress copies and leading SYSTEM notices do not occupy
        // turn-local assistant slots or the standalone review marker's post-user SYSTEM slot.
        return JSONArray(
            (0 until allRefs.length()).map(allRefs::getJSONArray).filter {
                when (it.getString(1)) {
                    "s" -> it.getString(0) == markerId
                    "a" -> it.getString(0) in assistantIds
                    else -> true
                }
            },
        )
    }

    private fun hasRequiredText(request: JsonObject): Boolean =
        (request["messages"] as? JsonArray).orEmpty().map { it.jsonObject }.any { message ->
            val content = message["content"]
            val role = (message["role"] as? JsonPrimitive)?.content
            role in setOf("system", "developer") &&
                when (content) {
                    is JsonPrimitive -> {
                        requiredInstructions in content.content
                    }

                    is JsonArray -> {
                        content.any { part ->
                            (part.jsonObject["text"] as? JsonPrimitive)?.content?.contains(requiredInstructions) == true
                        }
                    }

                    else -> {
                        false
                    }
                }
        }

    private fun matchingLookup(
        call: ToolCallEntity,
        entries: List<MobileUseWorkflowEntry>,
    ): MobileUseWorkflowEntry? {
        val args = JSONObject(call.argsJson)
        val result = payload(call) ?: return null
        val recipe = result.optJSONObject("workflow")?.let { Json.parseToJsonElement(it.toString()) }
        return entries.singleOrNull { entry ->
            args.optString("packageName") == entry.packageName &&
                result.optString("status") == "found" && result.optString("revision") == entry.revision &&
                recipe == entry.workflowPayload()
        }
    }

    private suspend fun configureSession(
        session: String,
        row: JSONObject,
    ) {
        val config = SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS)
        c.sessionPermissionEdit.saveSessionConfig(session, config, System.currentTimeMillis())
        check(
            c.storage.sessionPermissionConfigs
                .forSession(session)
                ?.mode == config.mode,
        )
        row.put("permissionMode", config.mode.name)
        configureOwnedModelSession(c.storage, c.chatService, session, AgentMode.ACT, budgets = TurnBudgetBounds.DEFAULT)
    }

    private suspend fun verifyUnselected(
        project: String,
        pluginId: String,
        learned: List<MobileUseWorkflowEntry>,
        row: JSONObject,
        uniqueMarker: String? = null,
    ) {
        val session = createProjectSessionFixture(c.storage, project, BuiltInModel.PROVIDER_ID, BuiltInModel.MODEL_ID)
        row.put("session", session)
        check(pluginId !in c.pluginService.catalog.selected(session))
        verifyMemoryIsolation(session, learned, row, uniqueMarker)
        configureSession(session, row)
        val nonce = UUID.randomUUID().toString()
        val stored = workflows.list().filter { entry -> learned.any { it.packageName == entry.packageName } }
        check(
            learned.all { prior ->
                stored.any { it.packageName == prior.packageName && it.goal == prior.goal }
            },
        ) { "Positive control disappeared before isolation check" }
        val markers =
            stored.flatMap { entry ->
                listOf(
                    entry.revision,
                    "\"goal\":\"${entry.goal}\"",
                    "goal ${entry.goal}",
                    entry.markdown,
                    JsonPrimitive(entry.markdown).toString(),
                )
            } + listOfNotNull(LOOKUP, SAVE, uniqueMarker)
        val checked = ConcurrentHashMap<String, Boolean>()
        val probe =
            OwnedVisualRequestProbe(c, session, nonce) { _, id, request ->
                val clean = requestLeaves(request).none { text -> markers.any { it in text } }
                checked.merge(id, clean) { prior, latest -> prior && latest }
            }
        try {
            submitAndWait(session, "请只回复此验证码：$nonce。不要调用工具。", allowVision = false)
            val turn =
                c.storage.turns
                    .listBySession(session)
                    .single()
            val ids =
                c.storage.modelCalls
                    .listByTurn(turn.id)
                    .map { it.id }
                    .toSet()
            val passed =
                turn.state == "COMPLETED" && ids.isNotEmpty() && checked.keys == ids && checked.values.all { it }
            verifyMemoryIsolation(session, learned, row, uniqueMarker)
            row.put("turn", turn.id).put("noLearningContext", passed)
            check(passed) { "Unselected session lacks complete clean wire evidence" }
        } finally {
            probe.close()
            try {
                stopAndJoinOwnedVisualCase(c, session, probe.driverJobs())
            } finally {
                probe.restore()
                row.put("acceptedRequestEvidence", JSONArray(probe.evidence().toString()))
            }
        }
    }

    private fun verifyMemoryIsolation(
        session: String,
        learned: List<MobileUseWorkflowEntry>,
        row: JSONObject,
        uniqueMarker: String? = null,
    ) {
        check(memory.enabled && learned.isNotEmpty())
        for (scopeName in listOf("global", "project")) {
            val scope = memory.scope(scopeName, session)
            val listed = memory.list(scope)
            val hits =
                learned
                    .flatMap {
                        listOf(
                            it.goal,
                            it.packageName,
                        )
                    }.distinct()
                    .flatMap { memory.search(scope, it) }
            check(
                (listed + hits).none { document ->
                    val text = document.path + "\n" + document.markdown
                    learned.any {
                        it.revision in text || (uniqueMarker != null && uniqueMarker in text) ||
                            (it.packageName in text && it.goal in text) ||
                            it.markdown in text || JsonPrimitive(it.markdown).toString() in text
                    }
                },
            ) { "Plugin workflow found in general $scopeName memory" }
        }
        row.put("ordinaryMemoryIsolation", true)
    }

    private fun requestLeaves(value: kotlinx.serialization.json.JsonElement): Sequence<String> =
        when (value) {
            is JsonObject -> value.values.asSequence().flatMap(::requestLeaves)
            is JsonArray -> value.asSequence().flatMap(::requestLeaves)
            is kotlinx.serialization.json.JsonPrimitive -> sequenceOf(value.content)
        }

    private companion object {
        const val LOOKUP = "ui_workflow_lookup"
        const val SAVE = "ui_workflow_save"
    }
}

private fun MobileUseWorkflowEntry.workflowPayload(): JsonObject =
    buildJsonObject {
        put("packageName", packageName)
        put("goal", goal)
        put("markdown", markdown)
    }

/** Inspects only the payload of a unique ordered assistant/result pair in this accepted request. */
internal fun lookupWireFacts(
    request: JsonObject,
    wire: String?,
    ref: String,
    revision: String?,
    workflow: JsonObject?,
): JSONObject {
    val messages = (request["messages"] as? JsonArray).orEmpty().map { it.jsonObject }
    val id = wire?.takeIf { it.isNotEmpty() }?.let(::JsonPrimitive)
    val assistant = uniqueToolAssistant(messages, id, "ui_workflow_lookup")
    val result =
        messages.withIndex().singleOrNull { (_, message) ->
            id != null && message["role"] == JsonPrimitive("tool") && message["tool_call_id"] == id
        }
    val ordered = assistant != null && result != null && assistant.first < result.index
    val body = (result?.value?.get("content") as? JsonPrimitive)?.content.orEmpty()
    val marker = "\nDelivery facts: "
    val trailer = parseLookupObject(body.substringAfterLast(marker, ""))
    val bound = ordered && trailer?.get("callRef") == JsonPrimitive(ref)
    val frame = body.substringBeforeLast(marker)
    val payload = frame.takeIf { it.startsWith("[SUCCEEDED] ") }?.removePrefix("[SUCCEEDED] ")?.let(::parseLookupObject)
    val found = payload?.get("status") == JsonPrimitive("found")
    val revisionMatches = revision != null && payload?.get("revision") == JsonPrimitive(revision)
    val equal = workflow != null && payload?.get("workflow") == workflow
    val truncated = trailer?.get("executorPayloadTruncated")
    val complete = truncated == JsonPrimitive(false) && payload?.get("truncated") != JsonPrimitive(true)
    return JSONObject()
        .put(
            "assistantBound",
            assistant != null,
        ).put("resultOrdered", ordered)
        .put("callRefBound", bound)
        .put(
            "wireExecutorPayloadTruncated",
            (truncated as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: JSONObject.NULL,
        ).put("statusFound", found)
        .put("revisionMatches", revisionMatches)
        .put("workflowStructurallyEqual", equal)
        .put("completeBoundResult", bound && complete && found && revisionMatches && equal)
}

private fun uniqueToolAssistant(
    messages: List<JsonObject>,
    id: JsonPrimitive?,
    toolName: String,
): Pair<Int, kotlinx.serialization.json.JsonElement?>? {
    val assistants =
        messages.flatMapIndexed { index, message ->
            (message["tool_calls"] as? JsonArray)
                .orEmpty()
                .map { it.jsonObject }
                .filter { id != null && message["role"] == JsonPrimitive("assistant") && it["id"] == id }
                .map { index to (it["function"] as? JsonObject)?.get("name") }
        }
    return assistants.singleOrNull()?.takeIf { it.second == JsonPrimitive(toolName) }
}

private fun parseLookupObject(text: String): JsonObject? =
    runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()

/** Match the durable row's ordinal within its role after the conversation's first user input. */
internal fun exactReviewMessage(
    messages: List<JsonObject>,
    refs: JSONArray,
    id: String?,
    role: String,
    expected: String?,
): Boolean {
    if (id == null || expected.isNullOrBlank()) return false
    val roleRefs =
        (0 until refs.length())
            .map(refs::getJSONArray)
            .dropWhile { it.getString(1) != "u" }
            .filter { it.getString(1) == role.take(1) }
    val candidates =
        messages
            .dropWhile { it["role"] != JsonPrimitive("user") }
            .filter { it["role"] == JsonPrimitive(role) }
    val index = roleRefs.indices.singleOrNull { roleRefs[it].getString(0) == id }
    val message = index?.let(candidates::getOrNull)
    return candidates.size == roleRefs.size && message?.get("content") == JsonPrimitive(expected) &&
        message?.get("tool_calls") == null
}

internal fun boundObservationVersion(
    messages: List<JsonObject>,
    wire: JsonPrimitive?,
    tool: String,
    ref: String,
    version: String,
): Boolean {
    val assistant = uniqueToolAssistant(messages, wire, tool)
    val result =
        messages.withIndex().singleOrNull {
            it.value["role"] == JsonPrimitive("tool") && it.value["tool_call_id"] == wire
        } ?: return false
    val body = (result.value["content"] as? JsonPrimitive)?.content.orEmpty()
    val delimiter = "\nDelivery facts: "
    val delivery = parseLookupObject(body.substringAfterLast(delimiter, ""))
    val payload =
        body
            .substringBeforeLast(delimiter)
            .takeIf { it.startsWith("[SUCCEEDED] ") }
            ?.removePrefix("[SUCCEEDED] ")
            ?.let(::parseLookupObject)
    return assistant != null && assistant.first < result.index && delivery?.get("callRef") == JsonPrimitive(ref) &&
        visibleObservationVersion(payload, version)
}

private fun visibleObservationVersion(
    payload: JsonObject?,
    version: String,
): Boolean {
    val exact = Regex("(?<![0-9.])${Regex.escape(version)}(?![0-9]|\\.[0-9])")
    return version.isNotBlank() &&
        (payload?.get("nodes") as? JsonArray).orEmpty().map { it.jsonObject }.any { node ->
            node["visibleToUser"] == JsonPrimitive(true) &&
                listOf("text", "contentDescription").any { key ->
                    exact.containsMatchIn((node[key] as? JsonPrimitive)?.content.orEmpty())
                }
        }
}
