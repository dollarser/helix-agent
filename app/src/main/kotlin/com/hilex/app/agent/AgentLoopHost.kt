package com.hilex.app.agent

import com.hilex.app.R
import com.hilex.app.infrastructure.agent.TurnRuntimeAccounting
import com.hilex.app.provider.ProviderService
import com.hilex.core.agent.AgentLoop
import com.hilex.core.agent.AgentLoopEvent
import com.hilex.core.agent.AgentLoopEvents
import com.hilex.core.agent.AgentModelAccess
import com.hilex.core.agent.AgentToolGateway
import com.hilex.core.agent.ContextCommands
import com.hilex.core.agent.ContextCompactionCycles
import com.hilex.core.agent.LoopExecutionControl
import com.hilex.core.agent.LoopNotice
import com.hilex.core.agent.LoopNotices
import com.hilex.core.agent.RunControlConfig
import com.hilex.core.agent.ToolMessageMaterializer
import com.hilex.core.agent.TurnContextAssembler
import com.hilex.core.agent.TurnLoopResult
import com.hilex.core.agent.runtime.TurnExecutionHandles
import com.hilex.core.agent.runtime.TurnExecutionRequest
import com.hilex.core.agent.runtime.TurnLoopRunner
import com.hilex.core.agent.turn.TurnRoundCoordinator
import com.hilex.core.model.Clock
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.storage.HelixStorage
import com.hilex.extensions.plugin.responseReviews
import com.hilex.provider.api.ProviderDescriptor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Android composition and Goal-time ownership only; the sole model/tool loop lives in Core. */
@Suppress("LongParameterList") // Existing application dependencies are wired once into narrow Core ports.
internal class AgentLoopHost(
    private val storage: HelixStorage,
    providerService: ProviderService,
    contextAssembler: TurnContextAssembler,
    toolExecutor: AgentToolGateway,
    toolMessages: ToolMessageMaterializer,
    private val clock: Clock,
    private val idGenerator: () -> String,
    private val liveHandles: TurnExecutionHandles,
    strings: (Int, Array<out Any>) -> String,
    refreshScreen: () -> Unit,
    onTextChanged: (String, String) -> Unit,
    private val plugins: com.hilex.extensions.plugin.PluginRegistry? = null,
    private val inputDelivery: TurnInputDelivery? = null,
    private val beforeModelStream: (suspend (String, String, ProviderDescriptor, ModelRequest) -> Unit)? = null,
) : TurnLoopRunner {
    override suspend fun run(request: TurnExecutionRequest): TurnLoopResult =
        runWithGoalTime(request.coordinator.id) {
            runToolLoop(
                request.sessionId,
                request.coordinator,
                request.providerId,
                request.retryTurnId,
                request.control,
                request.entry,
            )
        }

    private val core =
        AgentLoop(
            runtimeAccounting = TurnRuntimeAccounting(storage),
            provenance = RoomRequestProvenance(storage),
            beforeModelStream = beforeModelStream,
            observations = com.hilex.app.diagnostics.runObservationSink,
            models =
                object : AgentModelAccess {
                    override suspend fun modelProviderFor(
                        providerId: String,
                        model: String,
                        providerSnapshot: String?,
                    ) = providerService.modelProviderFor(providerId, model, providerSnapshot)

                    override suspend fun contextSettings(
                        providerId: String,
                        model: String,
                    ) = providerService.contextSettings(providerId, model)
                },
            contextAssembler = contextAssembler,
            toolExecutor = toolExecutor,
            toolMessages = toolMessages,
            goalBudget = GoalModelCallBudget(storage, clock),
            compactionCycles =
                ContextCompactionCycles { session, turn, provider, context ->
                    contextCompactionRound(
                        storage,
                        session,
                        turn,
                        providerService.contextSettings(provider, context.model),
                        ContextCommands.parseCompact(context.messages.lastOrNull()) != null,
                        providerService.resolveReasoning(provider, context.model, ReasoningEffort.LOW),
                    )
                },
            execution =
                object : LoopExecutionControl {
                    override fun checkActive(turnId: String) {
                        liveHandles.goalTime(turnId)?.checkActive()
                    }

                    override fun isCancelled(turnId: String) = liveHandles.cancelSignal(turnId)?.isCancelled() == true
                },
            notices =
                LoopNotices { notice ->
                    strings(
                        when (notice) {
                            LoopNotice.COMPACTED -> R.string.context_compacted
                            LoopNotice.COMPACTION_UNCHANGED -> R.string.context_compaction_unchanged
                        },
                        emptyArray(),
                    )
                },
            events =
                AgentLoopEvents { event ->
                    when (event) {
                        AgentLoopEvent.Refresh -> refreshScreen()
                        is AgentLoopEvent.TextChanged -> onTextChanged(event.turnId, event.text)
                    }
                },
            clock = clock,
            idGenerator = idGenerator,
            monotonicClock = android.os.SystemClock::elapsedRealtimeNanos,
        )

    suspend fun runToolLoop(
        sessionId: String,
        coordinator: TurnRoundCoordinator,
        providerId: String,
        retryTurnId: String?,
        control: RunControlConfig,
        entry: AgentLoop.Entry = AgentLoop.Entry.INITIAL,
    ): TurnLoopResult {
        require(coordinator.terminalCheckpoint().sessionId == sessionId) { "LOOP_SESSION_MISMATCH" }
        return core.runToolLoop(
            sessionId,
            coordinator,
            providerId,
            retryTurnId,
            control,
            entry,
            inputDelivery?.let {
                TurnInputBoundaryAdapter(
                    sessionId,
                    coordinator,
                    it,
                    idGenerator,
                ) { exposed -> pluginReviewNotice(storage, plugins, sessionId, coordinator.id, exposed) }
            },
        )
    }

    suspend fun runWithGoalTime(
        turnId: String,
        block: suspend () -> TurnLoopResult,
    ): TurnLoopResult {
        val binding = storage.goalTurnBindings.byTurn(turnId) ?: return block()
        val timer = GoalTimeBudget(storage, clock, binding.runId)
        liveHandles.installGoalTime(turnId, timer)
        try {
            return timer.run(
                onExpiry = { requireNotNull(liveHandles.cancelSignal(turnId)) { "TURN_NOT_LIVE: $turnId" }.cancel() },
                completionWins = { it is TurnLoopResult.ParkedForReview },
                block = block,
            )
        } finally {
            liveHandles.clearGoalTime(turnId, timer)
        }
    }
}

