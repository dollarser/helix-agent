package com.hilex.app.chat

import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.agent.ContextCompaction
import com.hilex.app.agent.ContextPressure
import com.hilex.app.agent.RecoveryContextPolicy
import com.hilex.app.agent.WorkflowReviewTarget
import com.hilex.app.application.context.PromptContentContributions
import com.hilex.app.application.context.SystemPromptContext
import com.hilex.app.application.context.SystemPromptRequest
import com.hilex.app.application.tools.FileToolArguments
import com.hilex.app.application.tools.SkillReadArguments
import com.hilex.app.application.tools.ToolModelSchemaProjection
import com.hilex.app.goal.GoalLifecycleService
import com.hilex.app.goal.GoalLifecycleTools
import com.hilex.app.infrastructure.agent.AutomaticRecoveryPolicy
import com.hilex.app.infrastructure.agent.activeResponseReview
import com.hilex.app.infrastructure.agent.recoveryInspectionPromptIds
import com.hilex.app.infrastructure.chat.AttachmentStagingSupport
import com.hilex.app.infrastructure.chat.ImageReferenceVerifier
import com.hilex.app.infrastructure.prompt.StoredSystemPromptFactsProvider
import com.hilex.app.infrastructure.prompt.packagedPromptTemplates
import com.hilex.app.provider.ProviderService
import com.hilex.app.search.NativeWebSearchAdmission
import com.hilex.app.skills.directSkillToolNames
import com.hilex.app.tool.ToolPipeline
import com.hilex.core.agent.ContextCapacity
import com.hilex.core.agent.ContextCheckpoint
import com.hilex.core.agent.ModePolicy
import com.hilex.core.agent.PromptSection
import com.hilex.core.agent.PromptSnapshot
import com.hilex.core.agent.RunControlConfig
import com.hilex.core.agent.ToolModeProfile
import com.hilex.core.agent.TurnContextAssembler
import com.hilex.core.agent.TurnContextRequest
import com.hilex.core.model.AgentMode
import com.hilex.core.model.ModelMessage
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ModelToolSchema
import com.hilex.core.model.VisionLimits
import com.hilex.core.model.hasRequestBoundary
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.entity.SessionWorkspaceEntity
import com.hilex.core.storage.mapping.StoredGoal
import com.hilex.core.workspace.FileScopePath
import com.hilex.extensions.plugin.PluginContentContribution
import com.hilex.extensions.plugin.contentContributions
import com.hilex.extensions.plugin.preferredTools
import com.hilex.extensions.plugin.responseReviews

/**
 * The single context-construction system (HX2-03; the doc section 34 ContextEngine entry):
 * this assembler (request build + compaction admission) + [ChatHistoryBuilder] (persisted rows
 * to model messages) + [ContextCompaction] (the only trim mechanism). The dormant first-version
 * core ContextBuilder was retired as the parallel "architecture" context system (doc section
 * 9.1); its source/trust domain remains design input for the tiered upgrade (doc section 12).
 * Reads current persisted facts for each request; owns no live Turn or approval state. Also the
 * agent loop's [TurnContextAssembler] port (HX2-02): every model request the loop builds flows
 * through here.
 */
