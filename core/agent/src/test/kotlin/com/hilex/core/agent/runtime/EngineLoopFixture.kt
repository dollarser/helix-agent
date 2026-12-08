package com.hilex.core.agent.runtime

import com.hilex.core.agent.AgentLoop
import com.hilex.core.agent.AgentLoopAccounting
import com.hilex.core.agent.AgentLoopEvents
import com.hilex.core.agent.AgentModelAccess
import com.hilex.core.agent.AgentToolGateway
import com.hilex.core.agent.BufferedModelToolCall
import com.hilex.core.agent.ContextCommands
import com.hilex.core.agent.ContextCompactionCycles
import com.hilex.core.agent.ContextCompactionPlan
import com.hilex.core.agent.ContextCompactionRound
import com.hilex.core.agent.ContextCompactionSource
import com.hilex.core.agent.ContextSummaryFormat
import com.hilex.core.agent.GoalModelBudget
import com.hilex.core.agent.LocalToolCallBatch
import com.hilex.core.agent.LoopExecutionControl
import com.hilex.core.agent.LoopNotices
import com.hilex.core.agent.LoopUsageSnapshot
import com.hilex.core.agent.ModelStreamState
import com.hilex.core.agent.RequestProvenanceStore
import com.hilex.core.agent.RunControlConfig
import com.hilex.core.agent.SettledBatch
import com.hilex.core.agent.SettledCall
import com.hilex.core.agent.ToolBatchObserver
import com.hilex.core.agent.ToolBatchRequest
import com.hilex.core.agent.ToolLoopProgress
import com.hilex.core.agent.ToolMessageMaterializer
import com.hilex.core.agent.TurnBudgetTracker
import com.hilex.core.agent.TurnContextAssembler
import com.hilex.core.agent.TurnContextRequest
import com.hilex.core.agent.TurnMessageDraft
import com.hilex.core.agent.WorkspaceBindingSnapshot
import com.hilex.core.agent.turn.TurnRoundCoordinator
import com.hilex.core.model.BoundToolResult
import com.hilex.core.model.Clock
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ModelToolSchema
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.model.Sha256
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.ToolName
import com.hilex.core.workspace.FileScopePath
import com.hilex.provider.api.ModelProvider
import com.hilex.provider.api.ProviderContextSettings
import com.hilex.provider.api.ProviderDescriptor
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

