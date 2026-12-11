package com.hilex.core.agent

import com.hilex.core.agent.ContextCompactionPlan
import com.hilex.core.agent.LocalToolCallBatch
import com.hilex.core.agent.ModelStreamState
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.agent.PromptSnapshot
import com.hilex.core.agent.RequestBudgetDiagnostics
import com.hilex.core.agent.ResponseInputBoundary
import com.hilex.core.agent.RunControlConfig
import com.hilex.core.agent.ToolLoopProgress
import com.hilex.core.agent.TurnBudgetTracker
import com.hilex.core.agent.TurnContextAssembler
import com.hilex.core.agent.TurnContextRequest
import com.hilex.core.agent.TurnLoopResult
import com.hilex.core.agent.TurnMessageDraft
import com.hilex.core.agent.TurnTerminalCheckpoint
import com.hilex.core.model.Clock
import com.hilex.core.model.CompactManifestCodec
import com.hilex.core.model.MessageRefEntry
import com.hilex.core.model.ModelErrorCode
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelFailureDiagnostic
import com.hilex.core.model.ModelRequest
import com.hilex.core.model.RunLogScope
import com.hilex.core.model.RunObservationSink
import com.hilex.core.model.TurnState
import com.hilex.core.model.observe
import com.hilex.provider.api.WireExchangeObservation
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive

/** The sole model/tool loop, runnable with protocol-neutral providers and no Android or Room. */
@Suppress("LongParameterList") // Independent narrow ports preserve the existing single-owner domains.
class AgentLoop(
    private val runtimeAccounting: AgentLoopAccounting,
    private val provenance: RequestProvenanceStore,
    private val models: AgentModelAccess,
    private val contextAssembler: TurnContextAssembler,
    private val toolExecutor: AgentToolGateway,
    private val toolMessages: ToolMessageMaterializer,
    private val goalBudget: GoalModelBudget,
    private val compactionCycles: ContextCompactionCycles,
    private val execution: LoopExecutionControl,
    private val events: AgentLoopEvents,
    private val clock: Clock,
    private val idGenerator: () -> String,
    private val monotonicClock: () -> Long = System::nanoTime,
    private val retryBackoff: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    private val observations: RunObservationSink = RunObservationSink.NONE,
    private val beforeModelStream: (
        suspend (String, String, com.hilex.provider.api.ProviderDescriptor, ModelRequest) -> Unit
    )? = null,
) {
    enum class Entry { INITIAL, BACKFILL }

    /**
     * The multi-step tool loop (roadmap HXA-037; doc 11 sections 3/5): model step →
     * (bounded-parallel) tool round → results settled IN CALL SEQUENCE → persisted
     * (`model-visible ⇔ persisted`) → back-filled into the next model request → repeat
     * until the model stops calling tools, a step fails, the user stops, or the turn's
     * tool-round budget is exhausted (fail closed).
     *
     * Every model step gets its own `model_calls` row; every tool call gets its durable
     * outcome through the dispatcher (cancel/recovery invariants — doc 11 section 7).
     * One loop retains the budget tracker across compaction, tool batches and user steering.
     */
    @Suppress("ReturnCount", "LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
    suspend fun runToolLoop(
        sessionId: String,
        coordinator: AgentTurnJournal,
        providerId: String,
        retryTurnId: String?,
        control: RunControlConfig,
        entry: Entry = Entry.INITIAL,
        inputDelivery: AgentInputBoundary? = null,
    ): TurnLoopResult {
        val turnId = coordinator.id
        val runtimeRecord = runtimeAccounting.restore(turnId, providerId, control)
        var context =
            when (entry) {
                Entry.INITIAL -> contextAssembler.build(sessionId, turnId, retryTurnId, control)
                Entry.BACKFILL -> contextAssembler.buildBackfill(sessionId, turnId, retryTurnId, control)
            }
        runtimeRecord?.let { require(context.model == it.modelId) { "Turn runtime model drift" } }
        val provider =
            try {
                models.modelProviderFor(providerId, context.model, runtimeRecord?.providerSnapshot)
            } catch (_: ProviderBindingChangedException) {
                return configurationChanged(coordinator)
            }
        var manualCommandPending = ContextCommands.parseCompact(context.messages.lastOrNull()) != null
        var compactionRound = compactionCycles.create(sessionId, turnId, providerId, context)
        var toolRounds = runtimeRecord?.admittedToolRounds ?: 0
        var finalResponsePending = false
        var previousSummary: RunLogScope? = null
        var modelRetries = 0
        var recoveryStartedNanos: Long? = null
        val budgetTracker =
            runtimeRecord?.let {
                TurnBudgetTracker.restore(
                    control.budgets,
                    consumedModelCalls = it.consumedModelCalls,
                    consumedTokens = it.consumedTokens,
                )
            } ?: TurnBudgetTracker(control.budgets)
        val contextSettings = models.contextSettings(providerId, context.model)
        val window = contextSettings.window
        while (true) {
            execution.checkActive(turnId)
            if (execution.isCancelled(turnId)) {
                return TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.CANCELLED, null))
            }
            if (!manualCommandPending && (inputDelivery?.appendBeforeRequest(sessionId, turnId) == true)) {
                toolExecutor.resetLoopProgress(turnId)
                context = contextAssembler.buildBackfill(sessionId, turnId, retryTurnId, control)
            }
            if (finalResponsePending) context = context.copy(tools = emptyList())
            val prepared = compactionRound.prepare(context)
            context = prepared.context
            val budgetRequest =
                RequestBudgetDiagnostics.request(
                    context,
                    control.budgets,
                    window,
                    budgetTracker,
                    compactionRound.admissionInput(context),
                    contextSettings.windowSource,
                )
            coordinator.recordBudgetRequest(budgetRequest, prepared.plan != null)
            prepared.failure?.let {
                coordinator.recordDiagnostic(
                    "budget.result",
                    RequestBudgetDiagnostics.result(it.errorCode, null, budgetTracker),
                )
                return TurnLoopResult.Terminal(it.forReview(context))
            }
            val compaction = prepared.plan
            val admission =
                ModelLoopAdmission.prepare(
                    requireNotNull(prepared.request),
                    turnId,
                    coordinator.snapshot().modelCallId,
                    budgetTracker,
                    goalBudget,
                    summary = compaction != null,
                )
            admission.failure?.let {
                coordinator.recordDiagnostic(
                    "budget.result",
                    RequestBudgetDiagnostics.result(it.errorCode, null, budgetTracker),
                )
                return TurnLoopResult.Terminal(it.forReview(context))
            }
            val request = requireNotNull(admission.request)
            runtimeAccounting.checkpointModelAdmission(turnId, budgetTracker)
            coordinator.recordDiagnostic(
                "budget.admitted",
                RequestBudgetDiagnostics.admitted(
                    request,
                    compaction != null,
                ),
            )
            coordinator.recordDiagnostic("tools.cost", RequestBudgetDiagnostics.tools(request))
            // The per-request prompt record commits inside collectModelStream, before the wire call.
            val manifestJson =
                createRequestManifest(
                    coordinator.snapshot().modelCallId,
                    context,
                    compaction,
                    request,
                    turnId,
                )
            context.workspaceBinding?.let {
                provenance.recordWorkspace(coordinator.snapshot().modelCallId, it)
            }
            if (compaction == null && context.jobObservationRefs.isNotEmpty()) {
                coordinator.recordDiagnostic(
                    "context.job_observations",
                    kotlinx.serialization.json
                        .JsonArray(
                            context.jobObservationRefs.map {
                                JsonPrimitive(it)
                            },
                        ).toString(),
                )
            }
            beforeModelStream?.invoke(turnId, coordinator.snapshot().modelCallId, provider.descriptor, request)
            val attemptScope =
                RunLogScope(
                    sessionId,
                    turnId,
                    coordinator.snapshot().modelCallId,
                    attempt =
                        prepared.summaryAttempt ?: (modelRetries + 1),
                )
            if ((prepared.summaryAttempt ?: 0) > 1) {
                previousSummary?.let { prior ->
                    observations.observe(
                        prior,
                        "model.retry_scheduled",
                        kotlinx.serialization.json.buildJsonObject {
                            put("nextModelCallId", JsonPrimitive(attemptScope.modelCallId))
                            put("summary", JsonPrimitive(true))
                        },
                    )
                }
            }
            previousSummary = attemptScope.takeIf { compaction != null }
            val acc =
                collectModelStream(
                    coordinator,
                    provider,
                    request,
                    compaction == null,
                    if (compaction == null) context.prompt else summaryPromptSnapshot(request),
                    sessionId,
                    if (compaction == null) context.sourceMessageIds else emptySet(),
                    manifestJson,
                    inputDelivery,
                    attemptScope,
                )
            val decision = acc.terminal(execution.isCancelled(turnId))
            val accountingFailure = admission.finish(acc)
            runtimeAccounting.checkpointTokens(turnId, budgetTracker)
            coordinator.recordDiagnostic(
                "budget.result",
                RequestBudgetDiagnostics.result(accountingFailure?.errorCode ?: decision.errorCode, acc, budgetTracker),
            )
            if (accountingFailure != null && compaction == null && decision.state != TurnState.CANCELLED) {
                return TurnLoopResult.Terminal(accountingFailure.forReview(context))
            }
            val summaryDecision =
                if (decision.state == TurnState.CANCELLED || decision.errorCode == ModelStreamState.REFUSAL) {
                    decision
                } else {
                    accountingFailure ?: decision
                }
            val recoveryElapsed =
                recoveryStartedNanos?.let { (System.nanoTime() - it).coerceAtLeast(0) / 1_000_000 } ?: 0
            val mayRetry =
                (!acc.receiving && ModelRecoveryPolicy.beforeAccountDispatch(acc)) ||
                    (provider.allowsInferenceRetry && !request.nativeWebSearch)
            val recovery =
                ModelRecoveryPolicy.decide(
                    mayRetry,
                    modelRetries,
                    acc,
                    requestEligible = compaction == null && !context.responseReview,
                )
            val retryDelay = recovery.delayMillis
            if (decision.state == TurnState.FAILED) {
                coordinator.recordDiagnostic(
                    ModelFailureDiagnostics.TYPE,
                    ModelFailureDiagnostics.record(
                        decision.errorCode,
                        acc,
                        recovery,
                    ),
                )
            }
            if (retryDelay != null && decision.state == TurnState.FAILED) {
                if (recoveryStartedNanos == null) recoveryStartedNanos = System.nanoTime()
                val nextModelCallId = idGenerator()
                coordinator.retryModelStream(nextModelCallId)
                observations.observe(
                    attemptScope,
                    "model.retry_scheduled",
                    kotlinx.serialization.json.buildJsonObject {
                        put("elapsedMillis", JsonPrimitive(recoveryElapsed))
                        put("delayMillis", JsonPrimitive(retryDelay))
                        put("nextModelCallId", JsonPrimitive(nextModelCallId))
                    },
                )
                if (recovery.reason == ModelRecoveryPolicy.Reason.PARTIAL_REPLACEMENT_PLANNED) {
                    events.emit(AgentLoopEvent.TextChanged(turnId, nextModelCallId, ""))
                }
                modelRetries += 1
                retryBackoff(retryDelay)
                continue
            }
            // A summary interposed during re-admission does not buy another ordinary inference retry.
            if (compaction == null && decision.state == TurnState.COMPLETED) {
                modelRetries = 0
                recoveryStartedNanos = null
            }
            if (finalResponsePending && compaction == null) {
                if (decision.state != TurnState.COMPLETED) return TurnLoopResult.Terminal(decision)
                if (!acc.completed || acc.text.isBlank() || acc.finishedToolCalls.isNotEmpty()) {
                    return TurnLoopResult.Terminal(ModelStreamTerminal(TurnState.FAILED, "TOOL_LOOP_NO_PROGRESS"))
                }
                finishResponseOrReturn(sessionId, coordinator, decision, inputDelivery)?.let {
                    return TurnLoopResult.Terminal(it)
                }
                // Steering was accepted at the response boundary. Rebuild for the new input.
                finalResponsePending = false
                toolExecutor.resetLoopProgress(turnId)
                context = contextAssembler.buildBackfill(sessionId, turnId, retryTurnId, control)
            } else if (compaction != null) {
                val finished =
                    compactionRound
                        .finish(
                            compaction,
                            acc,
                            summaryDecision,
                            coordinator,
                            idGenerator(),
                        )
                if (finished != null) {
                    if (finished.state != TurnState.COMPLETED) return TurnLoopResult.Terminal(finished)
                    finishResponseOrReturn(sessionId, coordinator, finished, inputDelivery)?.let {
                        return TurnLoopResult.Terminal(it)
                    }
                    context = contextAssembler.buildBackfill(sessionId, turnId, retryTurnId, control)
                    manualCommandPending = ContextCommands.parseCompact(context.messages.lastOrNull()) != null
                    // The explicit compaction command has finished; the accepted user input is
                    // an ordinary request in this same Turn, retaining its budget tracker.
                    compactionRound = compactionCycles.create(sessionId, turnId, providerId, context)
                }
                events.emit(AgentLoopEvent.Refresh)
                context = contextAssembler.rebuild(sessionId, turnId, retryTurnId, control, context)
            } else {
                if (decision.state != TurnState.COMPLETED) return TurnLoopResult.Terminal(decision.forReview(context))
                if (context.responseReview && invalidReviewCalls(acc, request.tools, context)) {
                    return TurnLoopResult.Terminal(
                        ModelStreamTerminal(TurnState.COMPLETED, null, "RESPONSE_REVIEW_TOOL_INVALID"),
                    )
                }
                compactionRound.observe(context, acc.inputTokens)
                when (
                    val round =
                        runToolRound(
                            sessionId,
                            coordinator,
                            acc,
                            toolRounds,
                            control,
                            context.directory,
                            request,
                        )
                ) {
                    is ToolRoundContinued -> {
                        toolRounds = round.toolRounds
                        context = contextAssembler.buildBackfill(sessionId, turnId, retryTurnId, control)
                    }

                    is ToolRoundReviewRequired -> {
                        return TurnLoopResult.ParkedForReview(round.callIds)
                    }

                    is ToolRoundNoProgress -> {
                        finalResponsePending = !context.responseReview
                        context = contextAssembler.buildBackfill(sessionId, turnId, retryTurnId, control)
                    }

                    else -> {
                        val eligible = !context.responseReview && acc.text.isNotBlank() && toolRounds > 0
                        val opened = eligible && inputDelivery?.openResponseReview(request.tools) == true
                        if (!opened) {
                            finishResponseOrReturn(sessionId, coordinator, decision, inputDelivery)?.let {
                                return TurnLoopResult.Terminal(it)
                            }
                        }
                        context = contextAssembler.buildBackfill(sessionId, turnId, retryTurnId, control)
                    }
                }
            }
        }
    }

    private fun invalidReviewCalls(
        acc: ModelStreamState,
        tools: List<com.hilex.core.model.ModelToolSchema>,
        context: TurnContextRequest,
    ): Boolean {
        if (acc.finishedToolCalls.isEmpty()) return false
        val call = acc.finishedToolCalls.singleOrNull()
        return call == null || tools.none { it.name.value == call.name } ||
            !matchesReviewArguments(
                call.name,
                call.arguments,
                context.reviewDocumentPath,
                context.reviewListedDocuments,
            )
    }

    private suspend fun finishResponseOrReturn(
        sessionId: String,
        coordinator: AgentTurnJournal,
        decision: ModelStreamTerminal,
        inputDelivery: AgentInputBoundary?,
    ): ModelStreamTerminal? =
        if (inputDelivery == null) {
            decision
        } else {
            when (inputDelivery.finishResponse(sessionId, coordinator.id)) {
                ResponseInputBoundary.CANCELLED -> {
                    ModelStreamTerminal(TurnState.CANCELLED, null)
                }

                ResponseInputBoundary.TERMINAL -> {
                    decision.copy(state = coordinator.snapshot().phase)
                }

                else -> {
                    events.emit(AgentLoopEvent.Refresh)
                    null
                }
            }
        }

    private suspend fun createRequestManifest(
        modelCallId: String,
        context: TurnContextRequest,
        compaction: ContextCompactionPlan?,
        request: ModelRequest,
        turnId: String,
    ): String {
        val manifest =
            if (compaction == null) {
                val inputIds: List<String> =
                    if (context.sourceMessageIds.isNotEmpty()) {
                        provenance.inputIds(turnId, context.sourceMessageIds)
                    } else {
                        emptyList()
                    }
                CompactManifestCodec.bounded(
                    callId = modelCallId,
                    timestamp = clock.now().toEpochMilli(),
                    checkpoint = context.checkpoint,
                    messages = context.messageRefs,
                    inputIds = inputIds,
                    tools =
                        com.hilex.core.model
                            .ModelToolBindings(request.tools)
                            .entries,
                )
            } else {
                CompactManifestCodec.bounded(
                    callId = modelCallId,
                    timestamp = clock.now().toEpochMilli(),
                    checkpoint = compaction.coveredThrough,
                    messages =
                        request.messages.mapIndexed { idx, msg ->
                            MessageRefEntry(
                                messageId = "summary-msg-$idx",
                                roleCode = MessageRefEntry.fromModelRole(msg.role),
                            )
                        },
                    inputIds = emptyList(),
                )
            }
        return CompactManifestCodec.encodeCompact(manifest)
    }

    private suspend fun configurationChanged(coordinator: AgentTurnJournal): TurnLoopResult.Terminal {
        val state = coordinator.currentStream()
        state.apply(
            ModelEvent.Error(
                ModelErrorCode.PROTOCOL,
                false,
                ModelFailureDiagnostic(
                    ModelFailureDiagnostic.Stage.CONFIGURATION,
                    ModelFailureDiagnostic.Reason.INVALID_CONFIGURATION,
                    adapterRetryable = false,
                ),
            ),
        )
        val outcome = state.terminal(execution.isCancelled(coordinator.id))
        coordinator.recordDiagnostic(
            ModelFailureDiagnostics.TYPE,
            ModelFailureDiagnostics.record(outcome.errorCode, state, ModelRecoveryPolicy.decide(false, 0, state)),
        )
        return TurnLoopResult.Terminal(outcome)
    }

    @Suppress("LongParameterList")
    private suspend fun collectModelStream(
        coordinator: AgentTurnJournal,
        provider: com.hilex.provider.api.ModelProvider,
        request: ModelRequest,
        publishText: Boolean = true,
        prompt: PromptSnapshot? = null,
        sessionId: String,
        sourceMessageIds: Set<String>,
        manifestJson: String? = null,
        inputDelivery: AgentInputBoundary?,
        attemptScope: RunLogScope,
    ): ModelStreamState {
        // Per-request prompt record (research doc section 4.4): commits to THIS model-call row
        // plus its audit event before the wire call; summary calls carry no record.
        coordinator.recordPromptSnapshot(prompt, !publishText)
        val deliveries = ToolDeliveryManifest(manifestJson, coordinator::recordRequestManifest)
        deliveries.compiled(request)
        val acc = coordinator.beginModelStream(compacting = !publishText)
        execution.checkActive(coordinator.id)
        if (publishText) {
            coordinator.recordInputRequestStarted(sourceMessageIds)
            inputDelivery?.requestStarting(
                sessionId,
                coordinator.id,
                coordinator.snapshot().modelCallId,
                sourceMessageIds,
            )
        }
        kotlinx.coroutines.withContext(
            com.hilex.core.agent
                .LocalModelCallContext(coordinator.id, coordinator.snapshot().modelCallId),
        ) {
            val observation = ModelRequestObservation(monotonicClock)
            observations.collectAttempt(attemptScope, acc, observation, summary = !publishText) {
                val context = WireExchangeObservation(attemptScope, observations) + deliveries.observer
                provider.stream(request).flowOn(context).collect {
                    execution.checkActive(coordinator.id)
                    val update = acc.apply(it)
                    observation.event(it, update.textChanged)
                    if (publishText && update.textChanged) {
                        events.emit(
                            AgentLoopEvent.TextChanged(
                                coordinator.id,
                                requireNotNull(attemptScope.modelCallId),
                                acc.text,
                            ),
                        )
                    }
                }
            }
        }
        return acc
    }

    /** The one tool round of [runToolLoop]: continued, budget-limited, or none (no finished calls). */
    private sealed class ToolRoundResult

    private class ToolRoundContinued(
        val toolRounds: Int,
    ) : ToolRoundResult()

    private class ToolRoundNoProgress : ToolRoundResult()

    private class ToolRoundReviewRequired(
        val callIds: List<String>,
    ) : ToolRoundResult()

    /**
     * Runs ONE tool round when the decision is COMPLETED with finished tool calls: closes
     * the model step's row, persists the assistant's tool-call step, runs the batch
     * (bounded parallel execution, deterministic call-order settlement), persists the
     * results in the SAME call sequence, and opens the next model step's row.
     * null when there is no finished call to run (the model's final answer).
     */
    @Suppress("ReturnCount") // one early return per guard (no finished call / budget limit)
    private suspend fun runToolRound(
        sessionId: String,
        coordinator: AgentTurnJournal,
        acc: ModelStreamState,
        toolRounds: Int,
        control: RunControlConfig,
        directory: com.hilex.core.workspace.FileScopePath?,
        request: ModelRequest,
    ): ToolRoundResult? {
        val turnId = coordinator.id
        val calls = acc.finishedToolCalls
        if (calls.isEmpty()) return null
        runtimeAccounting.checkpointToolRound(turnId, toolRounds)
        val localBatch =
            LocalToolCallBatch(toolExecutor.prepareModelCalls(calls, directory, request, sessionId), idGenerator)
        coordinator.beginToolBatch(localBatch.calls.map { it.callId })
        coordinator.commitModelToolStep(toolMessages.assistantToolStepJson(localBatch))
        // Publish confirmed request usage before potentially long-running tools begin.
        events.emit(AgentLoopEvent.Refresh)
        val settled =
            toolExecutor.executeBatch(
                com.hilex.core.agent
                    .ToolBatchRequest(sessionId, turnId, localBatch.calls, control, coordinator.snapshot().modelCallId),
                com.hilex.core.agent
                    .ToolBatchObserver(coordinator::settleBatchCall),
            )
        check(
            settled.calls.map { it.callId } == localBatch.calls.map { it.callId },
        ) { "TOOL_BATCH_RESULT_IDENTITY_MISMATCH" }
        if (settled.requiresReview && !settled.inspectInCurrentTurn) {
            return ToolRoundReviewRequired(settled.reviewCallIds)
        }
        val progress = toolExecutor.loopProgress(turnId)
        val nextCallId = idGenerator()
        coordinator.openNextModelCall(
            listOfNotNull(toolMessages.progressDraft(progress)) +
                settled.calls.map {
                    toolMessages.toolResultDraft(
                        it.copy(callId = localBatch.wireId(it.callId), resultReference = "$turnId/${it.callId}"),
                    )
                },
            nextCallId,
            settled.reviewCallIds,
        )
        // Publish the committed model round before context backfill or a slow first response.
        events.emit(AgentLoopEvent.Refresh)
        if (progress == ToolLoopProgress.Decision.STOP) return ToolRoundNoProgress()
        return ToolRoundContinued(toolRounds + 1)
    }
}

private fun ModelStreamTerminal.forReview(context: TurnContextRequest): ModelStreamTerminal =
    if (context.responseReview && state == TurnState.FAILED) {
        ModelStreamTerminal(TurnState.COMPLETED, null, errorCode ?: "RESPONSE_REVIEW_FAILED")
    } else {
        this
    }