@Suppress("TooManyFunctions") // one builder per request path + the model-exposure deny filter
internal class ChatRequestAssembler(
    private val storage: HelixStorage,
    private val providerService: ProviderService,
    private val toolPipeline: ToolPipeline,
    private val attachmentStaging: AttachmentStagingSupport,
    /** Resolves authorized workspace instructions for every request, including non-goal turns. */
    private val projectInstructionsReader: (com.hilex.core.workspace.FileScopePath) -> String = { "" },
    private val memory: com.hilex.app.memory.MemoryService? = null,
    private val toolVisionConsent: com.hilex.app.vision.ToolVisionConsent =
        com.hilex.app.vision
            .ToolVisionConsent(
                storage.interactionReceipts,
                com.hilex.core.model
                    .SystemClock(),
                permitsImageDelivery = { image, recipient ->
                    com.hilex.app.vision
                        .allowsToolImageDisclosure(storage, image, recipient)
                },
            ),
    private val nativeWebSearchEnabled: () -> Boolean = { false },
    private val profile: () -> com.hilex.core.model.SafetyProfile = { com.hilex.core.model.SafetyProfile.STANDARD },
) : TurnContextAssembler {
    private val imageVerifier = ImageReferenceVerifier(storage, attachmentStaging)

    // The one production system-prompt assembly (cross-mode, HX2-04): environment sections for
    // this session's directory/mode plus the Goal sections on an active goal turn. Its
    // [PromptSnapshot] rides every built request so the request's records carry the section
    // list + fingerprint (research doc section 4.4).
    private val systemPrompt = SystemPromptContext(packagedPromptTemplates)
    private val systemPromptFacts = StoredSystemPromptFactsProvider(storage, projectInstructionsReader, memory)

    private fun SessionWorkspaceEntity.snapshot() =
        com.hilex.core.agent
            .WorkspaceBindingSnapshot(sessionId, workspaceId, relativePath, revision)

    // AgentLoop port (HX2-02): the loop-facing names of the two plain request paths.
    override suspend fun build(
        sessionId: String,
        turnId: String,
        retryTurnId: String?,
        control: RunControlConfig,
    ): TurnContextRequest = buildRequest(sessionId, turnId, retryTurnId, control, continuation = false)

    override suspend fun buildBackfill(
        sessionId: String,
        turnId: String,
        retryTurnId: String?,
        control: RunControlConfig,
    ): TurnContextRequest = buildRequest(sessionId, turnId, retryTurnId, control, continuation = true)

    /** Read-only repair preflight; the ordinary send path still performs its full admission. */
    suspend fun contextFits(
        sessionId: String,
        control: RunControlConfig,
        goal: StoredGoal,
    ): Boolean =
        try {
            val target = modelTarget(sessionId, null)
            val request = buildGoalPreview(target, control, goal)
            val settings = providerService.contextSettings(target.config.id, target.model)
            val projected = ContextCapacity.projectRequest(request, settings)
            val floor = ContextPressure.inputFloor(storage, sessionId, null, target.model)
            ContextCapacity.requestFailure(projected, maxOf(projected.inputTokens(), floor), settings.window) == null
        } catch (_: com.hilex.core.agent.ContextCapacityException) {
            false
        }

    internal suspend fun buildGoalPreview(
        target: ToolVisualFeedback.Target,
        control: RunControlConfig,
        goal: StoredGoal,
    ): TurnContextRequest {
        require(target.turnId == null)
        return assemble(target, null, control, continuation = false, previewGoal = goal)
    }

    private suspend fun buildRequest(
        sessionId: String,
        turnId: String,
        retryTurnId: String?,
        control: RunControlConfig,
        continuation: Boolean,
    ): TurnContextRequest = assemble(modelTarget(sessionId, turnId), retryTurnId, control, continuation)

    private suspend fun assemble(
        target: ToolVisualFeedback.Target,
        retryTurnId: String?,
        control: RunControlConfig,
        continuation: Boolean,
        previewGoal: StoredGoal? = null,
    ): TurnContextRequest {
        val sessionId = target.sessionId
        val turnId = target.turnId
        val binding = storage.workspaces.binding(sessionId)
        val directory = requestDirectory(sessionId, binding)
        val searchNames =
            NativeWebSearchAdmission.directNames(
                target.model,
                target.config,
                nativeWebSearchEnabled(),
                providerService.builtInModels::declaresNativeSearch,
            )
        val (tools, contents) = requestSurface(sessionId, turnId, control, searchNames, previewGoal != null)
        val system = requestPrompt(sessionId, turnId, directory, control, tools, contents, previewGoal)
        val history = persistedHistory(target, retryTurnId, system, continuation)
        val messages =
            previewGoal?.let { history.messages + ModelMessage(ModelRole.USER, it.objective) } ?: history.messages
        if (continuation) {
            require(messages.hasRequestBoundary()) {
                "a continuation must end with settled tool results, a user input or an answer review"
            }
        } else {
            require(messages.lastOrNull()?.role == ModelRole.USER) {
                "the request must end with the user message"
            }
        }
        return TurnContextRequest(
            model = target.model,
            messages = messages,
            tools = tools,
            maxOutputTokens = control.budgets.maxOutputTokens,
            reasoning =
                providerService.resolveReasoning(
                    target.config.id,
                    target.model,
                    control.reasoning,
                ),
            prompt = system,
            directory = directory,
            workspaceBinding = binding?.snapshot(),
            readableResultRefs =
                if (tools.any { it.name.value == ToolResultReadTool.NAME }) {
                    messages.mapNotNull { it.toolTextDelivery?.readReference }.distinct().filterTo(mutableSetOf()) {
                        ToolResultReadTool.available(storage, sessionId, it)
                    }
                } else {
                    emptySet()
                },
        ).let { bindHistory(NativeWebSearchAdmission.apply(it, searchNames), history) }
            .let { request ->
                // Job evidence needs an actual Turn identity for its authorization check.
                if (turnId == null) {
                    request
                } else {
                    JobObservationContext(storage, toolPipeline).include(request, sessionId, turnId, control, profile())
                }
            }
    }

    override suspend fun rebuild(
        sessionId: String,
        turnId: String,
        retryTurnId: String?,
        control: RunControlConfig,
        previous: TurnContextRequest,
    ): TurnContextRequest =
        if (previous.responseReview || previous.messages.lastOrNull()?.role == ModelRole.TOOL) {
            buildBackfill(sessionId, turnId, retryTurnId, control)
        } else {
            build(sessionId, turnId, retryTurnId, control)
        }

    private fun requestDirectory(
        sessionId: String,
        binding: SessionWorkspaceEntity?,
    ): FileScopePath =
        binding?.let { FileScopePath(it.workspaceId, it.relativePath) }
            ?: FileToolArguments.directory(
                attachmentStaging.workspaceScopeId,
                storage.sessions.resolve(sessionId).directoryRef,
            )

    private fun requestPrompt(
        sessionId: String,
        turnId: String?,
        directory: FileScopePath,
        control: RunControlConfig,
        tools: List<ModelToolSchema>,
        contents: List<PromptSection>,
        previewGoal: StoredGoal?,
    ): PromptSnapshot {
        val toolNames = tools.map { it.name.value }.toSet()
        val request = SystemPromptRequest(sessionId, turnId, directory, control.mode, toolNames)
        return systemPrompt.build(request, systemPromptFacts.collect(request, previewGoal), contents)
    }

    /** All content consumes the same actually admitted tool snapshot, never another Registry. */
    private fun requestSurface(
        sessionId: String,
        turnId: String?,
        control: RunControlConfig,
        directSearchNames: Set<String>,
        previewBoundGoal: Boolean,
    ): Pair<List<ModelToolSchema>, List<PromptSection>> {
        val turn = turnId?.let(storage.turns::resolve)
        require(turn == null || turn.sessionId == sessionId)
        if (com.hilex.feature.conversation.input.KnowledgeDistillation
                .matches(turn?.clientRequestId)
        ) {
            val names = setOf("knowledge_read")
            val admitted = modelTools(sessionId, control, true, names, emptyMap())
            return admitted.filter { it.name.value in names } to emptyList()
        }
        val snapshot = toolPipeline.pluginPromptContext?.invoke(sessionId, turnId)
        val contributions =
            snapshot?.contributions ?: toolPipeline.skills
                ?.let { toolPipeline.plugins?.contentContributions(it, sessionId, turnId) }
                .orEmpty()
        val goalNames =
            if (control.mode == AgentMode.PLAN) {
                emptySet()
            } else {
                val binding = turn?.takeIf { it.endedAt == null }?.let { storage.goalTurnBindings.byTurn(it.id) }
                val activeBinding = binding != null && storage.goalRuns.resolve(binding.runId).endedAt == null
                GoalLifecycleTools.directNames(
                    boundRun = previewBoundGoal || activeBinding,
                    unfinished = storage.goalControls.hasUnfinished(sessionId, GoalLifecycleService.TERMINAL),
                    goalMode = control.mode == AgentMode.GOAL,
                )
            }
        val skillSelectors =
            SkillReadArguments.selectors(
                snapshot?.readableSkills ?: toolPipeline.skills
                    ?.listForModel(sessionId, turnId)
                    .orEmpty()
                    .filter { it.enabled }
                    .map { it.key },
                contributions.filterIsInstance<PluginContentContribution.ActivatedSkill>().map { it.key }.toSet(),
            )
        val tools =
            modelTools(
                sessionId,
                control,
                turn?.let { AutomaticRecoveryPolicy.requiresReadOnlyTools(storage, it) } == true,
                goalNames + directSkillToolNames(contributions) + directSearchNames,
                skillSelectors,
            )
        return tools to
            PromptContentContributions.sections(
                contributions,
                toolPipeline.mcpDiscovery.catalog(sessionId),
                snapshot?.readiness,
                tools.map { it.name.value }.toSet(),
                skillSelectors,
            )
    }

    private fun modelTools(
        sessionId: String,
        control: RunControlConfig,
        recoveryOnly: Boolean,
        directNames: Set<String>,
        skillSelectors: Map<String, com.hilex.extensions.skills.SkillKey>,
    ): List<ModelToolSchema> {
        val preferred =
            toolPipeline.plugins?.preferredTools(sessionId).orEmpty() +
                storage.sessionHistory.referenceToolNames(sessionId)
        val bindings = toolPipeline.registry.snapshot()
        val latest =
            bindings.map { it.descriptor }.groupBy { it.name }.values.map { versions ->
                versions.maxBy { it.version.value }
            }
        val admitted =
            ModePolicy
                .filterTools(control.mode, latest, control.chatToolsEnabled) {
                    ToolModeProfile(it.discoveryOperationClass)
                }.filter {
                    it.name.value !in
                        (com.hilex.app.memory.MemoryTools.reads + com.hilex.app.memory.MemoryTools.writes) ||
                        memory?.enabled == true
                }.filter {
                    !recoveryOnly || it.operationClass == com.hilex.core.model.ToolOperationClass.READ_ONLY
                }.filter {
                    it.name.value !in GoalLifecycleTools.names ||
                        control.mode != AgentMode.PLAN
                }
        return toolPipeline.mcpDiscovery
            .visible(
                sessionId,
                admitted,
                ModelToolExposureOrder.defaultNames(preferred, directNames),
                skillSelectors,
            )
            // Recheck the shared disable predicate and native registration before schema projection.
            // Discovery uses the same exposure gate; execution still resolves its own authority.
            .filter(toolPipeline.modelAvailability(sessionId))
            .filter {
                it.name.value !in
                    (com.hilex.app.memory.MemoryTools.reads + com.hilex.app.memory.MemoryTools.writes) ||
                    memory?.enabled == true
            }.filter { !recoveryOnly || it.operationClass == com.hilex.core.model.ToolOperationClass.READ_ONLY }
            .filter {
                it.name.value !in GoalLifecycleTools.names || control.mode != AgentMode.PLAN
            }.let {
                ModelToolExposureOrder.prioritize(
                    it,
                    preferred = preferred,
                )
            }.map { descriptor ->
                val schema =
                    ToolModelSchemaProjection.project(descriptor, skillSelectors).copy(
                        bindingRef = bindings.single { it.descriptor == descriptor }.ref,
                    )
                com.hilex.app.automation.AutomationModule.ScreenSchema
                    .project(sessionId, control.mode, schema)
            }
    }

    /**
     * The persisted rows → strict model messages (a malformed tool row fails the turn closed).
     *
     * HXA-055: every USER message's persisted `message_attachments` bindings whose artifact is
     * an image become that message's [ModelMessage.images] — re-verified at EVERY request build
     * (send, retry, tool-loop back-fill, restore): the artifact must still exist, its bytes must
     * hash to the bound SHA-256, and its magic must agree with the registered type. Any miss
     * fails the turn closed (ADR-0014 §4: 「发送、重试、恢复前重验 hash；变化或缺失即失败关闭」).
     * The TOTAL base64 of all images in the request is bounded by
     * [VisionLimits.MAX_TOTAL_BASE64_PER_REQUEST_BYTES] — the strictest provider request-size
     * bound. Current USER input has priority over optional historical pixels.
     */
    private data class History(
        val messages: List<ModelMessage>,
        val messageIds: Set<String>,
        val messageRefs: List<com.hilex.core.model.MessageRefEntry> = emptyList(),
        val checkpoint: Long? = null,
        val snapshot: com.hilex.core.agent.ContextSourceSnapshot? = null,
        val reviewKind: String? = null,
        val reviewTarget: WorkflowReviewTarget? = null,
    )

    private fun bindHistory(
        request: TurnContextRequest,
        history: History,
    ): TurnContextRequest {
        val target = history.reviewTarget
        return request.copy(
            sourceMessageIds = history.messageIds,
            messageRefs = history.messageRefs,
            checkpoint = history.checkpoint,
            historySnapshot = history.snapshot,
            responseReview = history.reviewKind != null,
            reviewDocumentPath = target?.path,
            reviewListedDocuments = target?.listedDocuments.orEmpty(),
            nativeWebSearch = request.nativeWebSearch && history.reviewKind == null,
            tools =
                if (history.reviewKind == null) {
                    request.tools
                } else {
                    request.tools.filter {
                        target != null && it.name.value in target.tools &&
                            it.bindingRef?.owner == WorkflowReviewTarget.builtIn && it.bindingRef?.name == it.name
                    }
                },
        )
    }

    private suspend fun persistedHistory(
        target: ToolVisualFeedback.Target,
        retryTurnId: String?,
        system: PromptSnapshot,
        continuation: Boolean = false,
    ): History {
        val sessionId = target.sessionId
        val currentTurnId = target.turnId
        val snapshot =
            com.hilex.app.agent.ContextHistory
                .load(storage, sessionId)
        val checkpoint = snapshot.checkpoint
        val predecessorId = currentTurnId?.let { storage.turns.resolve(it).recoveryFromTurnId }
        val retrySource = retryTurnId?.let(storage.turns::resolve)?.also { require(it.sessionId == sessionId) }
        val historyPredecessorId =
            RecoveryContextPolicy.historyPredecessorId(predecessorId, retrySource, storage.turns::find)
        val turnRows = currentTurnId?.takeIf { continuation }?.let(storage.messages::byTurn).orEmpty()
        val review = activeResponseReview(turnRows)
        val filtered =
            RecoveryContextPolicy.projectHistory(
                snapshot.copy(rows = reviewHistoryRows(snapshot.rows, review?.id)),
                currentTurnId,
                historyPredecessorId,
                retryTurnId,
                storage.recoveryInspectionPromptIds(snapshot.rows),
            ) { id -> storage.turns.resolve(id).state }
        val historyRows = historyRows(filtered, retryTurnId, currentTurnId.takeIf { continuation })
        val messages = ChatHistoryBuilder.toModelMessagesStrict(historyRows)
        // USER rows that produce a message: non-blank content (the builder's own rule) — the
        // count must match the history's USER messages exactly, or the pairing would attach an
        // image to the wrong message and we fail closed instead.
        val userRows =
            historyRows.filter { row ->
                row.role == ModelRole.USER.name && row.messageId != null && !row.content.isNullOrBlank()
            }
        val userImages =
            restoreUserImages(
                messages,
                userRows,
                setOfNotNull(currentTurnId, retryTurnId),
                { providerService.capabilitiesFor(target.config.id, target.model)?.vision == true },
                imageVerifier::verifiedImagesFor,
            )
        val restored =
            ToolVisualFeedback(storage, providerService, toolVisionConsent).restore(
                target,
                userImages,
                historyRows,
                responseReview = review != null,
                imageFor = { imageVerifier.verifiedImageBinding(it)?.reference },
            )
        val selected = selectHistoryMessages(system, sessionId, historyPredecessorId, checkpoint, restored)
        val reviews = review?.let { toolPipeline.plugins?.responseReviews(sessionId) }.orEmpty()
        val reviewTarget =
            review
                ?.takeIf { reviews.any { it.first == WorkflowReviewTarget.owner } }
                ?.let { availableReviewTarget(storage, it, turnRows) }
        return History(
            messages = selected,
            reviewKind = review?.kind,
            reviewTarget = reviewTarget,
            messageIds = userRows.mapNotNull { it.messageId }.toSet(),
            messageRefs = toMessageRefs(historyRows),
            checkpoint = checkpoint?.coveredThrough,
            snapshot = canonicalSnapshot(filtered, currentTurnId, predecessorId),
        )
    }

    private fun historyRows(
        snapshot: com.hilex.app.agent.ContextHistory.Snapshot,
        retryTurnId: String?,
        continuationTurnId: String?,
    ): List<ChatHistoryBuilder.PersistedRow> {
        val rows =
            snapshot.rows.map { row ->
                ChatHistoryBuilder.PersistedRow(
                    row.turnId,
                    row.role,
                    row.kind,
                    snapshot.contents.getValue(row.id),
                    row.id,
                )
            }
        return ChatHistoryBuilder.rowsForTurn(rows, retryTurnId, continuationTurnId)
    }

    private fun canonicalSnapshot(
        snapshot: com.hilex.app.agent.ContextHistory.Snapshot,
        currentTurnId: String?,
        predecessorId: String?,
    ): com.hilex.core.agent.ContextSourceSnapshot? =
        currentTurnId?.let {
            com.hilex.core.agent.ContextSourceSnapshot(
                com.hilex.app.agent.ContextHistoryMapping.rows(storage, snapshot.rows) {
                    snapshot.contents.getValue(it.id)
                },
                snapshot.checkpoint,
                it,
                predecessorId,
                0,
            )
        }

    private fun selectHistoryMessages(
        system: PromptSnapshot,
        sessionId: String,
        predecessorId: String?,
        checkpoint: ContextCheckpoint?,
        restored: List<ModelMessage>,
    ): List<ModelMessage> {
        val recovery = predecessorId?.let { ModelMessage(ModelRole.SYSTEM, RecoverySummaryBuilder.build(storage, it)) }
        val unresolved =
            RecoverySummaryBuilder.unresolvedEffectWarning(storage, sessionId, predecessorId)?.let {
                ModelMessage(ModelRole.SYSTEM, it)
            }
        val history = orderedChatHistory(restored, checkpoint?.let(ContextCompaction::summaryMessage))
        return system.modelMessages() + listOfNotNull(recovery, unresolved) + history
    }

    private fun toMessageRefs(
        historyRows: List<ChatHistoryBuilder.PersistedRow>,
    ): List<com.hilex.core.model.MessageRefEntry> =
        historyRows.mapNotNull { row ->
            val id = row.messageId ?: return@mapNotNull null
            val role =
                when (row.role.uppercase()) {
                    "USER" -> com.hilex.core.model.MessageRefEntry.ROLE_USER
                    "ASSISTANT" -> com.hilex.core.model.MessageRefEntry.ROLE_ASSISTANT
                    "TOOL" -> com.hilex.core.model.MessageRefEntry.ROLE_TOOL
                    "SYSTEM" -> com.hilex.core.model.MessageRefEntry.ROLE_SYSTEM
                    else -> return@mapNotNull null
                }
            com.hilex.core.model
                .MessageRefEntry(id, role)
        }

    /** Future Session defaults never retarget an already-admitted model/tool loop. */
    private suspend fun modelTarget(
        sessionId: String,
        turnId: String?,
    ): ToolVisualFeedback.Target {
        val runtime = turnId?.let(storage.turnRuntimeRecords::find)
        val (providerId, modelId) =
            if (runtime != null) {
                require(storage.turns.resolve(runtime.turnId).sessionId == sessionId)
                runtime.providerId to runtime.modelId
            } else {
                val session = storage.sessions.resolve(sessionId)
                requireNotNull(session.providerId) { "session has no provider" } to session.modelId
            }
        val config = providerService.storedConfig(providerId)
        return ToolVisualFeedback.Target(sessionId, turnId, config, modelId ?: config.model)
    }
}

