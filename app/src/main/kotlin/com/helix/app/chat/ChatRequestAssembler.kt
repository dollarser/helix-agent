package com.helix.app.chat

import com.helix.app.agent.ChatHistoryBuilder
import com.helix.app.agent.ContextCompaction
import com.helix.app.agent.RecoveryContextPolicy
import com.helix.app.application.context.PromptContentContributions
import com.helix.app.application.context.SystemPromptContext
import com.helix.app.application.context.SystemPromptRequest
import com.helix.app.application.tools.FileToolArguments
import com.helix.app.application.tools.SkillReadArguments
import com.helix.app.application.tools.ToolModelSchemaProjection
import com.helix.app.goal.GoalLifecycleService
import com.helix.app.goal.GoalLifecycleTools
import com.helix.app.infrastructure.agent.AutomaticRecoveryPolicy
import com.helix.app.infrastructure.agent.activeResponseReview
import com.helix.app.infrastructure.chat.AttachmentStagingSupport
import com.helix.app.infrastructure.chat.ImageReferenceVerifier
import com.helix.app.infrastructure.prompt.StoredSystemPromptFactsProvider
import com.helix.app.infrastructure.prompt.packagedPromptTemplates
import com.helix.app.provider.ProviderService
import com.helix.app.search.NativeWebSearchAdmission
import com.helix.app.skills.directSkillToolNames
import com.helix.app.tool.ToolPipeline
import com.helix.core.agent.ContextCheckpoint
import com.helix.core.agent.ModePolicy
import com.helix.core.agent.PromptSection
import com.helix.core.agent.PromptSnapshot
import com.helix.core.agent.RunControlConfig
import com.helix.core.agent.ToolModeProfile
import com.helix.core.agent.TurnContextAssembler
import com.helix.core.agent.TurnContextRequest
import com.helix.core.model.AgentMode
import com.helix.core.model.ModelMessage
import com.helix.core.model.ModelRequest
import com.helix.core.model.ModelRole
import com.helix.core.model.ModelToolSchema
import com.helix.core.model.ReasoningEffort
import com.helix.core.model.VisionLimits
import com.helix.core.model.hasRequestBoundary
import com.helix.core.storage.HelixStorage
import com.helix.extensions.plugin.contentContributions
import com.helix.extensions.plugin.preferredTools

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
    private val projectInstructionsReader: (com.helix.core.workspace.FileScopePath) -> String = { "" },
    private val memory: com.helix.app.memory.MemoryService? = null,
    private val toolVisionConsent: com.helix.app.vision.ToolVisionConsent =
        com.helix.app.vision
            .ToolVisionConsent(
                storage.interactionReceipts,
                com.helix.core.model
                    .SystemClock(),
            ),
    private val nativeWebSearchEnabled: () -> Boolean = { false },
    private val profile: () -> com.helix.core.model.SafetyProfile = { com.helix.core.model.SafetyProfile.STANDARD },
) : TurnContextAssembler {
    private val imageVerifier = ImageReferenceVerifier(storage, attachmentStaging)

    // The one production system-prompt assembly (cross-mode, HX2-04): environment sections for
    // this session's directory/mode plus the Goal sections on an active goal turn. Its
    // [PromptSnapshot] rides every built request so the request's records carry the section
    // list + fingerprint (research doc section 4.4).
    private val systemPrompt = SystemPromptContext(packagedPromptTemplates)
    private val systemPromptFacts = StoredSystemPromptFactsProvider(storage, projectInstructionsReader, memory)

    private fun com.helix.core.storage.entity.SessionWorkspaceEntity.snapshot() =
        com.helix.core.agent
            .WorkspaceBindingSnapshot(sessionId, workspaceId, relativePath, revision)

    // AgentLoop port (HX2-02): the loop-facing names of the two plain request paths.
    override suspend fun build(
        sessionId: String,
        turnId: String,
        retryTurnId: String?,
        control: RunControlConfig,
    ): TurnContextRequest = buildRequest(sessionId, turnId, retryTurnId, control)

    override suspend fun buildBackfill(
        sessionId: String,
        turnId: String,
        retryTurnId: String?,
        control: RunControlConfig,
    ): TurnContextRequest = buildBackfillRequest(sessionId, turnId, control, retryTurnId)

    /** Read-only repair preflight; the ordinary send path still performs its full admission. */
    suspend fun contextFits(
        sessionId: String,
        control: RunControlConfig,
        prompt: String,
    ): Boolean =
        try {
            contextFitsChecked(sessionId, control, prompt)
        } catch (_: com.helix.core.agent.ContextCapacityException) {
            false
        }

    private suspend fun contextFitsChecked(
        sessionId: String,
        control: RunControlConfig,
        prompt: String,
    ): Boolean {
        val config = providerService.storedConfig(sessionProviderId(sessionId))
        val model = storage.sessions.resolve(sessionId).modelId ?: config.model
        val binding = storage.workspaces.binding(sessionId)
        val directory =
            binding?.let {
                com.helix.core.workspace
                    .FileScopePath(it.workspaceId, it.relativePath)
            }
                ?: FileToolArguments.directory(
                    attachmentStaging.workspaceScopeId,
                    storage.sessions.resolve(sessionId).directoryRef,
                )
        val (tools, contents) = requestSurface(sessionId, null, control)
        val system =
            SystemPromptRequest(
                sessionId = sessionId,
                turnId = null,
                directory = directory,
                mode = control.mode,
                toolNames = tools.map { it.name.value }.toSet(),
            ).let { request ->
                systemPrompt.build(request, systemPromptFacts.collect(request), contents)
            }
        val request =
            TurnContextRequest(
                model,
                persistedHistory(sessionId, null, null, system).messages,
                tools,
                control.budgets.maxOutputTokens,
                com.helix.core.model.ReasoningEffort.OFF,
                system,
                directory = directory,
                workspaceBinding = binding?.snapshot(),
            )
        val settings = providerService.contextSettings(config.id, model)
        val bounded =
            request.copy(
                messages = request.messages + ModelMessage(ModelRole.USER, prompt),
                maxOutputTokens = minOf(request.maxOutputTokens, settings.window / 4),
            )
        val projected =
            com.helix.core.agent.ContextCompiler
                .projectContent(bounded, settings)
        return com.helix.core.agent.ContextCapacity.failure(
            projected.messages.size,
            projected.inputTokens(),
            projected.maxOutputTokens,
            com.helix.provider.api.ProviderCapabilities.MAX_CONTEXT_BOUND,
            settings.window,
        ) == null
    }

    /**
     * Builds the model request from PERSISTED rows: the session's
     * user/assistant history (ChatHistoryBuilder) — for a retry, the retried
     * turn's own assistant rows are excluded but its user message is kept, so
     * the request ends with the same USER message the user is retrying.
     */
    suspend fun buildRequest(
        sessionId: String,
        turnId: String,
        retryTurnId: String?,
        control: RunControlConfig,
    ): TurnContextRequest {
        val binding = storage.workspaces.binding(sessionId)
        val directory =
            binding?.let {
                com.helix.core.workspace
                    .FileScopePath(it.workspaceId, it.relativePath)
            }
                ?: FileToolArguments.directory(
                    attachmentStaging.workspaceScopeId,
                    storage.sessions.resolve(sessionId).directoryRef,
                )
        val target = modelTarget(sessionId, turnId)
        val config = providerService.storedConfig(target.first)
        val model = target.second ?: config.model
        val searchNames =
            NativeWebSearchAdmission.directNames(
                model,
                config,
                nativeWebSearchEnabled(),
                providerService.builtInModels::declaresNativeSearch,
            )
        val (tools, contents) = requestSurface(sessionId, turnId, control, searchNames)
        val system =
            SystemPromptRequest(
                sessionId = sessionId,
                turnId = turnId,
                directory = directory,
                mode = control.mode,
                toolNames = tools.map { it.name.value }.toSet(),
            ).let { request ->
                systemPrompt.build(request, systemPromptFacts.collect(request), contents)
            }
        val history = persistedHistory(sessionId, turnId, retryTurnId, system)
        require(history.messages.lastOrNull()?.role == ModelRole.USER) {
            "the request must end with the user message"
        }
        return TurnContextRequest(
            model = model,
            messages = history.messages,
            tools = tools,
            maxOutputTokens = control.budgets.maxOutputTokens,
            reasoning =
                providerService.resolveReasoning(
                    config.id,
                    model,
                    control.reasoning,
                ),
            prompt = system,
            directory = directory,
            workspaceBinding = binding?.snapshot(),
        ).let { bindHistory(NativeWebSearchAdmission.apply(it, searchNames), history) }
            .let { JobObservationContext(storage, toolPipeline).include(it, sessionId, turnId, control, profile()) }
    }

    /**
     * The next model request of a tool loop (roadmap HXA-037 back-fill): the FULL
     * persisted history, which now ends with the just-settled TOOL result rows —
     * `model-visible ⇔ persisted`: every message the model sees was persisted FIRST
     * (doc 11 section 4: no model-visible input without a persisted event).
     */
    suspend fun buildBackfillRequest(
        sessionId: String,
        turnId: String,
        control: RunControlConfig,
        retryTurnId: String? = null,
    ): TurnContextRequest {
        val binding = storage.workspaces.binding(sessionId)
        val directory =
            binding?.let {
                com.helix.core.workspace
                    .FileScopePath(it.workspaceId, it.relativePath)
            }
                ?: FileToolArguments.directory(
                    attachmentStaging.workspaceScopeId,
                    storage.sessions.resolve(sessionId).directoryRef,
                )
        val target = modelTarget(sessionId, turnId)
        val config = providerService.storedConfig(target.first)
        val model = target.second ?: config.model
        val searchNames =
            NativeWebSearchAdmission.directNames(
                model,
                config,
                nativeWebSearchEnabled(),
                providerService.builtInModels::declaresNativeSearch,
            )
        val (tools, contents) = requestSurface(sessionId, turnId, control, searchNames)
        val system =
            SystemPromptRequest(
                sessionId = sessionId,
                turnId = turnId,
                directory = directory,
                mode = control.mode,
                toolNames = tools.map { it.name.value }.toSet(),
            ).let { request ->
                systemPrompt.build(request, systemPromptFacts.collect(request), contents)
            }
        val history = persistedHistory(sessionId, turnId, retryTurnId, system, continuation = true)
        require(history.messages.hasRequestBoundary()) {
            "a continuation must end with settled tool results, a user input or an answer review"
        }
        return TurnContextRequest(
            model = model,
            messages = history.messages,
            tools = tools,
            maxOutputTokens = control.budgets.maxOutputTokens,
            reasoning =
                providerService.resolveReasoning(
                    config.id,
                    model,
                    control.reasoning,
                ),
            prompt = system,
            directory = directory,
            workspaceBinding = binding?.snapshot(),
        ).let { bindHistory(NativeWebSearchAdmission.apply(it, searchNames), history) }
            .let { JobObservationContext(storage, toolPipeline).include(it, sessionId, turnId, control, profile()) }
    }

    override suspend fun rebuild(
        sessionId: String,
        turnId: String,
        retryTurnId: String?,
        control: RunControlConfig,
        previous: TurnContextRequest,
    ): TurnContextRequest =
        if (previous.responseReview || previous.messages.lastOrNull()?.role == ModelRole.TOOL) {
            buildBackfillRequest(sessionId, turnId, control, retryTurnId)
        } else {
            buildRequest(sessionId, turnId, retryTurnId, control)
        }

    /** All content consumes the same actually admitted tool snapshot, never another Registry. */
    private fun requestSurface(
        sessionId: String,
        turnId: String?,
        control: RunControlConfig,
        directSearchNames: Set<String> = emptySet(),
    ): Pair<List<ModelToolSchema>, List<PromptSection>> {
        val turn = turnId?.let(storage.turns::resolve)
        require(turn == null || turn.sessionId == sessionId)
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
                GoalLifecycleTools.directNames(
                    boundRun = binding != null && storage.goalRuns.resolve(binding.runId).endedAt == null,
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
            )
        val tools =
            modelTools(
                sessionId,
                control,
                turn?.let(AutomaticRecoveryPolicy::isInspection) == true,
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
        skillSelectors: Map<String, com.helix.extensions.skills.SkillKey>,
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
                    ToolModeProfile(it.operationClass)
                }.filter {
                    it.name.value !in
                        (com.helix.app.memory.MemoryTools.reads + com.helix.app.memory.MemoryTools.writes) ||
                        memory?.enabled == true
                }.filter {
                    !recoveryOnly || it.operationClass == com.helix.core.model.ToolOperationClass.READ_ONLY
                }.filter {
                    it.name.value !in GoalLifecycleTools.names ||
                        control.mode != AgentMode.PLAN
                }
        return toolPipeline.mcpDiscovery
            .visible(
                sessionId,
                admitted,
                ModelToolExposureOrder.defaultNames(preferred, directNames),
            )
            // Recheck the shared disable predicate and native registration before schema projection.
            // Discovery uses the same exposure gate; execution still resolves its own authority.
            .filter(toolPipeline.modelAvailability(sessionId))
            .filter {
                it.name.value !in
                    (com.helix.app.memory.MemoryTools.reads + com.helix.app.memory.MemoryTools.writes) ||
                    memory?.enabled == true
            }.filter { !recoveryOnly || it.operationClass == com.helix.core.model.ToolOperationClass.READ_ONLY }
            .filter {
                it.name.value !in GoalLifecycleTools.names || control.mode != AgentMode.PLAN
            }.let {
                ModelToolExposureOrder.prioritize(
                    it,
                    preferred = preferred,
                )
            }.map { descriptor ->
                ToolModelSchemaProjection.project(descriptor, skillSelectors).copy(
                    bindingRef = bindings.single { it.descriptor == descriptor }.ref,
                )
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
        val messageRefs: List<com.helix.core.model.MessageRefEntry> = emptyList(),
        val checkpoint: Long? = null,
        val snapshot: com.helix.core.agent.ContextSourceSnapshot? = null,
        val reviewKind: String? = null,
        val reviewToolAvailable: Boolean = false,
    )

    private fun bindHistory(
        request: TurnContextRequest,
        history: History,
    ): TurnContextRequest =
        request.copy(
            sourceMessageIds = history.messageIds,
            messageRefs = history.messageRefs,
            checkpoint = history.checkpoint,
            historySnapshot = history.snapshot,
            responseReview = history.reviewKind != null,
            reviewArguments =
                history.reviewKind?.substringAfter('|')?.let {
                    kotlinx.serialization.json.Json
                        .parseToJsonElement(it) as kotlinx.serialization.json.JsonObject
                },
            nativeWebSearch = request.nativeWebSearch && history.reviewKind == null,
            tools =
                if (history.reviewKind == null) {
                    request.tools
                } else {
                    request.tools.filter {
                        history.reviewToolAvailable && it.bindingRef?.let { binding ->
                            val key = ChatHistoryBuilder.REVIEW_PREFIX + binding.owner + "." + it.name.value
                            key == history.reviewKind.substringBefore('|')
                        } == true
                    }
                },
        )

    private suspend fun persistedHistory(
        sessionId: String,
        currentTurnId: String?,
        retryTurnId: String?,
        system: PromptSnapshot,
        continuation: Boolean = false,
    ): History {
        val snapshot =
            com.helix.app.agent.ContextHistory
                .load(storage, sessionId)
        val checkpoint = snapshot.checkpoint
        val predecessorId = currentTurnId?.let { storage.turns.resolve(it).recoveryFromTurnId }
        val turnRows = currentTurnId?.takeIf { continuation }?.let(storage.messages::byTurn).orEmpty()
        val review = activeResponseReview(turnRows)
        val filtered = snapshot.copy(rows = reviewHistoryRows(snapshot.rows, review?.id))
        val historyRows = historyRows(filtered, retryTurnId, currentTurnId.takeIf { continuation }, predecessorId)
        val messages = ChatHistoryBuilder.toModelMessagesStrict(historyRows)
        // USER rows that produce a message: non-blank content (the builder's own rule) — the
        // count must match the history's USER messages exactly, or the pairing would attach an
        // image to the wrong message and we fail closed instead.
        val userRows =
            historyRows.filter { row ->
                row.role == ModelRole.USER.name && row.messageId != null && !row.content.isNullOrBlank()
            }
        val target = modelTarget(sessionId, currentTurnId)
        val config = providerService.storedConfig(target.first)
        val model = target.second ?: config.model
        val userImages =
            restoreUserImages(
                messages,
                userRows,
                setOfNotNull(currentTurnId, retryTurnId),
                { providerService.capabilitiesFor(config.id, model)?.vision == true },
                imageVerifier::verifiedImagesFor,
            )
        val restored =
            ToolVisualFeedback(storage, providerService, toolVisionConsent).restore(
                ToolVisualFeedback.Target(sessionId, currentTurnId, config, target.second ?: config.model),
                userImages,
                historyRows,
                responseReview = review != null,
                imagesFor = imageVerifier::imageReferencesFor,
            )
        val selected = selectHistoryMessages(system, sessionId, predecessorId, checkpoint, restored)
        return History(
            messages = selected,
            reviewKind = review?.kind,
            reviewToolAvailable =
                review != null && reviewSaveAvailable(storage, review, turnRows),
            messageIds = userRows.mapNotNull { it.messageId }.toSet(),
            messageRefs = toMessageRefs(historyRows),
            checkpoint = checkpoint?.coveredThrough,
            snapshot = canonicalSnapshot(filtered, currentTurnId, predecessorId),
        )
    }

    private fun historyRows(
        snapshot: com.helix.app.agent.ContextHistory.Snapshot,
        retryTurnId: String?,
        continuationTurnId: String?,
        predecessorId: String?,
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
        return RecoveryContextPolicy.modelHistoryRows(
            ChatHistoryBuilder.rowsForTurn(rows, retryTurnId, continuationTurnId),
            predecessorId,
        )
    }

    private fun canonicalSnapshot(
        snapshot: com.helix.app.agent.ContextHistory.Snapshot,
        currentTurnId: String?,
        predecessorId: String?,
    ): com.helix.core.agent.ContextSourceSnapshot? =
        currentTurnId?.let {
            com.helix.core.agent.ContextSourceSnapshot(
                com.helix.app.agent.ContextHistoryMapping.rows(storage, snapshot.rows) {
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
    ): List<com.helix.core.model.MessageRefEntry> =
        historyRows.mapNotNull { row ->
            val id = row.messageId ?: return@mapNotNull null
            val role =
                when (row.role.uppercase()) {
                    "USER" -> com.helix.core.model.MessageRefEntry.ROLE_USER
                    "ASSISTANT" -> com.helix.core.model.MessageRefEntry.ROLE_ASSISTANT
                    "TOOL" -> com.helix.core.model.MessageRefEntry.ROLE_TOOL
                    "SYSTEM" -> com.helix.core.model.MessageRefEntry.ROLE_SYSTEM
                    else -> return@mapNotNull null
                }
            com.helix.core.model
                .MessageRefEntry(id, role)
        }

    /** Future Session defaults never retarget an already-admitted model/tool loop. */
    private fun modelTarget(
        sessionId: String,
        turnId: String?,
    ): Pair<String, String?> {
        val runtime = turnId?.let(storage.turnRuntimeRecords::find)
        if (runtime != null) {
            require(storage.turns.resolve(runtime.turnId).sessionId == sessionId)
            return runtime.providerId to runtime.modelId
        }
        val session = storage.sessions.resolve(sessionId)
        return requireNotNull(session.providerId) to session.modelId
    }

    private fun sessionProviderId(sessionId: String): String =
        requireNotNull(storage.sessions.resolve(sessionId).providerId) {
            "session has no provider"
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
    rows: List<com.helix.core.storage.entity.MessageEntity>,
    activeMarkerId: String?,
): List<com.helix.core.storage.entity.MessageEntity> =
    rows.filterNot { it.kind.startsWith(ChatHistoryBuilder.REVIEW_PREFIX) && it.id != activeMarkerId }
