package com.hilex.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hilex.app.R
import com.hilex.app.approval.SessionPermissionEditService
import com.hilex.app.infrastructure.conversation.conversationModelSources
import com.hilex.app.provider.ProviderService
import com.hilex.app.provider.discoverReasoningOptions
import com.hilex.core.agent.turn.TurnStopSource
import com.hilex.core.model.ProviderProvisioningKind
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.input.InputSkillActivation
import com.hilex.extensions.skills.SkillRepository
import com.hilex.feature.conversation.application.ChatService
import com.hilex.feature.conversation.application.recovery.RecoveryRepairDestination
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import com.hilex.feature.conversation.input.ChatSubmissionReceipt
import com.hilex.feature.conversation.input.ConversationDraftBuffer
import com.hilex.feature.conversation.presentation.ChatScreen
import com.hilex.feature.conversation.presentation.ChatSubmissionErrorMapper
import com.hilex.feature.conversation.presentation.ComposerAvailability
import com.hilex.feature.conversation.presentation.ContinuousVoiceOptions
import com.hilex.feature.conversation.presentation.ConversationIntents
import com.hilex.feature.conversation.presentation.ConversationMenuRow
import com.hilex.feature.conversation.presentation.DisclosureDialog
import com.hilex.feature.conversation.presentation.SessionInputQueuePanel
import com.hilex.feature.conversation.presentation.SessionRenameDialog
import com.hilex.feature.conversation.presentation.VoiceInputActions
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.hilex.feature.conversation.R as ConversationR

/**
 * The chat UI (HXA-028). Two views over the service's observable state:
 * the session list (persisted sessions) and the open conversation
 * (persisted messages + the in-flight turn's [com.hilex.feature.conversation.presentation.TurnUi]).
 *
 * The UI dispatches intents to [ChatService] and observes its StateFlows —
 * it NEVER holds a network Job (doc 02 section 12): the streaming Job lives
 * in the service. Error displays use the service's SAFE labels
 * ([com.hilex.feature.conversation.presentation.TurnUi.errorLabel]) — never a raw exception message
 * (doc 02 section 13). The pre-send egress gate (ADR-0005 / doc 10 section
 * 2.6) surfaces as the [DisclosureDialog] when the service holds a pending
 * disclosure.
 */