/** Actual AgentLoop and coordinator; only provider, host tools and persistence ports are synthetic. */
internal class EngineLoopFixture(
    private val journal: TurnRoundCoordinator,
    private val store: LifecycleTestStore,
    private val modelEvents: (Int) -> List<ModelEvent>,
) {
    val requests = mutableListOf<ModelRequest>()
    val dispatched = mutableListOf<ToolBatchRequest>()
    val completionOrder = mutableListOf<String>()
    var denied = false
    var unknown = false
    private var nextId = 0
    private val provider =
        object : ModelProvider {
            override val descriptor =
                ProviderDescriptor(
                    "provider",
                    "Synthetic",
                    ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                    "model",
                    NormalizedEndpoint.parse("https://synthetic.invalid/v1"),
                )

            override suspend fun listModels() = error("No catalog access")

            override suspend fun validateConfiguration() = error("No network probes")

            override fun stream(request: ModelRequest) =
                flow {
                    check("manifest:${journal.snapshot().modelCallId}" in store.log)
                    requests += request
                    store.log += "wire:${requests.lastIndex}"
                    modelEvents(requests.lastIndex).forEach { emit(it) }
                }
        }
    private val schemas =
        listOf(
            ModelToolSchema(ToolName("read"), "Read a synthetic value", "{\"type\":\"object\"}"),
        )

    private fun context() = TurnContextRequest("model", store.history.toList(), schemas, 512, ReasoningEffort.OFF)

    private val accounting =
        object : AgentLoopAccounting {
            override suspend fun restore(
                turnId: String,
                providerId: String,
                control: RunControlConfig,
            ): LoopUsageSnapshot? = null

            override suspend fun checkpointModelAdmission(
                turnId: String,
                tracker: TurnBudgetTracker,
            ) {
                store.log += "admitted:${tracker.consumedCalls}"
            }

            override suspend fun checkpointTokens(
                turnId: String,
                tracker: TurnBudgetTracker,
            ) {
                store.log += "tokens:${tracker.consumedTokens}"
            }

            override suspend fun checkpointToolRound(
                turnId: String,
                admittedToolRounds: Int,
            ) {
                store.log += "round:$admittedToolRounds"
            }
        }
    private val assembler =
        object : TurnContextAssembler {
            override suspend fun build(
                sessionId: String,
                turnId: String,
                retryTurnId: String?,
                control: RunControlConfig,
            ) = context()

            override suspend fun rebuild(
                sessionId: String,
                turnId: String,
                retryTurnId: String?,
                control: RunControlConfig,
                previous: TurnContextRequest,
            ) = context()

            override suspend fun buildBackfill(
                sessionId: String,
                turnId: String,
                retryTurnId: String?,
                control: RunControlConfig,
            ) = context()
        }
    private val gateway =
        object : AgentToolGateway {
            override fun loopProgress(turnId: String) = ToolLoopProgress.Decision.CONTINUE

            override fun resetLoopProgress(turnId: String) = Unit

            override fun prepareModelCalls(
                calls: List<BufferedModelToolCall>,
                directory: FileScopePath?,
                request: ModelRequest,
                sessionId: String,
            ): List<BufferedModelToolCall> {
                check(request === requests.last() && sessionId == "session") { "Tool binding lost the request" }
                return calls
            }

            override suspend fun executeBatch(
                request: ToolBatchRequest,
                observer: ToolBatchObserver,
            ): SettledBatch {
                check(journal.snapshot().modelCallClosed && "assistant-committed" in store.log)
                check(request.sessionId == "session" && request.turnId == journal.id)
                dispatched += request
                val calls =
                    request.calls.map { call ->
                        val outcome =
                            when {
                                unknown -> {
                                    ToolDispatchOutcome.ExecutionFailed(
                                        DispatchOutcomeCode.TIMEOUT,
                                        "Receipt lost",
                                        requiresReview = true,
                                    )
                                }

                                denied -> {
                                    ToolDispatchOutcome.Denied(
                                        DispatchOutcomeCode.POLICY_DENIED,
                                        "Synthetic authorization refusal",
                                    )
                                }

                                else -> {
                                    ToolDispatchOutcome.Succeeded(
                                        BoundToolResult("7", Sha256("a".repeat(64)), false, 1),
                                    )
                                }
                            }
                        SettledCall(call.callId, call.name, outcome)
                    }
                calls.reversed().forEach {
                    completionOrder += it.callId
                    observer.settled(it.callId, unknown)
                }
                return SettledBatch(calls, if (unknown) calls.map { it.callId } else emptyList())
            }
        }
    private val messages =
        object : ToolMessageMaterializer {
            override fun assistantToolStepJson(batch: LocalToolCallBatch) =
                JsonArray(
                    batch.calls.map { call ->
                        buildJsonObject {
                            put("id", batch.wireId(call.callId))
                            put("name", call.name)
                            put("arguments", call.arguments)
                        }
                    },
                ).toString()

            override fun toolResultDraft(settled: SettledCall) =
                TurnMessageDraft(
                    ModelRole.TOOL,
                    "TOOL_RESULT",
                    buildJsonObject {
                        put("id", settled.callId)
                        put("name", settled.toolName)
                        val value =
                            when (settled.outcome) {
                                is ToolDispatchOutcome.Denied -> "POLICY_DENIED"
                                is ToolDispatchOutcome.Succeeded -> "7"
                                else -> error("Unknown effects must never be backfilled")
                            }
                        put("value", value)
                    }.toString(),
                )

            override fun progressDraft(decision: ToolLoopProgress.Decision): TurnMessageDraft? = null
        }

    fun loop() =
        AgentLoop(
            accounting,
            object : RequestProvenanceStore {
                override suspend fun inputIds(
                    turnId: String,
                    messageIds: Set<String>,
                ) = emptyList<String>()

                override suspend fun recordWorkspace(
                    modelCallId: String,
                    binding: WorkspaceBindingSnapshot,
                ) = error("No workspace in synthetic task")
            },
            object : AgentModelAccess {
                override suspend fun modelProviderFor(
                    providerId: String,
                    model: String,
                    providerSnapshot: String?,
                ) = provider

                override suspend fun contextSettings(
                    providerId: String,
                    model: String,
                ) = ProviderContextSettings()
            },
            assembler,
            gateway,
            messages,
            object : GoalModelBudget {
                override suspend fun prepare(
                    turnId: String,
                    callId: String,
                    request: ModelRequest,
                ) = request

                override suspend fun finish(
                    turnId: String,
                    callId: String,
                    request: ModelRequest,
                    stream: ModelStreamState,
                ) = Unit

                override suspend fun canContinue(turnId: String) = true
            },
            ContextCompactionCycles { _, _, _, context ->
                ContextCompactionRound(
                    object : ContextCompactionSource {
                        override suspend fun inputFloor(model: String) = 0L

                        override suspend fun plan(
                            request: TurnContextRequest,
                            settings: ProviderContextSettings,
                            force: Boolean,
                            inputScale: Double,
                        ): ContextCompactionPlan? {
                            check(!force)
                            return null
                        }
                    },
                    ContextSummaryFormat("Summarize.", "Preserve facts."),
                    ProviderContextSettings(),
                    context.messages.last().text == ContextCommands.COMPACT,
                )
            },
            object : LoopExecutionControl {
                override fun checkActive(turnId: String) = Unit

                override fun isCancelled(turnId: String) = false
            },
            LoopNotices { it.name },
            AgentLoopEvents { store.log += "event:${it::class.simpleName}" },
            object : Clock {
                override fun now() = Instant.ofEpochMilli(1000)
            },
            { "engine-loop-${++nextId}" },
        )
}
