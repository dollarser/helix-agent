package com.hilex.app.eval

import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.internal.PrefsLineStore
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.test.assertInterruptedTurnLog
import com.hilex.core.model.AgentMode
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnBudgets
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.extensions.mobileuse.config.MobileUseGrantStore
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Properties

/** Dedicated host fixture owns the remote request while this process is killed. */
class UiGoalProcessKillDeviceTest {
    private val hold = ActionResultHold()
    private val unsettled get() =
        InstrumentationRegistry.getArguments().getString("ui.goal.kill.boundary") ==
            "unsettled"
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val container get() = app.appContainer
    private val center get() =
        com.hilex.extensions.mobileuse.automation
            .AutomationPermissionCenter(app)
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val automation get() =
        instrumentation.getUiAutomation(
            android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES,
        )
    private val lines = PrefsLineStore(app, "helix-mobile-use", synchronous = true)
    private val mobileKeys = listOf(MobileUseGrantStore.CONFIG_KEY, MobileUseGrantStore.EXECUTION_KEY)
    private val marker get() = File(app.filesDir, "ui-goal-kill.properties")

    @Test fun completedUiClickIsNotReplayedAfterProcessDeath() =
        runBlocking {
            val args = InstrumentationRegistry.getArguments()
            val port = args.getString("ui.goal.kill.port")?.toIntOrNull()
            assumeTrue("Requires the dedicated UI host kill runner", port != null)
            when (val phase = args.getString("ui.goal.kill.phase")) {
                "prepare" -> {
                    prepare(requireNotNull(port))
                }

                "recover", "recover-final", "abort" -> {
                    val facts = Properties().apply { marker.inputStream().use { load(it) } }
                    try {
                        if (phase != "abort") recover(facts)
                    } finally {
                        if (phase != "recover") cleanup(facts)
                    }
                }

                else -> {
                    error("Unknown host phase: $phase")
                }
            }
        }

    private suspend fun prepare(port: Int) {
        check(!marker.exists()) { "Recover the existing owned fixture first" }
        val previous = container.chatService.runControl.value
        val facts =
            Properties().apply {
                mobileKeys.forEach { key -> setProperty(key, JSONArray(lines.lines(key)).toString()) }
                setProperty("mode", previous.mode.name)
                setProperty("budgets", previous.budgets.toStorageString())
                setProperty("profile", container.profileStore.profile.name)
            }
        save(facts)
        configure(port, facts)
        val chat = container.chatService
        val session = chat.createSession("UI kill fixture", facts.getProperty("provider"), "fixture-model-a")
        facts.setProperty("session", session)
        save(facts)
        container.sessionPermissionEdit.saveSessionConfig(
            session,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            System.currentTimeMillis(),
        )
        prepareUi(facts)
        val goal =
            chat.createGoal(
                "Interrupted UI action",
                listOf("Verified remote result"),
                GoalBudgets(maxGoalRounds = 256),
            )
        facts.setProperty("goal", goal)
        save(facts)
        chat.openSession(session)
        await { chat.screen.value.openSessionId == session }
        chat.setMode(AgentMode.GOAL)
        chat.setTurnBudgets(TurnBudgets(maxOutputTokens = 512))
        facts.setProperty("unsettled", unsettled.toString())
        if (unsettled) hold.install(container, "mobile_click")
        chat.continueGoal(goal, "UI_GOAL_KILL Take a fresh mobile_screen and click the Fixture click button once.")
        awaitRunning(facts)
        await { fixtureClicked(automation) }
        val run =
            container.storage.goalRuns
                .listByGoal(goal)
                .single()
        await {
            container.storage.goalUsageReservations
                .pendingForRun(run.id)
                .any { it.kind == if (unsettled) "TOOL" else "MODEL" }
        }
        recordUiKillRequests(container.storage, facts)
        val pending = container.storage.goalUsageReservations.pendingForRun(run.id)
        val stored = container.storage.goals.resolve(goal)
        facts.setProperty("tokens", (stored.totalTokens + pending.sumOf { it.reservedTokens }).toString())
        facts.setProperty("millis", (stored.runTimeMillis + pending.sumOf { it.reservedMillis }).toString())
        save(facts)
        signalKillReady()
    }

    private fun signalKillReady() {
        InstrumentationRegistry.getInstrumentation().sendStatus(
            2,
            Bundle().apply {
                putString("stream", "UI_GOAL_KILL_READY pid=${android.os.Process.myPid()}\n")
            },
        )
        Thread.sleep(30000)
        error("Host did not kill the executing UI request")
    }