/** Reserve the current input (including a retry's original USER row), then fill from newest history. */
internal suspend fun restoreUserImages(
    messages: List<ModelMessage>,
    userRows: List<ChatHistoryBuilder.PersistedRow>,
    currentTurns: Set<String>,
    visionAvailable: suspend () -> Boolean,
    verifiedImagesFor: suspend (String) -> List<ImageReferenceVerifier.ImageBindingFacts>,
): List<ModelMessage> {
    val indices = messages.indices.filter { messages[it].role == ModelRole.USER }
    require(indices.size == userRows.size) { "history USER rows and USER messages diverge — image binding refused" }
    val (current, historical) = userRows.indices.partition { userRows[it].turnId in currentTurns }
    val output = messages.toMutableList()
    var remaining = VisionLimits.MAX_TOTAL_BASE64_PER_REQUEST_BYTES.toLong()
    for (index in current) {
        val images = verifiedImagesFor(requireNotNull(userRows[index].messageId))
        remaining -= images.sumOf { it.base64Bytes }
        require(remaining >= 0) { "Current user images exceed the per-request budget" }
        output[indices[index]] = messages[indices[index]].copy(images = images.map { it.reference })
    }
    var vision: Boolean? = null
    for (index in historical.asReversed()) {
        val images = verifiedImagesFor(requireNotNull(userRows[index].messageId))
        if (images.isEmpty()) continue
        val available = vision ?: visionAvailable().also { vision = it }
        // Keep a prefix so persisted attachment labels still identify each visible image in order.
        val selected =
            buildList {
                for (image in images) {
                    if (!available || image.base64Bytes > remaining) break
                    add(image.reference)
                    remaining -= image.base64Bytes
                }
            }
        output[indices[index]] =
            messages[indices[index]].copy(images = selected, omittedUserImages = images.size - selected.size)
    }
    return output
}

internal fun orderedChatHistory(
    messages: List<ModelMessage>,
    summary: ModelMessage? = null,
): List<ModelMessage> =
    messages.filter { it.leadingSystem } + listOfNotNull(summary) + messages.filterNot { it.leadingSystem }

internal fun reviewHistoryRows(
    rows: List<com.hilex.core.storage.entity.MessageEntity>,
    activeMarkerId: String?,
): List<com.hilex.core.storage.entity.MessageEntity> =
    rows.filterNot { it.kind.startsWith(ChatHistoryBuilder.REVIEW_PREFIX) && it.id != activeMarkerId }