private fun pluginReviewNotice(
    storage: HelixStorage,
    plugins: com.hilex.extensions.plugin.PluginRegistry?,
    sessionId: String,
    turnId: String,
    exposed: List<com.hilex.core.model.ModelToolSchema>,
): com.hilex.core.agent.TurnMessageDraft? {
    val reviews = plugins?.responseReviews(sessionId).orEmpty()
    return reviews.firstNotNullOfOrNull { (owner, review) ->
        if (owner != WorkflowReviewTarget.owner) return@firstNotNullOfOrNull null
        val names = exposed.mapNotNull { reviewEvidenceBinding(it, owner) }.toMap()
        val manifests = mutableMapOf<Pair<String, String>, Set<String>>()
        val turnCalls =
            storage.toolCalls.listByTurn(turnId).filter { call ->
                val model = call.modelCallId ?: return@filter false
                val source = names[call.name] ?: return@filter false
                call.name in
                    manifests.getOrPut(model to source) {
                        exposedOwnerNames(storage.modelCalls.resolve(model).requestManifest, source)
                    }
            }
        val facts =
            turnCalls.map { call ->
                val result = storage.toolResults.byToolCall(call.id)
                com.hilex.extensions.plugin.PluginReviewCall(
                    call.name,
                    call.state == "COMPLETED" && result?.status == "SUCCEEDED",
                    call.argsJson,
                ) {
                    result?.let(storage.toolResults::readContent)
                }
            }
        review.reviewInstructions(sessionId, facts)?.let { offer ->
            val target =
                WorkflowReviewTarget.create(
                    offer.documentPath,
                    offer.tools.filterTo(mutableSetOf()) {
                        names[it] == WorkflowReviewTarget.builtIn
                    },
                ) ?: return@let null
            com.hilex.core.agent.TurnMessageDraft(
                com.hilex.core.model.ModelRole.SYSTEM,
                target.kind(names.filterValues { it == WorkflowReviewTarget.builtIn }.keys),
                offer.instructions,
            )
        }
    }
}

private fun reviewEvidenceBinding(
    schema: com.hilex.core.model.ModelToolSchema,
    owner: String,
): Pair<String, String>? {
    val binding = schema.bindingRef ?: return null
    val name = schema.name.value
    val fileTool = binding.owner == WorkflowReviewTarget.builtIn && name in WorkflowReviewTarget.evidenceTools
    return (name to binding.owner).takeIf { binding.name == schema.name && (binding.owner == owner || fileTool) }
}

/** CompactManifestCodec stores exposed name, canonical name, version, hash, owner, revision and incarnation. */
private fun exposedOwnerNames(
    manifest: String?,
    owner: String,
): Set<String> {
    val bindings = manifest?.let { Json.parseToJsonElement(it).jsonObject["tools"] as? JsonArray } ?: return emptySet()
    return bindings
        .mapNotNull { item ->
            val fields = item as? JsonArray ?: return@mapNotNull null
            fields
                .getOrNull(1)
                ?.jsonPrimitive
                ?.content
                ?.takeIf {
                    fields.getOrNull(0)?.jsonPrimitive?.content == it &&
                        fields.getOrNull(4)?.jsonPrimitive?.content == owner
                }
        }.toSet()
}