@Composable
// Explicit application-service dependencies at the screen boundary.
@Suppress("FunctionName", "LongMethod", "LongParameterList", "CyclomaticComplexMethod")
internal fun AppConversationRoute(
    chatService: ChatService,
    toolVisionConsent: com.hilex.app.vision.ToolVisionConsent,
    dashboard: com.hilex.app.chat.TaskDashboardProjection,
    details: com.hilex.app.infrastructure.conversation.ConversationWorkspaceDetails,
    experts: com.hilex.app.infrastructure.conversation.ConversationExperts,
    providerService: ProviderService,
    privacyDeletionService: com.hilex.app.privacy.PrivacyDeletionService,
    fileManager: com.hilex.app.files.FileManagerService? = null,
    accountEntry: @Composable (() -> Unit) -> Unit = {},
    voiceInput: @Composable (ContinuousVoiceOptions, VoiceInputActions) -> Unit = { _, _ -> },
    knowledge: com.hilex.app.knowledge.KnowledgeReferenceService? = null,
    reader: com.hilex.app.voice.ReadAloudService? = null,
    speechConsent: com.hilex.app.voice.SpeechConsentStore? = null,
    replyAudioSettings: com.hilex.app.voice.ReplyAudioSettings? = null,
    accountIdentity: String = "signed-out",
    accountStatus: com.hilex.app.account.AccountStatus = com.hilex.app.account.AccountStatus.SIGNED_OUT,
    sessionPermissionEdit: SessionPermissionEditService? = null,
    skills: SkillRepository? = null,
    onNavigation: () -> Unit = {},
    onModels: () -> Unit = {},
    onAgentDefaults: () -> Unit = {},
    onPermissions: () -> Unit = {},
    onCreateScheduledTask: ((String) -> Unit)? = null,
    onSessionSettings: () -> Unit = {},
    projects: com.hilex.app.projects.ProjectService? = null,
    projectParent: com.hilex.app.projects.ProjectParentDirectory? = null,
    onOpenWorkingDirectory: ((com.hilex.core.workspace.FileScopePath) -> Unit)? = null,
    onGit: () -> Unit = {},
    onOpenCommandDetail: (String, String) -> Unit = { _, _ -> },
    sessionExport: com.hilex.app.export.SessionExportService? = null,
    sessionAccess: com.hilex.app.session.SessionAccessService? = null,
    sessionCreation: com.hilex.app.session.SessionCreationService? = null,
    connectors: com.hilex.app.plugin.PluginService? = null,
    onManageExperts: () -> Unit = {},
    onExtensions: () -> Unit = {},
    onConfigureModelSource: ((ProviderProvisioningKind) -> Unit)? = null,
    onMobileUseSession: (String) -> Unit = {},
    userQuestions: com.hilex.app.chat.UserQuestionService? = null,
    diagnostics: com.hilex.app.diagnostics.DiagnosticReportService? = null,
    onPluginConfigure: (String, com.hilex.app.plugin.PluginSetupReason?) -> Unit = { _, _ -> onExtensions() },
) {
    val screen by chatService.screen.collectAsStateWithLifecycle()
    ReadAloudLifecycle(reader, screen.openSessionId)
    val speechFrame = visibleReplyFrame(screen)
    ObserveLiveReplyReadAloud(reader, speechFrame)
    val displayExecutions by chatService.displayExecutions.collectAsStateWithLifecycle()
    val runControl by chatService.runControl.collectAsStateWithLifecycle()
    val providerRows by providerService.rows.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val startGlobalDraft = globalDraftAction(chatService)
    val context = LocalContext.current
    var renameId by remember { mutableStateOf<String?>(null) }
    var accessSource by remember { mutableStateOf<com.hilex.feature.conversation.presentation.SessionRowUi?>(null) }
    val sessionId = screen.openSessionId
    var logTurnId by androidx.compose.runtime.key(sessionId) { rememberSaveable { mutableStateOf<String?>(null) } }
    var sessionLogOpen by rememberSaveable(sessionId) { mutableStateOf(false) }
    if (diagnostics != null) {
        if (sessionLogOpen && sessionId != null) {
            SessionLogBrowser(diagnostics, sessionId) { sessionLogOpen = false }
        }
        logTurnId?.let { TurnLogBrowser(diagnostics, it) { logTurnId = null } }
    }
    val boundProvider = screen.selectedModel?.providerId
    LaunchedEffect(sessionId, boundProvider) {
        if (com.hilex.app.provider.BuiltInModel
                .owns(boundProvider.orEmpty())
        ) {
            providerService.refreshBuiltInModels()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (com.hilex.app.provider.BuiltInModel
                .owns(boundProvider.orEmpty())
        ) {
            providerService.refreshBuiltInModels()
        }
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(chatService) {
        val view = chatService.showConversation()
        onPauseOrDispose { view.close() }
    }
    val imageDisclosures by toolVisionConsent.pending.collectAsStateWithLifecycle()
    if (screen.pendingDisclosure == null) {
        imageDisclosures.firstOrNull { it.sessionId == sessionId }?.let { disclosure ->
            DisclosureDialog(
                disclosure.summary,
                onConfirm = { toolVisionConsent.respond(disclosure.id, true) },
                onDismiss = { toolVisionConsent.respond(disclosure.id, false) },
            )
        }
    }
    var artifactsOpen by rememberSaveable(sessionId) { mutableStateOf(false) }
    if (artifactsOpen) {
        ConversationArtifacts(details, fileManager, screen) { artifactsOpen = false }
    }
    var connectorsOpen by rememberSaveable(sessionId) { mutableStateOf(false) }
    var skillsOpen by remember(sessionId) { mutableStateOf(false) }
    var expertOpen by rememberSaveable(sessionId) { mutableStateOf(false) }
    var selectedExpertName by remember(sessionId) { mutableStateOf<String?>(null) }
    var expertLoadFailed by remember(sessionId) { mutableStateOf(false) }
    LaunchedEffect(sessionId, expertOpen) {
        try {
            selectedExpertName = sessionId?.let { experts.loadSessionExpert(it).await()?.displayName }
            expertLoadFailed = false
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            expertLoadFailed = true
        }
    }
    var selectedPluginNames by remember(sessionId) { mutableStateOf(emptyList<com.hilex.app.plugin.PluginName>()) }
    var pluginLoadFailed by remember(sessionId) { mutableStateOf(false) }
    LaunchedEffect(sessionId, connectorsOpen, expertOpen) {
        try {
            selectedPluginNames =
                if (sessionId == null || connectors == null) {
                    emptyList()
                } else {
                    withContext(Dispatchers.IO) {
                        connectors.selectedNames(sessionId)
                    }
                }
            pluginLoadFailed = false
        } catch (
            cancel: kotlinx.coroutines.CancellationException,
        ) {
            throw cancel
        } catch (_: Exception) {
            pluginLoadFailed = true
        }
    }
    var referenceOpen by remember(sessionId) { mutableStateOf(false) }
    var referenceRequest by remember(sessionId) { mutableStateOf(0) }
    var knowledgeOpen by remember(sessionId) { mutableStateOf(false) }
    var permissionRevision by remember(sessionId) { mutableStateOf(0) }
    var permissionMode by remember(sessionId) { mutableStateOf<SessionPermissionMode?>(null) }
    val referenceUnavailableReason = stringResource(ConversationR.string.chat_blocked_reference_unavailable)
    val modelRequiredReason = stringResource(ConversationR.string.chat_model_required_before_send)
    val savedReplyNotice = stringResource(R.string.knowledge_saved_reply)
    val failedReplyNotice = stringResource(R.string.knowledge_reply_failed)
    if (connectorsOpen && sessionId != null && connectors != null) {
        com.hilex.app.connector
            .ConnectorSessionPanel(
                connectors,
                sessionId,
                onPluginConfigure,
                canApply = { chatService.screen.value.openSessionId == sessionId },
            ) { connectorsOpen = false }
    }
    val buffer =
        rememberSaveable(sessionId, saver = ConversationDraftBuffer.saverFor(sessionId ?: "closed-composer")) {
            ConversationDraftBuffer(sessionId ?: "closed-composer")
        }
    val skillComposer =
        remember(skills, sessionId, connectors) {
            if (skills != null && sessionId != null) SkillComposerState(skills, sessionId, connectors) else null
        }
    LaunchedEffect(skillComposer, skillsOpen, connectorsOpen, expertOpen) { skillComposer?.reload() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { scope.launch { skillComposer?.reload() } }
    val skillSuggestions =
        skillComposer
            ?.rows
            .orEmpty()
            .filter {
                it.enabled && it.invocation.userInvocable && it.invocation.unsupportedExecutionFields.isEmpty()
            }.map { row ->
                val (title, description) = skillCatalogPresentation(row)
                com.hilex.feature.conversation.presentation.composer.ComposerSuggestionItem(
                    id = skillSuggestionId(row.key),
                    label = "/${row.key.name}",
                    detail =
                        if (skillComposer?.rows.orEmpty().count { it.key.name == row.key.name } > 1) {
                            "$title · ${row.key.copyLabel()} · $description"
                        } else {
                            "$title · $description"
                        },
                    type = com.hilex.feature.conversation.presentation.composer.ComposerSuggestionType.SKILL,
                    insertText = "",
                )
            }
    val skillLabels =
        buffer.value.skillActivations.associate { activation ->
            "${activation.source}:${activation.name}:${activation.snapshotHash}:${activation.ownerId}" to
                (
                    skillCatalogName(activation.source, activation.name) +
                        if (buffer.value.skillActivations.count { it.name == activation.name } > 1) {
                            " · ${activation.ownerId.ifEmpty { activation.source.lowercase() }}" +
                                " · ${activation.snapshotHash.take(8)}"
                        } else {
                            ""
                        }
                )
        }
    if (skillsOpen && sessionId != null && skills != null) {
        SkillInvocationPanel(
            skills,
            sessionId,
            initial =
                buffer.value.skillActivations.map {
                    com.hilex.extensions.skills.SkillKey(
                        com.hilex.extensions.skills.SkillSource
                            .valueOf(it.source),
                        it.name,
                        it.snapshotHash,
                        it.ownerId,
                    )
                },
            onDismiss = { skillsOpen = false },
            onApply = apply@{ activations ->
                if (chatService.screen.value.openSessionId != sessionId || !buffer.editable ||
                    buffer.sending
                ) {
                    return@apply false
                }
                val distinctNames = activations.distinctBy { it.key.name }.size
                if (activations.size > 4 || distinctNames != activations.size) return@apply false
                buffer.skills(
                    activations.map { activation ->
                        val key = activation.key
                        buffer.value.skillActivations.firstOrNull {
                            it.source == key.source.name && it.name == key.name &&
                                it.snapshotHash == key.snapshotHash && it.ownerId == key.ownerId
                        } ?: InputSkillActivation(
                            key.source.name,
                            key.name,
                            key.snapshotHash,
                            activation.arguments,
                            key.ownerId,
                        )
                    },
                )
                true
            },
            context =
                SkillUseContext(
                    plugins = connectors,
                    configure = onPluginConfigure,
                    canApply = {
                        chatService.screen.value.openSessionId == sessionId && buffer.editable && !buffer.sending
                    },
                ),
        )
    }
    if (expertOpen && sessionId != null) {
        SessionExpertDialog(experts, sessionId, onManage = onManageExperts, plugins = connectors) {
            expertOpen =
                false
        }
    }
    if (referenceOpen && sessionId != null) {
        ConversationReferencePicker(
            chatService = chatService,
            currentSessionId = sessionId,
            selectedSessionId = buffer.value.referenceSourceSessionId,
            onSelect = { row ->
                val request = ++referenceRequest
                referenceOpen = false
                scope.launch {
                    val kind = chatService.referenceKindForSession(sessionId, row.id).await()
                    if (chatService.screen.value.openSessionId != sessionId ||
                        referenceRequest != request
                    ) {
                        return@launch
                    }
                    if (kind != null) {
                        buffer.reference(row.id, kind)
                    } else {
                        chatService.showBlockedReason(referenceUnavailableReason)
                    }
                }
            },
            onDismiss = {
                referenceRequest++
                referenceOpen = false
            },
        )
    }
    var editMessageId by rememberSaveable(sessionId) { mutableStateOf<String?>(null) }
    var inputQueueEpoch by remember(sessionId) { mutableStateOf(0) }
    val reminderGoal by chatService.reminderGoal.collectAsStateWithLifecycle()
    var goalsOpen by remember { mutableStateOf(false) }
    var tasksOpen by remember(sessionId) { mutableStateOf(false) }
    var interruptionResult by rememberSaveable(sessionId) { mutableStateOf<String?>(null) }
    interruptionResult?.let { original ->
        TaskResultDialog(details::taskResult, { dashboard.collectResult(it) }, original, allowCollect = false) {
            interruptionResult =
                null
        }
    }
    var exportSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    exportSessionId?.let { id ->
        if (sessionExport != null) SessionExportDialog(id, sessionExport) { exportSessionId = null }
    }

    fun repairRecovery(
        turnId: String,
        permissions: Boolean,
    ) {
        scope.launch {
            val target =
                if (permissions) {
                    chatService.recoveryGrantPermission(turnId).await()
                } else {
                    chatService.recoveryReconnect(turnId).await()
                }
            if (target?.matches(chatService.screen.value.openSessionId, turnId) == true) {
                when (target.destination) {
                    RecoveryRepairDestination.MODELS -> onModels()
                    RecoveryRepairDestination.PERMISSIONS -> onPermissions()
                }
            }
        }
    }
    if (tasksOpen) {
        BackgroundTaskDialog(chatService, dashboard, details, sessionId = sessionId, onDismiss = {
            tasksOpen =
                false
        })
    }
    LaunchedEffect(sessionId, reminderGoal) { goalsOpen = reminderGoal != null }

    val saveBuffer: suspend () -> Boolean = {
        buffer.persist { request -> chatService.saveComposerDraftAsync(request).await() }
    }
    NavigationLeaveGuard { complete ->
        val target = sessionId
        scope.launch {
            complete(saveBuffer() && chatService.screen.value.openSessionId == target)
        }
    }
    val flushBuffer: () -> Unit = {
        // A lifecycle callback requests a flush; it is not a synchronous durability guarantee.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) { saveBuffer() }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { flushBuffer() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { permissionRevision++ }
    LaunchedEffect(sessionId, permissionRevision, screen.isDraft, sessionPermissionEdit) {
        val id = sessionId
        val edit = sessionPermissionEdit
        permissionMode =
            if (id == null || edit == null) {
                null
            } else {
                withContext(Dispatchers.IO) {
                    if (screen.isDraft) edit.appDefault().mode else (edit.activeConfigFor(id) ?: edit.appDefault()).mode
                }
            }
    }
    DisposableEffect(buffer) { onDispose { flushBuffer() } }
    val acceptOrdinaryReceipt: suspend (ChatSubmissionReceipt) -> Unit = { receipt ->
        referenceRequest++
        if (receipt.submission.revisedMessageId == null) {
            buffer.accepted(receipt, chatService::acknowledgeSubmission, chatService::loadComposerInput)
            inputQueueEpoch += 1
        }
    }

    LaunchedEffect(buffer) {
        if (sessionId == null) return@LaunchedEffect
        if (!buffer.initialize(chatService::loadComposerInput)) return@LaunchedEffect
        val restored =
            buffer.restore {
                val receipt = buffer.acceptedReceiptCandidate?.let { chatService.acceptedComposerReceipt(it) }
                if (receipt != null) {
                    acceptOrdinaryReceipt(receipt)
                }
                if (buffer.saved != null || buffer.value.attachmentIds.isNotEmpty()) {
                    val missing = chatService.restoreDraftAttachments(sessionId, buffer.value.attachmentIds)
                    buffer.restoredAttachments(missing)
                } else {
                    val live = chatService.screen.value
                    if (live.openSessionId == sessionId && live.isDraft && live.pendingAttachments.isNotEmpty()) {
                        chatService.materializeDraftSession(sessionId)
                    }
                    buffer.restoredAttachments(emptyList())
                    buffer.attachments(chatService.currentStagedAttachmentIds(sessionId))
                }
                val shared =
                    chatService.screen.value
                        .takeIf { it.openSessionId == sessionId }
                        ?.shareDraftText
                if (shared != null) {
                    buffer.edit(shared)
                    chatService.consumeShareDraftText()
                }
            }
        if (!restored) buffer.attachmentRestoreFailed()
    }
    LaunchedEffect(
        buffer,
        buffer.ready,
        buffer.saved,
        screen.messages,
        screen.activeTurn?.id,
        screen.pendingDisclosure,
        screen.pendingAttachments,
        buffer.attachmentsReady,
        buffer.sending,
        editMessageId,
    ) {
        if (sessionId == null || !buffer.ready || !buffer.attachmentsReady) return@LaunchedEffect
        val request = buffer.acceptedReceiptCandidate
        val receipt = request?.let { chatService.acceptedComposerReceipt(it) }
        if (receipt != null) {
            acceptOrdinaryReceipt(receipt)
            return@LaunchedEffect
        }
        if (buffer.attachmentsReady && editMessageId == null) {
            buffer.synchronizeAttachments {
                chatService.stagedDraftAttachmentIds(sessionId)
            }
        }
    }
    LaunchedEffect(buffer, buffer.value, buffer.saved, buffer.ready, buffer.sending, editMessageId) {
        if (sessionId == null || editMessageId != null) return@LaunchedEffect
        if (!buffer.ready || buffer.sending || !buffer.dirty) return@LaunchedEffect
        delay(500)
        withContext(NonCancellable) { saveBuffer() }
    }
    LaunchedEffect(sessionId, screen.shareDraftText, buffer.ready) {
        if (buffer.ready) {
            screen.shareDraftText?.let {
                buffer.edit(it)
                chatService.consumeShareDraftText()
            }
        }
    }
    editMessageId?.let { messageId ->
        sessionId?.let { id ->
            MessageEditDialog(chatService, id, messageId, screen) {
                editMessageId = null
            }
        }
    }

    val handleReceipt: suspend (ChatSubmissionReceipt) -> Unit = { receipt ->
        when (val outcome = receipt.outcome) {
            is ChatSubmissionOutcome.Accepted, is ChatSubmissionOutcome.Enqueued -> {
                acceptOrdinaryReceipt(receipt)
            }

            ChatSubmissionOutcome.PendingConfirmation -> {
                Unit
            }

            is ChatSubmissionOutcome.Rejected -> {
                if (chatService.screen.value.openSessionId == receipt.submission.sessionId) {
                    if (outcome.reason == "NO_MODEL_SELECTED") {
                        android.widget.Toast
                            .makeText(
                                context,
                                modelRequiredReason,
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                    } else {
                        ChatSubmissionErrorMapper
                            .mapReason(
                                outcome.reason,
                                context,
                            )?.let(chatService::showBlockedReason)
                    }
                }
            }
        }
    }
    val displayedAttachments = screen.pendingAttachments.map { it.id }
    val displayedModel = screen.selectedModel
    val displayedConfig = providerRows.firstOrNull { it.id == displayedModel?.providerId }?.configuration
    val onSendAction: () -> Unit = {
        val live = chatService.screen.value
        val selected =
            com.hilex.feature.conversation.presentation.hasSelectedConversationModel(
                live.selectedModel?.providerId,
                live.selectedModel?.model,
            )
        val available = buffer.editable && buffer.canSubmit && live.pendingDisclosure == null
        val currentSession = sessionId?.takeIf { it == live.openSessionId }
        if (currentSession != null && available && !selected) {
            android.widget.Toast
                .makeText(context, modelRequiredReason, android.widget.Toast.LENGTH_SHORT)
                .show()
        } else if (currentSession != null && available) {
            // Capture the editor's identity before the first suspension, including attachment selection.
            buffer.attachments(displayedAttachments)
            val steerTarget =
                live.activeTurn
                    ?.takeIf {
                        !it.state.isTerminal && it.state != com.hilex.core.model.TurnState.CANCELLING &&
                            it.state != com.hilex.core.model.TurnState.NEEDS_REVIEW
                    }?.id
            val intent =
                buffer.captureSubmission(
                    chatService.runControl.value.immediateMessages,
                    steerTarget,
                )
            val destination =
                if (displayedAttachments.isNotEmpty() && displayedModel != null &&
                    displayedConfig != null
                ) {
                    com.hilex.app.provider.ProviderTurnSnapshot
                        .encode(displayedConfig, displayedModel.model)
                } else {
                    null
                }
            buffer.sending = true
            scope.launch {
                try {
                    handleReceipt(chatService.sendSubmission(intent, destination).await())
                } finally {
                    buffer.sending = false
                }
            }
        }
    }
    if (knowledgeOpen && knowledge != null && sessionId != null) {
        com.hilex.app.knowledge.KnowledgeReferencePicker(
            knowledge,
            buffer.value.knowledgeReferences,
            onApply = { items ->
                val canEdit = buffer.editable && !buffer.sending && chatService.screen.value.pendingDisclosure == null
                if (chatService.screen.value.openSessionId == sessionId && canEdit) {
                    buffer.knowledgeReferences(items)
                }
                knowledgeOpen = false
            },
            onDismiss = { knowledgeOpen = false },
        )
    }
    val input = buffer.value.text
    val referenceSessions by chatService.sessions.collectAsStateWithLifecycle()
    val referenceUntitled = stringResource(R.string.reference_untitled)
    val referenceLabel =
        buffer.value.referenceSourceSessionId?.let { referenceSessionId ->
            referenceSessions.firstOrNull { it.id == referenceSessionId }?.title?.ifBlank { referenceUntitled }
                ?: referenceUntitled
        }
    val navigationLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle

    fun navigateAfterPreparation(
        prepare: suspend () -> Boolean,
        navigate: () -> Unit,
    ) {
        val completion =
            navigationLifecycle.navigationCompletion {
                chatService.screen.value.openSessionId == sessionId
            }
        scope.launch {
            try {
                if (prepare()) completion.complete(navigate)
            } finally {
                completion.invalidate()
            }
        }
    }
    val navigateAfterSave: (() -> Unit) -> Unit = { navigate -> navigateAfterPreparation(saveBuffer, navigate) }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .imePadding()
                .testTag("screen-sessions"),
        ) {
            if (screen.openSessionId == null) {
                LaunchedEffect(screen.preparingDraft) {
                    // Activity restoration may still be loading the user's selected conversation.
                    // Share its entry point instead of overwriting that target with a new draft.
                    if (!screen.preparingDraft) chatService.restoreConversationLaunchTarget()
                }
            } else {
                val projectPickerAvailable = projects != null && fileManager != null && projectParent != null
                ChatScreen(
                    messageReferenceContent = {
                        com.hilex.app.knowledge.KnowledgeReferenceChips(
                            it.knowledgeReferences,
                        )
                        com.hilex.app.knowledge
                            .KnowledgeDistilledReplyAction(screen, it, chatService)
                    },
                    onViewMetrics = LocalRunMetricsHandler.current,
                    accountEntry = accountEntry,
                    voiceInput = voiceInput,
                    onVoiceCaptureStarted = { reader?.leave() },
                    navigationIsPermanent = LocalNavigationIsPermanent.current,
                    playback = {
                        com.hilex.app.FloatingChatCollapseAction(navigateAfterSave)
                        val frame = speechFrame
                        if (replyAudioSettings != null && speechConsent != null) {
                            AutomaticReplyAudioControl(
                                reader,
                                frame,
                                replyAudioSettings,
                                speechConsent,
                                accountIdentity,
                                accountStatus == com.hilex.app.account.AccountStatus.SIGNED_IN,
                            )
                        }
                    },
                    readAloudAction = { message ->
                        if (reader != null) {
                            ReadAloudAction(
                                message.id,
                                message.content,
                                reader,
                                turnId = message.turnId,
                                consent = speechConsent,
                                accountIdentity = accountIdentity,
                                accountStatus = accountStatus,
                            )
                        }
                    },
                    screen = screen,
                    runControl = runControl,
                    permissionMode = permissionMode,
                    referenceLabel = referenceLabel,
                    expertName = selectedExpertName,
                    pluginNames =
                        selectedPluginNames.map {
                            com.hilex.app.plugin
                                .pluginLabel(it)
                        },
                    hasKnowledgeReferences = buffer.value.knowledgeReferences.isNotEmpty(),
                    knowledgeReferenceContent = {
                        com.hilex.app.knowledge.KnowledgeReferenceChips(
                            buffer.value.knowledgeReferences,
                            knowledge,
                            onChange =
                                if (buffer.editable && !buffer.sending && screen.pendingDisclosure == null) {
                                    { buffer.knowledgeReferences(it) }
                                } else {
                                    null
                                },
                        )
                    },
                    humanControl = { turnId -> HumanControlPanel(chatService, screen, turnId) },
                    input = input,
                    onInput = buffer::edit,
                    skillActivations = buffer.value.skillActivations,
                    skillLabels = skillLabels,
                    skillSuggestions = skillSuggestions,
                    onSkillActivationsChange = { items ->
                        if (buffer.editable && !buffer.sending && screen.pendingDisclosure == null) buffer.skills(items)
                    },
                    onSkillSelect = selectSkill@{ item ->
                        val owner = sessionId ?: return@selectSkill false
                        if (!buffer.editable || buffer.sending ||
                            screen.pendingDisclosure != null
                        ) {
                            return@selectSkill false
                        }
                        val revision = buffer.value.revision
                        val activation = skillComposer?.prepare(item.id) ?: return@selectSkill false
                        val sameDraft =
                            chatService.screen.value.openSessionId == owner && buffer.value.revision == revision
                        val canEdit =
                            buffer.editable && !buffer.sending && chatService.screen.value.pendingDisclosure == null
                        if (!sameDraft || !canEdit) {
                            return@selectSkill false
                        }
                        buffer.selectSkill(activation)
                    },
                    composerAvailability =
                        ComposerAvailability(
                            input = buffer.editable && editMessageId == null,
                            submitting = buffer.sending,
                            attachments = !buffer.sending && screen.pendingDisclosure == null,
                            delivery =
                                buffer.editable && buffer.canSubmit && editMessageId == null &&
                                    screen.pendingDisclosure == null,
                            deliveryReason =
                                when {
                                    !buffer.ready -> {
                                        R.string.composer_restoring
                                    }

                                    buffer.skillNameConflict -> {
                                        ConversationR.string.composer_skill_name_conflict
                                    }

                                    !buffer.attachmentsReady -> {
                                        R.string.composer_restoring_attachments
                                    }

                                    buffer.missingAttachments.isNotEmpty() -> {
                                        R.string.chat_draft_attachment_missing
                                    }

                                    editMessageId != null -> {
                                        R.string.composer_editing_message
                                    }

                                    screen.pendingDisclosure != null -> {
                                        R.string.composer_disclosure_pending
                                    }

                                    else -> {
                                        null
                                    }
                                },
                            modelSelected =
                                com.hilex.feature.conversation.presentation.hasSelectedConversationModel(
                                    screen.selectedModel?.providerId,
                                    screen.selectedModel?.model,
                                ),
                            localCommands = buffer.editable && !buffer.sending && editMessageId == null,
                        ),
                    composerStatus = {
                        if (userQuestions != null && sessionId != null) {
                            PendingUserQuestions(
                                userQuestions,
                                chatService,
                                sessionId,
                                allowDialog =
                                    screen.pendingDisclosure == null &&
                                        imageDisclosures.none { it.sessionId == sessionId },
                            )
                        }
                        sessionId?.let { id ->
                            SessionInputQueuePanel(
                                referenceContent = {
                                    com.hilex.app.knowledge
                                        .KnowledgeReferenceChips(it)
                                },
                                service = chatService,
                                sessionId = id,
                                refreshKey =
                                    listOf(
                                        inputQueueEpoch,
                                        screen.activeTurn?.id,
                                        screen.activeTurn?.state,
                                        screen.messages.size,
                                    ),
                                activeTurnId =
                                    screen.activeTurn
                                        ?.takeIf {
                                            !it.state.isTerminal && it.state !in
                                                setOf(
                                                    com.hilex.core.model.TurnState.CANCELLING,
                                                    com.hilex.core.model.TurnState.NEEDS_REVIEW,
                                                )
                                        }?.id,
                            )
                        }
                    },
                    projectShortcut = {
                        if (screen.isNewConversation && projectPickerAvailable) {
                            com.hilex.app.projects.ui.DraftProjectShortcut(
                                projects,
                                fileManager,
                                projectParent,
                                chatService,
                                screen,
                                enabled = buffer.editable && !buffer.sending && screen.pendingDisclosure == null,
                            )
                        }
                    },
                    composerOptions = {
                        SessionInputDeliverySelector(
                            immediate = runControl.immediateMessages,
                            enabled = buffer.editable && !buffer.sending && screen.pendingDisclosure == null,
                            onSelect = { immediate ->
                                sessionId?.let { chatService.setImmediateMessages(it, immediate) } == true
                            },
                        )
                    },
                    composerFeedback = {
                        if (skillComposer?.failed == true) {
                            Text(stringResource(R.string.skill_support_apply_failed))
                            TextButton(onClick = { scope.launch { skillComposer.reload() } }) {
                                Text(stringResource(R.string.skill_support_retry))
                            }
                        }
                        if (pluginLoadFailed) Text(stringResource(R.string.plugin_selection_load_failed))
                        selectedExpertName?.let { name ->
                            TextButton(
                                onClick = { expertOpen = true },
                                modifier = Modifier.testTag("composer-expert-chip"),
                            ) {
                                Text(stringResource(R.string.expert_current, name))
                            }
                        }
                        if (expertLoadFailed) Text(stringResource(R.string.session_expert_save_failed))
                        if (connectors != null && sessionId != null &&
                            screen.pendingAttachments.any {
                                it.fileName.substringAfterLast('.', "").lowercase() in
                                    setOf("pdf", "docx", "ppt", "pptx")
                            }
                        ) {
                            DocumentPluginPreparation(connectors, sessionId, connectorsOpen) {
                                scope.launch {
                                    if (saveBuffer() && chatService.materializeDraftSession(sessionId) == sessionId &&
                                        chatService.screen.value.openSessionId == sessionId
                                    ) {
                                        connectorsOpen = true
                                    }
                                }
                            }
                        }
                        if (buffer.skillNameConflict) {
                            Text(stringResource(ConversationR.string.composer_skill_name_conflict))
                        }
                        if (buffer.failed) {
                            Text(stringResource(R.string.composer_cache_notice), Modifier.testTag("chat-cache-notice"))
                        }
                        if (buffer.missingAttachments.isNotEmpty()) {
                            Text(stringResource(R.string.chat_draft_attachment_missing))
                            TextButton(onClick = buffer::discardMissingAttachments) {
                                Text(stringResource(R.string.chat_draft_remove_missing))
                            }
                        }
                    },
                    bindableProviders =
                        providerRows.conversationModelSources(
                            screen.selectedModel?.providerId,
                            screen.selectedModel?.model,
                        ),
                    modelSourceGroups = providerService.sourceGroups,
                    artifacts = { closeDetails ->
                        if (onCreateScheduledTask != null && sessionId != null) {
                            ConversationMenuRow(
                                stringResource(R.string.scheduled_new),
                                {
                                    closeDetails()
                                    navigateAfterPreparation({
                                        saveBuffer() && chatService.materializeDraftSession(sessionId) == sessionId
                                    }) { onCreateScheduledTask(sessionId) }
                                },
                                Modifier.testTag("chat-create-scheduled-task"),
                            )
                        }
                        if (diagnostics != null && sessionId != null && !screen.isDraft) {
                            ConversationMenuRow(
                                stringResource(R.string.session_log_current),
                                {
                                    closeDetails()
                                    sessionLogOpen = true
                                },
                                Modifier.testTag("chat-session-log-open"),
                            )
                        }
                        if (fileManager != null) {
                            if (onOpenWorkingDirectory != null && screen.directoryRef != null) {
                                WorkingDirectoryMenuRow(fileManager, requireNotNull(screen.directoryRef)) { path ->
                                    closeDetails()
                                    navigateAfterSave { onOpenWorkingDirectory(path) }
                                }
                            }
                            ConversationMenuRow(
                                stringResource(R.string.chat_artifacts_entry),
                                {
                                    closeDetails()
                                    artifactsOpen = true
                                },
                                Modifier.testTag("chat-artifacts-open"),
                            )
                        }
                    },
                    displayExecution = { turnId ->
                        DisplayExecutionStatus(
                            displayExecutions.firstOrNull {
                                it.sessionId == screen.openSessionId && it.turnId == turnId
                            },
                        )
                    },
                    taskPreparation = {
                        if (connectors != null && sessionId != null) {
                            PhoneTaskPreparation(connectors) {
                                val target = sessionId
                                scope.launch {
                                    if (saveBuffer() && chatService.screen.value.openSessionId == target) {
                                        val materialized = chatService.materializeDraftSession(target) == target
                                        if (materialized && chatService.screen.value.openSessionId == target) {
                                            onMobileUseSession(target)
                                        }
                                    }
                                }
                            }
                        }
                    },
                    intents =
                        ConversationIntents(
                            onRefreshConversation = { scope.launch(Dispatchers.IO) { chatService.refreshScreen() } },
                            onInspectToolResult = details::inspectToolResult,
                            onLoadOlderMessages = chatService::loadOlderMessages,
                            onShowLatestMessages = chatService::showLatestMessages,
                            onFindHistoryMessage = chatService::findHistoryMessage,
                            onNavigation = { navigateAfterSave(onNavigation) },
                            onSettings = { navigateAfterSave(onSessionSettings) },
                            onGit = { navigateAfterSave(onGit) },
                            onConfigureModelSource =
                                onConfigureModelSource?.let { configure ->
                                    { source -> navigateAfterSave { configure(source) } }
                                },
                            onReference = {
                                if (sessionId != null && buffer.editable &&
                                    !buffer.sending
                                ) {
                                    referenceRequest++
                                    referenceOpen = true
                                }
                            },
                            onClearReference = {
                                referenceRequest++
                                buffer.reference(null, null)
                            },
                            onKnowledgeReference =
                                knowledge?.let {
                                    {
                                        if (sessionId != null && buffer.editable && !buffer.sending) {
                                            knowledgeOpen = true
                                        }
                                    }
                                },
                            onExpert = {
                                val id = sessionId
                                if (id != null) {
                                    scope.launch {
                                        if (saveBuffer() && chatService.materializeDraftSession(id) == id &&
                                            chatService.screen.value.openSessionId == id
                                        ) {
                                            expertOpen = true
                                        }
                                    }
                                }
                            },
                            onSkills = {
                                val id = sessionId
                                if (id != null && skills != null) {
                                    scope.launch {
                                        val ready = saveBuffer() && chatService.materializeDraftSession(id) == id
                                        if (ready && chatService.screen.value.openSessionId == id) {
                                            skillsOpen = true
                                        }
                                    }
                                }
                            },
                            onConnectors = {
                                val id = sessionId
                                if (id != null && connectors != null) {
                                    scope.launch {
                                        if (saveBuffer() && chatService.materializeDraftSession(id) == id &&
                                            chatService.screen.value.openSessionId == id
                                        ) {
                                            connectorsOpen = true
                                        }
                                    }
                                }
                            },
                            onManageGoal = { goalsOpen = true },
                            onTasks = { tasksOpen = true },
                            onOpenTurnLog =
                                diagnostics?.let {
                                    { turnId ->
                                        if (chatService.screen.value.openSessionId == sessionId) logTurnId = turnId
                                    }
                                },
                            onOpenTaskResult = { original ->
                                if (chatService.screen.value.openSessionId == sessionId) interruptionResult = original
                            },
                            onNew = {
                                val completion = navigationLifecycle.navigationCompletion()
                                scope.launch {
                                    try {
                                        if (saveBuffer()) startGlobalDraft(sessionId, completion) {}
                                    } finally {
                                        completion.invalidate()
                                    }
                                }
                            },
                            onSessionAccess =
                                sessionAccess?.let {
                                    { accessSource = referenceSessions.firstOrNull { it.id == screen.openSessionId } }
                                },
                            onRename = { renameId = screen.openSessionId },
                            onExport = sessionExport?.let { { exportSessionId = screen.openSessionId } },
                            onSend = onSendAction,
                            onStop = { chatService.stop(source = TurnStopSource.CHAT_STOP) },
                            onStopTurn = { turnId -> chatService.stop(turnId, source = TurnStopSource.CHAT_STOP) },
                            onCompact = chatService::compactContext,
                            onFork = { messageId -> navigateAfterSave { chatService.forkFromMessage(messageId) } },
                            onRegenerateLatest = { messageId -> chatService.regenerateLatestTurn(messageId) },
                            onSaveReply = { messageId ->
                                val target = sessionId
                                if (target != null) {
                                    scope.launch {
                                        val saved = chatService.saveReplyAsNote(target, messageId).await()
                                        val notice =
                                            if (saved) {
                                                savedReplyNotice
                                            } else {
                                                failedReplyNotice
                                            }
                                        android.widget.Toast
                                            .makeText(
                                                context,
                                                notice,
                                                android.widget.Toast.LENGTH_SHORT,
                                            ).show()
                                    }
                                }
                            },
                            onEditMessage = { messageId ->
                                scope.launch {
                                    saveBuffer()
                                    editMessageId = messageId
                                }
                            },
                            onDismissBlocked = { chatService.dismissBlocked() },
                            onApproveApproval = { chatService.approveApproval(it) },
                            onDenyApproval = { chatService.denyApproval(it) },
                            onStageAttachment = { uri ->
                                scope.launch {
                                    buffer.restore {
                                        val materialized =
                                            sessionId != null &&
                                                chatService.materializeDraftSession(sessionId) == sessionId
                                        if (materialized &&
                                            chatService.screen.value.openSessionId == sessionId
                                        ) {
                                            chatService.stageAttachment(uri, sessionId)
                                        }
                                    }
                                }
                            },
                            onRemoveAttachment = { chatService.removePendingAttachment(it) },
                            onPreviewImage = chatService::previewImage,
                            onSelectPermission = { selected ->
                                val id = sessionId
                                val edit = sessionPermissionEdit
                                val matches = id != null && chatService.screen.value.openSessionId == id
                                val materialized =
                                    matches &&
                                        chatService.materializeDraftSession(requireNotNull(id)) == id
                                val stillCurrent = materialized && chatService.screen.value.openSessionId == id
                                if (id == null || edit == null || !stillCurrent) {
                                    false
                                } else {
                                    val actual =
                                        withContext(Dispatchers.IO) {
                                            edit.saveSessionConfig(
                                                id,
                                                com.hilex.core.policy.SessionPermissionConfig
                                                    .of(selected),
                                                System.currentTimeMillis(),
                                            )
                                            checkNotNull(edit.activeConfigFor(id)).mode
                                        }
                                    if (chatService.screen.value.openSessionId == id) {
                                        permissionMode = actual
                                        permissionRevision++
                                    }
                                    actual == selected
                                }
                            },
                            onSaveModel = { provider, model, reasoning ->
                                chatService
                                    .requestSessionModelSelection(
                                        screen.openSessionId,
                                        provider,
                                        model,
                                        reasoning,
                                        screen.modelSelectionSnapshot,
                                    ).await()
                            },
                            onRefreshModels = providerService.builtInModels::refresh,
                            onSetMode = chatService::setMode,
                            onCommandMode = { mode ->
                                sessionId?.let { chatService.setModeFromComposer(it, mode) } ?: false
                            },
                            onDetectReasoning = { provider, model ->
                                providerService.discoverReasoningOptions(provider, model)
                            },
                            onInspectProot = chatService::inspectInterruptedProot,
                            onRecoverProot = chatService::recoverInterruptedProot,
                            onRetryProotAck = chatService::retryProotAcknowledgement,
                            onInspectSubscription = chatService::inspectInterruptedSubscription,
                            onRecoverSubscriptionResult = chatService::recoverInterruptedSubscriptionResult,
                            onRecoveryReconnect = { repairRecovery(it, false) },
                            onRecoveryQueryResult = chatService::recoveryQueryResult,
                            onRecoveryGrantPermission = { repairRecovery(it, true) },
                            onRecoveryContinueGoal = chatService::recoveryContinueGoal,
                            onRecoveryRetry = chatService::recoveryRetryNewCall,
                            onOpenCommandDetail = onOpenCommandDetail,
                        ),
                )
            }
        }
    }

    if (goalsOpen && screen.openSessionId != null) {
        GoalDialog(
            chatService,
            input.trim(),
            onDismiss = {
                goalsOpen = false
                chatService.dismissGoalReminder()
            },
            // Goal continuation has no durable receipt yet. Preserve the composer instead of
            // treating a fire-and-forget action (or a refusal) as successful consumption.
            onContinued = {},
            onSettings = onAgentDefaults,
            selectedGoalId = reminderGoal,
            onDeleteGoal = { id ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    privacyDeletionService.deleteGoal(id)
                }
            },
        )
    }

    accessSource?.let { source ->
        sessionAccess?.let { access ->
            com.hilex.feature.conversation.presentation.SessionAccessDialog(
                source = source,
                targets = referenceSessions,
                load = { access.load(source.id) },
                save = { access.save(source.id, it) },
                loadCreation =
                    sessionCreation?.let { creation ->
                        { kotlinx.coroutines.withContext(Dispatchers.IO) { creation.allowed(source.id) } }
                    },
                saveCreation =
                    sessionCreation?.let { creation ->
                        { allowed ->
                            kotlinx.coroutines.withContext(Dispatchers.IO) { creation.setAllowed(source.id, allowed) }
                        }
                    },
                onDismiss = { accessSource = null },
            )
        }
    }

    renameId?.let { id ->
        SessionRenameDialog(
            screen.sessionTitle,
            onDismiss = { renameId = null },
            onSave = {
                chatService.renameSession(id, it)
                renameId = null
            },
        )
    }

    screen.pendingDisclosure?.let { summary ->
        val pendingSession = sessionId
        val pending = screen.disclosureSubmission
        val queued = screen.disclosureResume
        DisclosureDialog(
            summary = summary,
            onConfirm = {
                if (pending != null) {
                    val ownsOrdinaryComposer = pending.revisedMessageId == null
                    if (ownsOrdinaryComposer) buffer.sending = true
                    scope.launch {
                        try {
                            handleReceipt(chatService.confirmSubmission(pending).await())
                        } finally {
                            if (ownsOrdinaryComposer) buffer.sending = false
                        }
                    }
                } else if (queued != null) {
                    scope.launch {
                        val outcome = chatService.confirmSessionInputResume(queued.first, queued.second).await()
                        if (outcome is ChatSubmissionOutcome.Rejected &&
                            pendingSession != null && chatService.isCurrentConversation(pendingSession)
                        ) {
                            ChatSubmissionErrorMapper
                                .mapReason(outcome.reason, context)
                                ?.let(chatService::showBlockedReason)
                        }
                        inputQueueEpoch += 1
                    }
                }
            },
            onDismiss = {
                if (pending != null) {
                    scope.launch { handleReceipt(chatService.cancelSubmission(pending).await()) }
                } else if (queued != null) {
                    scope.launch {
                        chatService.cancelSessionInputResume(queued.first, queued.second).await()
                        inputQueueEpoch += 1
                    }
                }
            },
        )
    }
}
