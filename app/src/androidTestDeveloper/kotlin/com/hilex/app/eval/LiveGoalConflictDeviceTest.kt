package com.hilex.app.eval

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.infrastructure.agent.RoomGoalOwnership
import com.hilex.app.openTestSessionControl
import com.hilex.app.provider.ProviderDraft
import com.hilex.core.model.AgentMode
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class LiveGoalConflictDeviceTest {
    private val app get() = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val container get() = app.appContainer
    private val storage get() = container.storage
    private val chat get() = container.chatService

    @Test
    fun staleGoalUpdateRereadsRevisionAndSettlesUserBudget(): Unit =
        runBlocking {
            val endpoint = InstrumentationRegistry.getArguments().getString("liveEndpoint")
            assumeTrue("Pass liveEndpoint to enable the live Goal test", endpoint != null)
            val ready = File(app.filesDir, "live-probe-ready")
            check(!ready.exists() || ready.delete()) { "Could not reset proxy marker" }
            val provider =
                container.providerService.create(
                    ProviderDraft(
                        null,
                        "Live Goal conflict",
                        ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                        NormalizedEndpoint.parse(requireNotNull(endpoint)),
                        MODEL,
                        "{}",
                        false,
                    ),
                    null,
                )
            try {
                check(
                    container.providerService.runConnectionTest(provider) is ProbeOutcome.Ok,
                ) { "Provider probe failed" }
                val session = chat.createSession("Live Goal conflict", provider, MODEL)
                try {
                    container.sessionPermissionEdit.saveSessionConfig(
                        session,
                        SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                        System.currentTimeMillis(),
                    )
                    chat.openTestSessionControl(session, AgentMode.ACT, TurnBudgets(16_384))
                    val goal = chat.createGoal(ORIGINAL, emptyList(), GoalBudgets(maxGoalRounds = INITIAL_ROUNDS))
                    storage.withTransaction { RoomGoalOwnership(storage).bind(goal, session) }
                    val turn = submit(session, provider)
                    exerciseConflict(turn, goal, session, ready)
                } finally {
                    val active =
                        storage.turns
                            .listBySession(
                                session,
                            ).filterNot { TurnState.valueOf(it.state).isTerminal }
                    for (turn in active) {
                        chat.stopTurn(turn.id)
                        withTimeout(15_000) {
                            while (!TurnState.valueOf(storage.turns.resolve(turn.id).state).isTerminal) delay(100)
                        }
                    }
                    chat.closeSession()
                    storage.sessions.archive(session, System.currentTimeMillis())
                }
            } finally {
                if (ready.exists()) check(ready.delete()) { "Could not remove proxy marker" }
                container.providerService.delete(provider)
            }
        }

    private suspend fun submit(
        session: String,
        provider: String,
    ): String {
        val request = ChatSubmission(session, 0, UUID.randomUUID().toString(), REQUEST)
        val outcome =
            admitSyntheticSubmission(
                request,
                send = { chat.sendSubmission(it).await() },
                confirm = {
                    val disclosure = requireNotNull(chat.screen.value.pendingDisclosure)
                    check(
                        disclosure.providerId == provider && disclosure.attachments.isEmpty() &&
                            !disclosure.hasHighSensitive,
                    )
                    chat.confirmSubmission(it).await()
                },
                record = {},
            ).outcome
        check(outcome is ChatSubmissionOutcome.Accepted) { "Direct chat submission was not admitted" }
        return outcome.turnId
    }

    private suspend fun exerciseConflict(
        turn: String,
        goal: String,
        session: String,
        ready: File,
    ) {
        val first = awaitFirstRead(turn)
        val snapshot = payload(first, "SUCCEEDED").getValue("goal").jsonObject
        check(snapshot["id"] == JsonPrimitive(goal) && snapshot["objective"] == JsonPrimitive(ORIGINAL))
        val revision = snapshot.getValue("revision").jsonPrimitive.long
        check(chat.editGoalObjective(goal, revision, CONCURRENT)) { "Concurrent user edit failed" }
        val updated = requireNotNull(storage.goalControls.find(goal)).revision
        check(updated == revision + 1)
        check(ready.createNewFile()) { "Could not release proxy after concurrent edit" }

        withTimeout(240_000) {
            while (!TurnState.valueOf(storage.turns.resolve(turn).state).isTerminal) delay(200)
        }
        check(storage.turns.resolve(turn).state == "COMPLETED") { "Chat turn did not complete" }
        val calls = storage.toolCalls.listByTurn(turn)
        val updates = calls.filter { it.name == "goal_update" }
        check(updates.size == 2) { "Expected one stale update and one retry" }
        val (stale, retry) = updates
        val reread =
            calls.lastOrNull {
                it.name == "goal_get" && it.ordinal > stale.ordinal &&
                    it.ordinal < retry.ordinal
            }
        check(reread != null && first.ordinal < stale.ordinal) { "Missing ordered conflict recovery read" }
        check(listOf(first, stale, reread, retry).map { requireNotNull(it.modelCallId) }.distinct().size == 4) {
            "Each decision must follow the preceding model call's tool result"
        }
        reportTrace(updates, snapshot, goal)
        checkBudgetUpdate(stale, snapshot)
        val error = payload(stale, "FAILED")
        check(error["error"] == JsonPrimitive("Goal changed; read goal_get again")) { "Expected revision conflict" }
        check(error["sideEffectFree"] == JsonPrimitive(true))
        val fresh = payload(reread, "SUCCEEDED").getValue("goal").jsonObject
        check(fresh["id"] == JsonPrimitive(goal) && fresh["revision"] == JsonPrimitive(updated))
        check(fresh["objective"] == JsonPrimitive(CONCURRENT))
        check(fresh["max_goal_rounds"] == JsonPrimitive(INITIAL_ROUNDS))
        checkBudgetUpdate(retry, fresh)
        val staged = payload(retry, "SUCCEEDED").getValue("goal").jsonObject
        check(staged["id"] == fresh["id"] && staged["pending_change"] == Json.parseToJsonElement(retry.argsJson))
        withTimeout(10_000) {
            while (storage.goalControls.find(goal)?.pendingJson != null) delay(100)
        }
        val control = requireNotNull(storage.goalControls.find(goal))
        check(control.sessionId == session && control.revision == updated + 2 && control.pendingTurnId == null)
        val settled = storage.goals.resolve(goal)
        check(settled.budgets.maxGoalRounds == REQUESTED_ROUNDS && settled.objective == CONCURRENT) {
            "Requested budget and concurrent objective must both survive settlement"
        }
    }

    private suspend fun awaitFirstRead(turn: String): ToolCallEntity =
        withTimeout(180_000) {
            var call: ToolCallEntity?
            do {
                call = storage.toolCalls.listByTurn(turn).firstOrNull { it.name == "goal_get" }
                if (call != null && storage.toolResults.byToolCall(call.id) != null) break
                check(!TurnState.valueOf(storage.turns.resolve(turn).state).isTerminal) { "Turn ended before goal_get" }
                delay(100)
            } while (true)
            requireNotNull(call)
        }

    private fun reportTrace(
        updates: List<ToolCallEntity>,
        snapshot: JsonObject,
        goal: String,
    ) {
        val settledGoal = storage.goals.resolve(goal)
        val summary =
            updates.joinToString { call ->
                val fields = Json.parseToJsonElement(call.argsJson).jsonObject
                val action =
                    fields["action"]?.jsonPrimitive?.content?.takeIf {
                        it in
                            setOf("edit", "pause", "resume", "complete", "blocked", "in_progress")
                    }
                val result = storage.toolResults.byToolCall(call.id)?.status
                "revision=${fields["revision"]}, idMatched=${fields["goal_id"] == snapshot["id"]}, " +
                    "requestedRounds=${fields["max_goal_rounds"]}, " +
                    "objectivePresent=${"objective" in fields}, action=$action, result=$result"
            }
        InstrumentationRegistry.getInstrumentation().sendStatus(
            0,
            android.os.Bundle().apply {
                putString(
                    "stream",
                    "LIVE_GOAL_CONFLICT [$summary] finalBudget=${settledGoal.budgets.maxGoalRounds} " +
                        "concurrentObjectivePreserved=${settledGoal.objective == CONCURRENT} " +
                        "finalState=${settledGoal.state}\n",
                )
            },
        )
    }

    private fun payload(
        call: ToolCallEntity,
        status: String,
    ): JsonObject {
        val result = requireNotNull(storage.toolResults.byToolCall(call.id)) { "Missing stored tool result" }
        check(result.status == status && result.verified == (status == "SUCCEEDED")) { "Unexpected tool result state" }
        return Json.parseToJsonElement(requireNotNull(storage.toolResults.readContent(result))).jsonObject
    }

    private fun checkBudgetUpdate(
        call: ToolCallEntity,
        read: JsonObject,
    ) {
        val args = Json.parseToJsonElement(call.argsJson).jsonObject
        check(args["goal_id"] == read["id"] && args["revision"] == read["revision"]) { "Update did not echo the read" }
        check(args.keys == setOf("goal_id", "revision", "action", "max_goal_rounds")) { "Expected a budget-only edit" }
        check(args["action"] == JsonPrimitive("edit") && args["max_goal_rounds"] == JsonPrimitive(REQUESTED_ROUNDS))
    }

    private companion object {
        const val MODEL = "gpt-6-luna"
        const val ORIGINAL = "Review the installation checklist."
        const val CONCURRENT = "Review the installation and recovery checklists."
        const val INITIAL_ROUNDS = 4
        const val REQUESTED_ROUNDS = 7
        const val REQUEST = "Change only the current Goal's automatic round budget to 7."
    }
}
