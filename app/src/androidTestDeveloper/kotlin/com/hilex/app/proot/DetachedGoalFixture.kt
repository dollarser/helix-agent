package com.hilex.app.proot

import com.hilex.app.HelixApplication
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.provider.ScriptedTaskModelServer
import com.hilex.core.agent.SubmitTurnCommand
import com.hilex.core.model.AgentMode
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.GoalId
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderId
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionId
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnBudgets
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.provider.api.ProbeOutcome
import com.hilex.runtime.proot.client.DetachedJobClient
import com.hilex.runtime.proot.ipc.ProotRuntimeAvailability
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/** Scripted model output, real Provider stream, Goal admission, Dispatcher and Runtime. */
internal class DetachedGoalFixture(
    private val app: HelixApplication,
    private val server: ScriptedTaskModelServer,
) {
    val container = app.appContainer
    val storage = container.storage
    private var provider: String? = null
    lateinit var session: String
    lateinit var goal: String
    var turn = ""

    @Volatile var leaseId: String? = null
    val output get() =
        storage.workspaces
            .managedDirectory(
                requireNotNull(storage.workspaces.binding(session)).workspaceId,
            ).resolve("result.txt")
            .toFile()

    suspend fun prepare() {
        ensureInstalledRuntime(app)
        check(container.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
        check(ProotToolModule.verifyNow() is ProotRuntimeAvailability.Verified)
        val id =
            container.providerService.create(
                ProviderDraft(
                    null,
                    "Detached Goal fixture",
                    ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                    NormalizedEndpoint.parse("http://127.0.0.1:${server.port}/v1"),
                    "fixture-model-a",
                    "{}",
                    false,
                ),
                null,
            )
        provider = id
        check(container.providerService.runConnectionTest(id) is ProbeOutcome.Ok)
        session = container.chatService.createSession("Detached Goal fixture", id, "fixture-model-a")
        storage.sessionPermissionConfigs.setForSession(
            session,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            System.currentTimeMillis(),
        )
        container.chatService.openSession(session)
    }

    suspend fun submit(
        collectInModel: Boolean = true,
        script: String = "sleep 1; printf goal-result > result.txt",
    ) {
        goal =
            container.chatService.createGoal(
                "Produce the original Job result",
                emptyList(),
                GoalBudgets(maxGoalRounds = 256),
            )
        server.arm(
            listOf(
                ScriptedTaskModelServer.Step(LinuxRunTool.NAME) {
                    buildJsonObject {
                        put("script", script)
                        put(
                            "artifacts",
                            kotlinx.serialization.json.JsonArray(
                                listOf(kotlinx.serialization.json.JsonPrimitive("result.txt")),
                            ),
                        )
                        put("run_in_background", true)
                        put("leaseSeconds", 20)
                    }.toString()
                },
                ScriptedTaskModelServer.Step("goal_update") { request ->
                    com.hilex.app.provider
                        .goalFixtureReport(request, "complete", "Original result verified")
                },
                ScriptedTaskModelServer.Step(DetachedJobTools.COLLECT) { originalResult() },
                ScriptedTaskModelServer.Step("goal_update") { request ->
                    com.hilex.app.provider
                        .goalFixtureReport(request, "complete", "Original result verified")
                },
            ).let { if (collectInModel) it else it.take(2) }.withDiscovery(),
        )
        turn =
            container.agentRuntime
                .submit(
                    SubmitTurnCommand(
                        session = SessionId(session),
                        providerId = ProviderId(requireNotNull(provider)),
                        mode = AgentMode.GOAL,
                        text = "Run the detached command, collect its original result, then report completion.",
                        budgets = TurnBudgets(maxOutputTokens = 4096),
                        goalId = GoalId(goal),
                        clientRequestId = UUID.randomUUID().toString(),
                        continuousGoal = false,
                    ),
                ).value
    }

    /** Ordinary Act loop: no fixture-side polling may hide a missing jobs_await integration. */
    suspend fun submitAwaitJourney(
        auto: Boolean = false,
        fast: Boolean = false,
        expireLease: Boolean = false,
        releaseWait: Boolean = false,
    ) {
        fun originalCall(): String {
            val admittedTurn =
                storage.turns
                    .listBySession(session)
                    .single()
                    .id
            return storage.toolCalls
                .listByTurn(admittedTurn)
                .single { it.name == LinuxRunTool.NAME }
                .callId
        }
        server.arm(
            listOf(
                ScriptedTaskModelServer.Step(LinuxRunTool.NAME) {
                    buildJsonObject {
                        val delay =
                            if (expireLease) {
                                "sleep 5; "
                            } else if (fast) {
                                ""
                            } else {
                                "sleep 2; "
                            }
                        put("script", delay + "printf await-result > result.txt")
                        put(
                            "artifacts",
                            kotlinx.serialization.json.JsonArray(
                                listOf(kotlinx.serialization.json.JsonPrimitive("result.txt")),
                            ),
                        )
                        put("run_in_background", true)
                        put("leaseSeconds", if (expireLease) 2 else 20)
                        if (auto) {
                            put("waitMode", "AUTO")
                            put("waitMillis", if (fast || releaseWait) 15_000 else 250)
                        }
                    }.toString()
                },
                ScriptedTaskModelServer.Step("time_now") { "{}" },
                ScriptedTaskModelServer.Step(DetachedJobTools.AWAIT) {
                    buildJsonObject {
                        put(
                            "handles",
                            kotlinx.serialization.json.JsonArray(
                                listOf(kotlinx.serialization.json.JsonPrimitive(originalCall())),
                            ),
                        )
                        put("condition", "ALL")
                    }.toString()
                },
                ScriptedTaskModelServer.Step(DetachedJobTools.COLLECT) {
                    buildJsonObject { put("originalCallId", originalCall()) }.toString()
                },
            ).let { if (fast) it.take(1) else it }.withDiscovery(),
        )
        turn =
            container.agentRuntime
                .submit(
                    SubmitTurnCommand(
                        session = SessionId(session),
                        providerId = ProviderId(requireNotNull(provider)),
                        mode = AgentMode.ACT,
                        text = "Start the task, read the time, await the original job and collect its result.",
                        budgets = TurnBudgets(maxOutputTokens = 4096),
                        clientRequestId = UUID.randomUUID().toString(),
                    ),
                ).value
    }

    private fun List<ScriptedTaskModelServer.Step>.withDiscovery(): List<ScriptedTaskModelServer.Step> =
        flatMap { step ->
            if (step.toolName == "goal_update") {
                listOf(ScriptedTaskModelServer.Step("goal_get") { "{}" }, step)
            } else {
                listOf(
                    ScriptedTaskModelServer.Step("tools_search") {
                        buildJsonObject {
                            put("query", step.toolName)
                            put("limit", 1)
                        }.toString()
                    },
                    step,
                )
            }
        }

    fun originalResult(): String {
        val currentTurn = storage.turns.listBySession(session).single()
        val call = storage.toolCalls.listByTurn(currentTurn.id).single { it.name == LinuxRunTool.NAME }
        val binding = ProotJobBindingStore(storage).resolveDetached(session, call.callId)
        val run = storage.goalRuns.listByGoal(goal).single()
        leaseId =
            storage.goalUsageReservations
                .pendingForRun(run.id)
                .single { it.kind == "TIME_LEASE" }
                .id
        check(storage.goals.resolve(goal).state == "RUNNING")
        val client = DetachedJobClient(app)
        val until = android.os.SystemClock.elapsedRealtime() + 15_000
        while (android.os.SystemClock.elapsedRealtime() < until) {
            if (client
                    .query(binding)
                    .record
                    ?.state
                    ?.isTerminal == true
            ) {
                return buildJsonObject { put("originalCallId", call.callId) }.toString()
            }
            Thread.sleep(100)
        }
        error("Original Goal Job did not terminate")
    }

    suspend fun close() {
        storage.toolCalls.listByTurn(turn).forEach { call ->
            println(
                "Detached Goal fixture: ${call.name} ${call.state}: ${storage.toolResults.byToolCall(
                    call.id,
                )?.summary}",
            )
        }
        if (turn.isNotEmpty()) container.chatService.stopTask(turn)
        container.chatService.closeSession()
        provider?.let { container.providerService.delete(it) }
        output.delete()
    }
}