    private suspend fun configure(
        port: Int,
        facts: Properties,
    ) {
        val host = InstrumentationRegistry.getArguments().getString("ui.goal.kill.host") ?: "10.0.2.2"
        require(host in setOf("10.0.2.2", "127.0.0.1"))
        check(container.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
        val provider =
            container.providerService.create(
                ProviderDraft(
                    null,
                    "UI kill fixture",
                    ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                    NormalizedEndpoint.parse("http://$host:$port/v1"),
                    "fixture-model-a",
                    "{}",
                    false,
                ),
                null,
            )
        facts.setProperty("provider", provider)
        save(facts)
        assertTrue(container.providerService.runConnectionTest(provider) is ProbeOutcome.Ok)
        facts.setProperty("tool", "mobile_click")
        save(facts)
    }

    private fun observeEvents() {
        val count =
            java.util.concurrent.atomic
                .AtomicInteger()
        automation.setOnAccessibilityEventListener { event ->
            if (count.incrementAndGet() <= 64) {
                instrumentation.sendStatus(
                    2,
                    Bundle().apply {
                        putString(
                            "stream",
                            "UI_EVENT time=${event.eventTime} type=${event.eventType} " +
                                "window=${event.windowId} package=${event.packageName}\n",
                        )
                    },
                )
            }
        }
    }

    private fun prepareUi(facts: Properties) {
        observeEvents()
        instrumentation.sendStatus(2, Bundle().apply { putString("stream", "UI_SERVICE_READY\n") })
        await { center.serviceState() == com.hilex.extensions.mobileuse.automation.AutomationServiceState.CONNECTED }
        val session = facts.getProperty("session")
        val fixturePackage = instrumentation.context.packageName
        val plugin = container.pluginService.list().single { it.native?.pluginId == "mobile-use" }
        facts.setProperty("selected", (plugin.id in container.pluginService.catalog.selected(session)).toString())
        facts.setProperty("plugin", plugin.id)
        save(facts)
        MobileUseGrantStore(lines::lines, lines::setLines, { null }).configureGlobal(emptySet(), wholePhone = true)
        container.pluginService.catalog.select(session, plugin.id, true)
        requireWholePhoneForMobileModel(session)
        val grant = requireNotNull(center.conversationGrant(session))
        facts.setProperty("mobileUseScope", grant.scope.toScopeRef())
        save(facts)
        val port = evaluationAutomationPort(center, session)
        app.startActivity(
            android.content
                .Intent()
                .setClassName(fixturePackage, AutomationEvaluationActivity::class.java.name)
                .putExtra("recordClicks", true)
                .addFlags(
                    android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK,
                ),
        )
        await {
            automation.rootInActiveWindow?.findAccessibilityNodeInfosByText("FIXTURE_UNCHANGED")?.isNotEmpty() ==
                true
        }
        automation.waitForIdle(300, 5000)
        await {
            port
                .snapshot()
                .snapshot
                ?.nodes
                ?.any { it.text == "Fixture click" } == true
        }
        facts.setProperty(
            "token",
            port
                .snapshot()
                .snapshot!!
                .nodes
                .single { it.text == "Fixture click" }
                .token,
        )
        save(facts)
    }

    private fun awaitRunning(facts: Properties) {
        val approved = mutableSetOf<String>()
        await {
            val turn =
                container.storage.turns
                    .listBySession(facts.getProperty("session"))
                    .singleOrNull()
            val call =
                turn?.let {
                    container.storage.toolCalls
                        .listByTurn(it.id)
                        .singleOrNull { it.name == "mobile_click" }
                }
            if (call != null) {
                assertEquals(facts.getProperty("tool"), call.name)
                assertTrue(
                    org.json
                        .JSONObject(call.argsJson)
                        .getJSONObject("target")
                        .getString("ref")
                        .isNotBlank(),
                )
                if (call.state == "AWAITING_APPROVAL") {
                    val approval = requireNotNull(container.storage.approvals.byToolCall(call.callId))
                    if (approved.add(approval.id)) {
                        container.chatService.approveApproval(approval.id)
                    }
                }
                facts.setProperty("call", call.callId)
                facts.setProperty("turn", turn.id)
            }
            if (unsettled) {
                call?.state == "RUNNING" && hold.reached
            } else {
                call?.state == "COMPLETED" && container.storage.modelCalls
                    .listByTurn(turn.id)
                    .lastOrNull()
                    ?.state == "RUNNING"
            }
        }
    }

    private fun recover(facts: Properties) {
        val conversation = facts.getProperty("session")
        container.toolPipeline // Initialize the plugin and its persisted grant store before querying it.
        assertEquals(facts.getProperty("mobileUseScope"), center.conversationGrant(conversation)?.scope?.toScopeRef())
        val storage = container.storage
        val id = facts.getProperty("goal")
        await { storage.turns.resolve(facts.getProperty("turn")).state == "INTERRUPTED" }
        val goal = storage.goals.resolve(id)
        val run = storage.goalRuns.listByGoal(id).minBy { it.startedAt }
        val turn = storage.turns.resolve(facts.getProperty("turn"))
        val call = storage.toolCalls.listByTurn(turn.id).single { it.name == "mobile_click" }
        assertEquals(
            facts.getProperty("toolCallIds"),
            JSONArray(storage.toolCalls.listByTurn(turn.id).map { it.callId }).toString(),
        )
        assertEquals(facts.getProperty("turn"), turn.id)
        assertEquals(facts.getProperty("call"), call.callId)
        assertEquals("INTERRUPTED", turn.state)
        val wasUnsettled = facts.getProperty("unsettled").toBoolean()
        assertEquals(if (wasUnsettled) "INTERRUPTED" else "COMPLETED", call.state)
        assertInterruptedTurnLog(turn.id, if (wasUnsettled) listOf(call.callId) else emptyList())
        assertEquals(if (wasUnsettled) "BLOCKED(NEEDS_REVIEW)" else "INTERRUPTED", run.outcome)
        assertTrue(run.endedAt != null)
        assertEquals(!wasUnsettled, storage.toolResults.byToolCall(call.callId) != null)
        assertEquals(facts.getProperty("modelCalls").toInt(), run.modelCalls)
        assertEquals(facts.getProperty("tokens").toLong(), run.tokens)
        assertTrue(goal.runTimeMillis >= facts.getProperty("millis").toLong())
        assertTrue(storage.goalUsageReservations.pendingForRun(run.id).isEmpty())
        Thread.sleep(2000)
        assertEquals(run, storage.goalRuns.listByGoal(id).single { it.id == run.id })
        com.hilex.app.test
            .assertReadOnlyRecoverySuccessors(storage, turn)
        assertEquals(call, storage.toolCalls.listByTurn(turn.id).single { it.name == "mobile_click" })
    }

    private suspend fun cleanup(facts: Properties) {
        val chat = container.chatService
        facts.getProperty("session")?.let { stopAndJoinOwnedVisualCase(container, it) }
        chat.closeSession()
        chat.setMode(AgentMode.valueOf(facts.getProperty("mode")))
        chat.setTurnBudgets(TurnBudgets.parse(facts.getProperty("budgets")))
        facts.getProperty("goal")?.let { id ->
            await {
                container.storage.goalRuns
                    .listByGoal(id)
                    .all { it.endedAt != null }
            }
            if (container.storage.goals.find(id) != null) container.privacyDeletionService.deleteGoal(id)
        }
        facts.getProperty("plugin")?.let { plugin ->
            if (!facts.getProperty("selected").toBoolean()) {
                container.pluginService.catalog.select(facts.getProperty("session"), plugin, false)
            }
            mobileKeys.forEach { key ->
                val saved = JSONArray(facts.getProperty(key))
                val original = (0 until saved.length()).map(saved::getString)
                lines.setLines(key, original)
                check(lines.lines(key) == original)
            }
        }
        facts.getProperty("session")?.let { id ->
            if (container.storage.sessions
                    .resolve(id)
                    .archivedAt == null
            ) {
                container.storage.sessions.archive(id, System.currentTimeMillis())
            }
        }
        facts.getProperty("provider")?.let { id ->
            if (container.storage.providerConfigs
                    .list()
                    .any { it.id == id }
            ) {
                container.providerService.delete(id)
            }
        }
        check(marker.delete())
    }

    private fun save(facts: Properties) = marker.outputStream().use { facts.store(it, "Owned UI kill fixture") }

    private fun await(predicate: () -> Boolean) {
        val deadline = android.os.SystemClock.elapsedRealtime() + 15000
        while (!predicate()) {
            if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                error(uiKillDiagnostic(marker, container.storage))
            }
            Thread.sleep(25)
        }
    }
}

private fun fixtureClicked(automation: android.app.UiAutomation): Boolean =
    automation.rootInActiveWindow?.findAccessibilityNodeInfosByText("FIXTURE_CLICKED")?.isNotEmpty() == true

private fun recordUiKillRequests(
    storage: com.hilex.core.storage.HelixStorage,
    facts: Properties,
) {
    val calls = storage.toolCalls.listByTurn(facts.getProperty("turn"))
    facts.setProperty("toolCallIds", JSONArray(calls.map { it.callId }).toString())
    facts.setProperty(
        "modelCalls",
        storage.modelCalls
            .listByTurn(facts.getProperty("turn"))
            .size
            .toString(),
    )
}

private fun uiKillDiagnostic(
    marker: File,
    storage: com.hilex.core.storage.HelixStorage,
): String {
    val facts = Properties().apply { marker.inputStream().use { load(it) } }
    val turns = facts.getProperty("session")?.let(storage.turns::listBySession).orEmpty()
    return "UI kill timeout: $turns; calls=${turns.flatMap { storage.toolCalls.listByTurn(it.id) }}"
}
