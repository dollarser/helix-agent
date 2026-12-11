package com.hilex.core.agent

import com.hilex.core.model.AgentMode
import com.hilex.core.model.BoundToolResult
import com.hilex.core.model.Clock
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ModelToolSchema
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.model.Sha256
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.model.ToolName
import com.hilex.core.model.TurnBudgets
import com.hilex.core.workspace.FileScopePath
import com.hilex.provider.api.ModelProvider
import com.hilex.provider.api.ProviderContextSettings
import com.hilex.provider.api.ProviderDescriptor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

/** No App, Room or Android runtime is used; this fixture makes no HTTP requests and holds no credentials. */
class HeadlessLoopFixture(
    turnId: String = "turn",
    private val modelEvents: (Int) -> List<ModelEvent>,
) {
    val observedEvents = mutableListOf<String>()
    var observations =
        com.hilex.core.model
            .RunObservationSink { _, event, _, _ -> observedEvents += event }
    val journal = HeadlessTurnJournal(turnId)
    val requests = mutableListOf<ModelRequest>()
    var bindProvider: (ModelProvider) -> ModelProvider = { it }
    var verifyProviderSnapshot: (String?) -> Unit = {}
    val backfillRetryIds = mutableListOf<String?>()
    val events = mutableListOf<AgentLoopEvent>()
    val dispatched = mutableListOf<ToolBatchRequest>()
    val control = RunControlConfig(AgentMode.ACT, true, TurnBudgets(maxOutputTokens = 4096))
    var cancelled = false
    var inferenceRecovery = false
    var retryBackoff: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) }
    var cancelAfterEvent: Int? = null
    var unknown = false
    var reverseResults = false
    var stopProgress = false
    var failEvents = false
    var beforeTools: () -> Unit = {}
    var dispatch: ((BufferedModelToolCall) -> ToolDispatchOutcome)? = null
    var modelCallCount = 0
    var tokenCount = 0L
    var restored: LoopUsageSnapshot? = null
    var source: ContextCompactionSource? = null
    var admitGoalRequest: (ModelRequest) -> Boolean = { true }
    private var ids = 0
    private val settings = ProviderContextSettings()
    private val summaries = ContextSummaryFormat("Summarize.", "Preserve facts.")
    var tools = listOf(ModelToolSchema(ToolName("read"), "Read a fixture value", "{\"type\":\"object\"}"))

    var responseReview = false
    var reviewDocumentPath: String? = null

    private fun context() =
        TurnContextRequest(
            "fixture",
            journal.history.toList(),
            tools,
            512,
            ReasoningEffort.OFF,
            responseReview = responseReview,
            reviewDocumentPath = reviewDocumentPath,
        )

    private val provider =
        object : ModelProvider {
            override val allowsInferenceRetry get() = inferenceRecovery
            override val descriptor: ProviderDescriptor
                get() =
                    ProviderDescriptor(
                        "p",
                        "Fixture",
                        com.hilex.core.model.ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                        "fixture",
                        com.hilex.core.model.NormalizedEndpoint
                            .parse("https://synthetic.invalid/v1"),
                    )

            override suspend fun listModels() = error("No catalog network access is permitted")

            override suspend fun validateConfiguration() = error("No connection probe is permitted")

            override fun stream(request: ModelRequest): Flow<ModelEvent> =
                flow {
                    val call = journal.snapshot().modelCallId
                    check("manifest:$call" in journal.log) { "wire request preceded durable manifest" }
                    requests += request
                    val index = requests.lastIndex
                    journal.log += "wire:$index"
                    modelEvents(index).forEachIndexed { ordinal, event ->
                        emit(event)
                        if (cancelAfterEvent == ordinal) cancelled = true
                    }
                }
        }

    private val accounting =
        object : AgentLoopAccounting {
            override suspend fun restore(
                turnId: String,
                providerId: String,
                control: RunControlConfig,
            ) = restored

            override suspend fun checkpointModelAdmission(
                turnId: String,
                tracker: TurnBudgetTracker,
            ) {
                modelCallCount = tracker.consumedCalls
            }

            override suspend fun checkpointTokens(
                turnId: String,
                tracker: TurnBudgetTracker,
            ) {
                tokenCount = tracker.consumedTokens
            }

            override suspend fun checkpointToolRound(
                turnId: String,
                admittedToolRounds: Int,
            ) {
                journal.log += "round:$admittedToolRounds"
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
            ): TurnContextRequest {
                backfillRetryIds += retryTurnId
                return context()
            }
        }
    private val gateway =
        object : AgentToolGateway {
            override fun loopProgress(turnId: String) =
                if (stopProgress) ToolLoopProgress.Decision.STOP else ToolLoopProgress.Decision.CONTINUE

            override fun resetLoopProgress(turnId: String) {
                stopProgress = false
            }

            override fun prepareModelCalls(
                calls: List<BufferedModelToolCall>,
                directory: FileScopePath?,
                request: ModelRequest,
                sessionId: String,
            ) = calls

            override suspend fun executeBatch(
                request: ToolBatchRequest,
                observer: ToolBatchObserver,
            ): SettledBatch {
                check(journal.snapshot().modelCallClosed) { "execution preceded assistant commit" }
                check(request.modelCallId == journal.snapshot().modelCallId) { "batch lost its original model call" }
                beforeTools()
                dispatched += request
                val outcomes =
                    request.calls.map { call ->
                        val outcome =
                            if (unknown) {
                                ToolDispatchOutcome.ExecutionFailed(
                                    DispatchOutcomeCode.TIMEOUT,
                                    "Uncertain fixture",
                                    requiresReview = true,
                                )
                            } else {
                                dispatch?.invoke(
                                    call,
                                ) ?: ToolDispatchOutcome.Succeeded(
                                    BoundToolResult("7", Sha256("a".repeat(64)), false, 1),
                                )
                            }
                        observer.settled(call.callId, unknown)
                        SettledCall(call.callId, call.name, outcome)
                    }
                return SettledBatch(
                    if (reverseResults) outcomes.reversed() else outcomes,
                    if (unknown) request.calls.map { it.callId } else emptyList(),
                )
            }
        }
    private val materializer =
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
                        put(
                            "value",
                            (settled.outcome as? ToolDispatchOutcome.Succeeded)?.result?.payload
                                ?: settled.outcome.toString(),
                        )
                    }.toString(),
                )

            override fun progressDraft(decision: ToolLoopProgress.Decision): TurnMessageDraft? =
                if (decision == ToolLoopProgress.Decision.STOP) {
                    TurnMessageDraft(ModelRole.SYSTEM, "loop_exhausted", "Stop without progress.")
                } else {
                    null
                }
        }

    fun loop(guard: (suspend (String, String, ProviderDescriptor, ModelRequest) -> Unit)? = null): AgentLoop =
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
                ) {
                    journal.log += "workspace:$modelCallId"
                }
            },
            object : AgentModelAccess {
                override suspend fun modelProviderFor(
                    providerId: String,
                    model: String,
                    providerSnapshot: String?,
                ) = bindProvider(provider.also { verifyProviderSnapshot(providerSnapshot) })

                override suspend fun contextSettings(
                    providerId: String,
                    model: String,
                ) = settings
            },
            assembler,
            gateway,
            materializer,
            object : GoalModelBudget {
                override suspend fun prepare(
                    turnId: String,
                    callId: String,
                    request: ModelRequest,
                ) = request.takeIf(admitGoalRequest)

                override suspend fun finish(
                    turnId: String,
                    callId: String,
                    request: ModelRequest,
                    stream: ModelStreamState,
                ) {
                    journal.log += "usage:$callId"
                }

                override suspend fun canContinue(turnId: String) = true
            },
            ContextCompactionCycles { _, _, _, context ->
                ContextCompactionRound(
                    source ?: object : ContextCompactionSource {
                        override suspend fun inputFloor(model: String) = 0L

                        override suspend fun plan(
                            request: TurnContextRequest,
                            settings: ProviderContextSettings,
                            force: Boolean,
                            inputScale: Double,
                        ): ContextCompactionPlan? {
                            // No old history exists in ordinary short fixture tasks.
                            check(!force) { "unexpected compaction" }
                            return null
                        }
                    },
                    summaries,
                    settings,
                    context.messages.last().text == ContextCommands.COMPACT,
                )
            },
            object : LoopExecutionControl {
                override fun checkActive(turnId: String) = Unit

                override fun isCancelled(turnId: String) = cancelled
            },
            AgentLoopEvents {
                check(!failEvents) { "presentation failure" }
                events += it
            },
            object : Clock {
                override fun now() = Instant.ofEpochMilli(1000)
            },
            { "local-${++ids}" },
            retryBackoff = retryBackoff,
            beforeModelStream = guard,
            observations = observations,
        )
}
