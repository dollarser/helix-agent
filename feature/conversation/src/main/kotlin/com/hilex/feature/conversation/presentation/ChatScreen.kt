package com.hilex.feature.conversation.presentation

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.hilex.core.agent.RunControlConfig
import com.hilex.core.model.AgentMode
import com.hilex.core.model.ProviderProvisioningKind
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.input.InputSkillActivation
import com.hilex.feature.conversation.R
import com.hilex.feature.conversation.input.VoiceDraftSession
import com.hilex.feature.conversation.presentation.AdaptiveConversationHeader
import com.hilex.feature.conversation.presentation.ChatMessageImages
import com.hilex.feature.conversation.presentation.ChatScreenState
import com.hilex.feature.conversation.presentation.ComposerActions
import com.hilex.feature.conversation.presentation.ComposerAvailability
import com.hilex.feature.conversation.presentation.ContinuousVoiceOptions
import com.hilex.feature.conversation.presentation.ConversationComposer
import com.hilex.feature.conversation.presentation.ConversationIntents
import com.hilex.feature.conversation.presentation.ConversationMenuRow
import com.hilex.feature.conversation.presentation.ConversationModelSourceUi
import com.hilex.feature.conversation.presentation.ConversationSearchBar
import com.hilex.feature.conversation.presentation.ConversationSearchController
import com.hilex.feature.conversation.presentation.ConversationTimeline
import com.hilex.feature.conversation.presentation.EmptyConversationHint
import com.hilex.feature.conversation.presentation.MessageRow
import com.hilex.feature.conversation.presentation.MessageUi
import com.hilex.feature.conversation.presentation.PendingAttachmentStrip
import com.hilex.feature.conversation.presentation.SessionForkConfirmation
import com.hilex.feature.conversation.presentation.ToolTimelineGroup
import com.hilex.feature.conversation.presentation.ToolTimelineItem
import com.hilex.feature.conversation.presentation.TurnOperations
import com.hilex.feature.conversation.presentation.TurnProgressLabel
import com.hilex.feature.conversation.presentation.TurnRecoveryPanel
import com.hilex.feature.conversation.presentation.VoiceInputActions
import com.hilex.feature.conversation.presentation.VoiceInputModeSheet
import com.hilex.feature.conversation.presentation.appendTaskPrompt
import com.hilex.feature.conversation.presentation.composer.ComposerSuggestionItem
import com.hilex.ui.shared.launchExternalUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import com.hilex.feature.conversation.R as ConversationR

/** Renders one conversation from observable state and explicit UI intents. */

@Composable
// Explicit observable state, user intents and an optional application-owned presentation slot.
@Suppress("FunctionName", "LongMethod", "CyclomaticComplexMethod", "LongParameterList", "TooGenericExceptionCaught")
fun ChatScreen(
    screen: ChatScreenState,
    runControl: RunControlConfig,
    input: String,
    onInput: (String) -> Unit,
    bindableProviders: List<ConversationModelSourceUi>,
    intents: ConversationIntents,
    accountEntry: @Composable (() -> Unit) -> Unit = {},
    voiceInput: @Composable (ContinuousVoiceOptions, VoiceInputActions) -> Unit = { _, _ -> },
    onVoiceCaptureStarted: () -> Unit = {},
    playback: @Composable () -> Unit = {},
    navigationIsPermanent: Boolean = false,
    readAloudAction: @Composable (MessageUi) -> Unit = {},
    permissionMode: SessionPermissionMode? = null,
    referenceLabel: String? = null,
    pluginNames: List<String> = emptyList(),
    expertName: String? = null,
    knowledgeReferenceContent: @Composable () -> Unit = {},
    messageReferenceContent: @Composable (MessageUi) -> Unit = {},
    onViewMetrics: ((String) -> Unit)? = null,
    hasKnowledgeReferences: Boolean = false,
    composerAvailability: ComposerAvailability = ComposerAvailability(),
    skillActivations: List<InputSkillActivation> = emptyList(),
    skillLabels: Map<String, String> = emptyMap(),
    skillSuggestions: List<ComposerSuggestionItem> = emptyList(),
    onSkillActivationsChange: (List<InputSkillActivation>) -> Unit = {},
    onSkillSelect: suspend (
        ComposerSuggestionItem,
    ) -> Boolean = { false },
    projectShortcut: @Composable () -> Unit = {},
    composerStatus: @Composable () -> Unit = {},
    composerFeedback: @Composable () -> Unit = {},
    composerOptions: @Composable () -> Unit = {},
    artifacts: @Composable (() -> Unit) -> Unit = {},
    displayExecution: @Composable (String) -> Unit = {},
    humanControl: @Composable (String) -> Unit = {},
    taskPreparation: @Composable () -> Unit = {},
    modelSourceGroups: List<ProviderProvisioningKind> =
        listOf(
            ProviderProvisioningKind.USER_CONFIGURED,
            ProviderProvisioningKind.ON_DEVICE_ASSET,
        ),
) {
    val context = LocalContext.current
    // The document picker (HXA-049): picking a document NEVER sends — it only stages the
    // one-time private copy through [ConversationIntents.onStageAttachment]. A null result
    // (the user backed out) is ignored.
    val pickerSession by androidx.compose.runtime.rememberUpdatedState(screen.openSessionId)
    var fileTarget by androidx.compose.runtime.saveable
        .rememberSaveable { mutableStateOf<String?>(null) }
    var cameraTarget by androidx.compose.runtime.saveable
        .rememberSaveable { mutableStateOf<String?>(null) }
    var cameraPath by androidx.compose.runtime.saveable
        .rememberSaveable { mutableStateOf<String?>(null) }
    val attachmentPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null && fileTarget != null &&
                fileTarget == pickerSession
            ) {
                intents.onStageAttachment(uri.toString())
            }
            fileTarget = null
        }
    val cameraLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { captured ->
            val file = cameraPath?.let(::File)
            if (captured && file != null && pickerMatches(cameraTarget, pickerSession)) {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                intents.onStageAttachment(uri.toString())
            } else {
                file?.delete()
            }
            cameraPath = null
            cameraTarget = null
        }

    var voiceModeOpen by remember(screen.openSessionId) { mutableStateOf(false) }
    var voiceOpen by remember(screen.openSessionId) { mutableStateOf(false) }
    val voiceKeyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var continuousVoice by remember(screen.openSessionId) { mutableStateOf(false) }
    var voiceDraft by remember(screen.openSessionId) {
        mutableStateOf<VoiceDraftSession?>(null)
    }
    var voicePreview by remember(screen.openSessionId) { mutableStateOf<String?>(null) }
    var pendingFork by remember(screen.openSessionId) { mutableStateOf<MessageUi?>(null) }
    pendingFork?.let { message ->
        SessionForkConfirmation(
            message = message,
            onDismiss = { pendingFork = null },
            onConfirm = {
                // Clear before calling the service: repeated clicks cannot create another branch.
                if (pendingFork?.id == message.id && pickerSession == screen.openSessionId) {
                    pendingFork = null
                    intents.onFork?.invoke(message.id)
                }
            },
        )
    }
    var inputNotice by remember { mutableStateOf<String?>(null) }
    val captureUnavailable = stringResource(R.string.chat_capture_unavailable)
    val pickerUnavailable = stringResource(R.string.chat_picker_unavailable)

    if (voiceModeOpen) {
        VoiceInputModeSheet(
            onDismiss = { voiceModeOpen = false },
            onChoose = { continuous ->
                voiceModeOpen = false
                voiceKeyboard?.hide()
                onVoiceCaptureStarted()
                inputNotice = null
                voiceDraft =
                    VoiceDraftSession(input)
                continuousVoice = continuous
                voicePreview = input
                voiceOpen = true
            },
        )
    }

    val coroutineScope = rememberCoroutineScope()
    val searchController = remember(screen.openSessionId) { ConversationSearchController() }
    var focusedApproval by remember(screen.openSessionId) { mutableStateOf(false) }
    var focusedRevision by remember(screen.openSessionId) { mutableStateOf(-1L) }
    var searchActive by remember(screen.openSessionId) { mutableStateOf(false) }
    var expandedProcesses by rememberSaveable(screen.openSessionId) { mutableStateOf<List<String>>(emptyList()) }
    val revealProcesses = searchActive || screen.focusedHistoryMessage != null
    val historyRows =
        remember(
            screen.messages,
            screen.compactions,
            screen.turns,
            expandedProcesses,
            screen.replylessNotices,
            revealProcesses,
            screen.activeTurn?.state,
            screen.toolTimeline,
            screen.subscriptionRecoveries,
            screen.activeTurn?.id,
            screen.isSending,
            screen.recoveryPanels,
        ) { conversationHistoryRows(screen, expandedProcesses.toSet(), revealProcesses) }
    // Only an open search indexes live text. The progress row reads the current reply directly.
    val indexedTurn = if (searchActive) screen.activeTurn else screen.activeTurn?.copy(streamingText = null)
    val projection =
        remember(
            historyRows,
            indexedTurn,
            screen.recoveryPanels,
            screen.messages,
            screen.hasOlderMessages,
            screen.hasNewerMessages,
            screen.taskLedger.isEmpty(),
        ) { conversationTimelineProjection(screen.copy(activeTurn = indexedTurn), historyRows) }
    val followContent =
        !projection.emptyConversation && !searchActive && screen.focusedHistoryMessage == null &&
            !screen.hasNewerMessages
    val approvalIndex = projection.pendingApprovalIndex(screen.focusedHistoryTurn)
    val timelineListState =
        key(screen.openSessionId) {
            // The end spacer is immediately after the projected rows. Start there on the first measure.
            val initialIndex =
                approvalIndex ?: projection.messageIndices[screen.focusedHistoryMessage]
                    ?: if (followContent) projection.rows.size else 0
            rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
        }
    LaunchedEffect(
        approvalIndex,
        projection,
        searchActive,
        screen.focusedHistoryMessage,
        screen.historyFocusRevision,
        screen.openSessionId,
    ) {
        if (searchActive) searchController.updateMatches(projection)
        val id = screen.focusedHistoryMessage
        val newTarget = focusedRevision != screen.historyFocusRevision || (approvalIndex != null && !focusedApproval)
        if (id != null && newTarget) {
            (approvalIndex ?: projection.messageIndices[id])?.let { index ->
                searchController.selectTarget(id)
                timelineListState.scrollToItem(index)
                focusedApproval = approvalIndex != null
                focusedRevision = screen.historyFocusRevision
            }
        }
    }
    var modelPickerRequest by remember(screen.openSessionId) { mutableStateOf(0) }
    val voiceDraftChangedNotice = stringResource(R.string.voice_inline_draft_changed)
    LaunchedEffect(input, voiceOpen) {
        if (voiceOpen && voiceDraft?.accepts(input) != true) {
            voiceDraft?.cancel()
            voicePreview = null
            voiceOpen = false
            inputNotice = voiceDraftChangedNotice
        }
    }

    Column(Modifier.fillMaxSize()) {
        AdaptiveConversationHeader(
            summary = screen.sessionTitle.ifBlank { stringResource(ConversationR.string.chat_new_session) },
            onNew = intents.onNew,
            onNavigation = intents.onNavigation,
            onTasks = intents.onTasks,
            onSettings = intents.onSettings,
            onSearch = { searchActive = !searchActive },
            playback = playback,
            navigationIsPermanent = navigationIsPermanent,
        ) { closeDetails ->
            artifacts(closeDetails)
            if (runControl.mode == AgentMode.GOAL || screen.hasGoals) {
                ConversationMenuRow(
                    stringResource(R.string.goal_manage),
                    {
                        closeDetails()
                        intents.onManageGoal()
                    },
                    Modifier.testTag("goal-manage"),
                )
            }
            if (screen.isFork) {
                Text(
                    stringResource(R.string.session_fork_notice),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 12.dp).testTag("session-fork-notice"),
                )
            }
            Column {
                if (!screen.isDraft) {
                    intents.onSessionAccess?.let { open ->
                        ConversationMenuRow(stringResource(R.string.session_access_title), {
                            closeDetails()
                            open()
                        }, Modifier.testTag("session-access-open"))
                    }
                }
                ConversationMenuRow(stringResource(ConversationR.string.chat_rename), {
                    closeDetails()
                    intents.onRename()
                }, Modifier.testTag("session-rename-open"))
                if (!screen.isDraft) {
                    intents.onExport?.let { export ->
                        ConversationMenuRow(
                            stringResource(R.string.session_export_title),
                            {
                                closeDetails()
                                export()
                            },
                            Modifier.testTag("session-export-open"),
                        )
                    }
                }
            }
            if (screen.directoryRef != null) {
                ConversationMenuRow(
                    stringResource(R.string.nav_git),
                    {
                        closeDetails()
                        intents.onGit()
                    },
                    Modifier.testTag("session-git-open"),
                )
            }
        }
        if (searchActive) {
            ConversationSearchBar(
                query = searchController.query,
                matchCount =
                    if (screen.hasOlderMessages ||
                        screen.hasNewerMessages
                    ) {
                        -1
                    } else {
                        searchController.matches.size
                    },
                currentMatchIndex = searchController.currentMatchIndex,
                onQueryChange = { q ->
                    searchController.onQueryChange(q, projection)
                    intents.onFindHistoryMessage(if (searchController.matches.isEmpty()) q else "", null, null)
                    searchController.currentMatch?.let { match ->
                        coroutineScope.launch { timelineListState.animateScrollToItem(match.listIndex) }
                    }
                },
                onPrevMatch = {
                    if (searchController.currentMatchIndex == 0) {
                        val sequence =
                            searchController.currentMatch?.messageSequence
                                ?: screen.messages.firstOrNull()?.sequence
                        intents.onFindHistoryMessage(searchController.query, sequence, null)
                    }
                    searchController.prevMatch()?.let { match ->
                        coroutineScope.launch { timelineListState.animateScrollToItem(match.listIndex) }
                    }
                },
                onNextMatch = {
                    if (searchController.currentMatchIndex >= searchController.matches.lastIndex) {
                        val sequence =
                            searchController.currentMatch?.messageSequence
                                ?: screen.messages.lastOrNull()?.sequence
                        intents.onFindHistoryMessage(searchController.query, null, sequence)
                    }
                    searchController.nextMatch()?.let { match ->
                        coroutineScope.launch { timelineListState.animateScrollToItem(match.listIndex) }
                    }
                },
                onClose = {
                    searchActive = false
                    searchController.clear()
                    intents.onFindHistoryMessage("", null, null)
                },
            )
        }
        if (screen.historyReadFailed) {
            Row(Modifier.fillMaxWidth().padding(8.dp).testTag("conversation-read-failed")) {
                Text(stringResource(com.hilex.ui.shared.R.string.local_list_read_failed), Modifier.weight(1f))
                TextButton(onClick = intents.onRefreshConversation) {
                    Text(stringResource(com.hilex.ui.shared.R.string.chat_retry))
                }
            }
        }
        screen.modelBindingIssue?.let { issue ->
            Column(Modifier.fillMaxWidth().padding(8.dp).testTag("model-binding-issue")) {
                Text(stringResource(issue.messageResource), color = MaterialTheme.colorScheme.error)
                if (issue == ProviderBindingIssue.MODEL_UNAVAILABLE) {
                    TextButton(
                        onClick = { modelPickerRequest++ },
                        enabled = !screen.isSending && screen.pendingDisclosure == null,
                        modifier = Modifier.testTag("replace-unavailable-model"),
                    ) {
                        Text(stringResource(R.string.chat_select_model))
                    }
                }
            }
        }
        screen.blockedReason?.let { reason ->
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.errorContainer)
                        .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    reason,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f).testTag("chat-blocked-reason"),
                )
                TextButton(onClick = intents.onDismissBlocked) { Text(stringResource(R.string.chat_blocked_dismiss)) }
            }
        }
        if (screen.workspaceRecovered) {
            Column(Modifier.padding(horizontal = 12.dp).testTag("workspace-recovery-notice")) {
                Text(stringResource(R.string.workspace_recovered_notice), style = MaterialTheme.typography.bodySmall)
                TextButton(
                    onClick = intents.onSettings,
                ) { Text(stringResource(ConversationR.string.session_settings_title)) }
            }
        }
        val latestAssistantId = remember(screen.messages) { screen.messages.lastOrNull { it.role == "assistant" }?.id }
        ConversationTimeline(
            sessionId = screen.openSessionId,
            followingResetKey = screen.hasNewerMessages,
            followContent = followContent,
            state = timelineListState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            val currentTargetId =
                searchController.currentMatch?.targetId.takeIf { searchActive } ?: screen.focusedHistoryMessage
            val activeSearchQuery = searchController.query.takeIf { searchActive && it.isNotBlank() }

            items(projection.rows, key = { it.key }) { row ->
                when (row) {
                    ConversationRow.Older -> {
                        TextButton(
                            onClick = intents.onLoadOlderMessages,
                            modifier = Modifier.testTag("chat-load-older"),
                        ) {
                            Text(stringResource(R.string.chat_load_older_messages))
                        }
                    }

                    ConversationRow.Latest -> {
                        TextButton(
                            onClick = intents.onShowLatestMessages,
                            modifier = Modifier.testTag("chat-show-latest"),
                        ) {
                            Text(stringResource(R.string.chat_show_latest_messages))
                        }
                    }

                    ConversationRow.Empty -> {
                        EmptyConversationHint(
                            goalMode = runControl.mode == AgentMode.GOAL,
                            hasProvider = composerAvailability.modelSelected,
                            onSelectPrompt = { onInput(appendTaskPrompt(input, it)) },
                            onChooseModel = { modelPickerRequest++ },
                            preparation = taskPreparation,
                        )
                    }

                    is ConversationRow.Content -> {
                        val entry = row.entry
                        when (val content = row.content) {
                            is ConversationContent.Compacted -> {
                                Text(
                                    stringResource(R.string.chat_context_compaction_notice),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            is ConversationContent.Message -> {
                                val message = content.value
                                MessageRow(
                                    referenceContent = messageReferenceContent,
                                    onViewMetrics = onViewMetrics,
                                    message = message,
                                    onOpenTurnLog = intents.onOpenTurnLog,
                                    readAloudAction = { readAloudAction(message) },
                                    onSaveReply =
                                        intents.onSaveReply?.takeIf {
                                            message.role == "assistant" &&
                                                !screen.isSending
                                        },
                                    imageContent = {
                                        ChatMessageImages(message.images, intents.onPreviewImage)
                                    },
                                    onFork =
                                        intents.onFork?.takeIf { message.id == entry.forkMessageId }?.let {
                                            { _: String -> pendingFork = message }
                                        },
                                    onEdit =
                                        intents.onEditMessage?.takeIf {
                                            message.role == "user" &&
                                                !screen.isSending && screen.pendingDisclosure == null
                                        },
                                    onRegenerate =
                                        intents.onRegenerateLatest?.takeIf {
                                            !screen.isSending && message.role == "assistant" &&
                                                message.id == latestAssistantId
                                        },
                                    searchQuery = activeSearchQuery,
                                    isCurrentMatch = message.id == currentTargetId,
                                )
                            }

                            is ConversationContent.ToolGroup -> {
                                if (row.firstTool) displayExecution(entry.key)
                                ToolTimelineGroup(content.values, intents, currentTargetId)
                            }

                            is ConversationContent.Tool -> {
                                if (row.firstTool) displayExecution(entry.key)
                                ToolTimelineItem(
                                    content.value,
                                    intents,
                                    content.value.timelineKey == currentTargetId,
                                )
                            }
                        }
                    }

                    is ConversationRow.LiveProcess -> {
                        if (row.entry.tools.isNotEmpty()) displayExecution(row.entry.key)
                        LiveProcessDisclosure(row) {
                            expandedProcesses =
                                if (row.key in expandedProcesses) {
                                    expandedProcesses - row.key
                                } else {
                                    expandedProcesses + row.key
                                }
                        }
                    }

                    is ConversationRow.Process -> {
                        if (row.firstTool) displayExecution(row.turnId)
                        ProcessDisclosure(row) {
                            expandedProcesses =
                                if (row.key in expandedProcesses) {
                                    expandedProcesses - row.key
                                } else {
                                    expandedProcesses + row.key
                                }
                        }
                    }

                    is ConversationRow.Operations -> {
                        TurnOperations(row.entry, intents, currentTargetId)
                    }

                    is ConversationRow.Error -> {
                        val tagSuffix = if (row.active) "" else "-${row.turn.id}"
                        Column {
                            Text(
                                row.label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("chat-turn-error$tagSuffix"),
                            )
                            if (row.turn.id !in screen.recoveryPanels) {
                                CopyTextButton(row.label, "chat-copy-error$tagSuffix")
                            }
                            if (row.active) {
                                row.turn.budgetDetail?.let {
                                    Text(
                                        it,
                                        modifier = Modifier.testTag("chat-budget-detail"),
                                    )
                                }
                            }
                        }
                    }

                    is ConversationRow.Notice -> {
                        InterruptionNoticeLine(row.notice, row.turnId)
                    }

                    is ConversationRow.Recovery -> {
                        TurnRecoveryPanel(
                            panel = row.panel,
                            busy = screen.recoveryBusy,
                            intents = intents,
                        ) {
                            row.error?.let { error ->
                                val suffix = if (error.active) "" else "-${error.turn.id}"
                                CopyTextButton(error.label, "chat-copy-error$suffix")
                            }
                        }
                        humanControl(row.panel.turnId)
                    }

                    is ConversationRow.Progress -> {
                        val turn = screen.activeTurn ?: return@items
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (!turn.state.isTerminal && !turn.streamingText.isNullOrBlank()) {
                                MessageRow(
                                    referenceContent = messageReferenceContent,
                                    onOpenTurnLog = intents.onOpenTurnLog,
                                    message =
                                        MessageUi("streaming", "assistant", turn.streamingText.orEmpty(), turn.id),
                                    readAloud = false,
                                    searchQuery = activeSearchQuery,
                                    isCurrentMatch = row.key == currentTargetId,
                                )
                            }
                            if (!turn.state.isTerminal && turn.id !in screen.recoveryPanels) humanControl(turn.id)
                            if (!projection.hasLiveProcess && row.showState) {
                                TurnProgressLabel(turn.state, turn.id, screen.toolTimeline)
                            }
                        }
                    }
                }
            }
        }
        inputNotice?.let { notice ->
            Text(
                notice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier =
                    Modifier
                        .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 2.dp)
                        .testTag("chat-voice-notice"),
            )
        }
        composerFeedback()
        composerStatus()
        ConversationComposer(
            skillActivations = skillActivations,
            skillLabels = skillLabels,
            skillSuggestions = skillSuggestions,
            onSkillActivationsChange = onSkillActivationsChange,
            onSkillSelect = onSkillSelect,
            referenceContent = knowledgeReferenceContent,
            voiceActive = voiceOpen,
            voiceDraftEditable = continuousVoice,
            voiceContent = {
                androidx.compose.runtime.key(screen.openSessionId) {
                    if (voiceOpen) {
                        voiceInput(
                            ContinuousVoiceOptions(
                                enabled = continuousVoice,
                                onCommitted = { text -> voiceDraft?.commit(text, input)?.let(onInput) },
                                onRestart = {
                                    voiceDraft =
                                        VoiceDraftSession(input)
                                    voicePreview = input
                                },
                            ),
                            VoiceInputActions(
                                onDismiss = {
                                    voiceDraft?.cancel()
                                    voicePreview = null
                                    voiceOpen = false
                                },
                                onAccept = { text -> voiceDraft?.commit(text, input)?.let(onInput) },
                                onPreview = { text ->
                                    voicePreview = if (text.isBlank()) null else voiceDraft?.preview(text)
                                },
                                onError = { inputNotice = it },
                            ),
                        )
                    }
                }
            },
            attachmentsContent = {
                PendingAttachmentStrip(
                    screen.pendingAttachments,
                    intents.onRemoveAttachment,
                    screen.openSessionId,
                    intents.onPreviewImage,
                )
            },
            editorKey = screen.openSessionId,
            optionsContent = {
                composerOptions()
            },
            input = voicePreview ?: input,
            onInput = { edited ->
                if (voiceOpen) {
                    voiceDraft?.cancel()
                    voicePreview = null
                    voiceOpen = false
                    inputNotice = voiceDraftChangedNotice
                }
                onInput(edited)
            },
            isSending = screen.isSending,
            hasAttachments = screen.pendingAttachments.isNotEmpty(),
            hasKnowledgeReferences = hasKnowledgeReferences,
            referenceLabel = referenceLabel,
            projectShortcut = projectShortcut,
            pluginNames = pluginNames,
            expertName = expertName,
            onRemoveReference = intents.onClearReference,
            goalMode = runControl.mode == AgentMode.GOAL,
            mode = runControl.mode,
            onMode = intents.onCommandMode,
            modelSelector = {
                ComposerModelMenu(
                    bindableProviders,
                    screen.selectedModel?.providerId,
                    screen.selectedModel?.model,
                    !screen.isSending && screen.pendingDisclosure == null,
                    intents.onSaveModel,
                    accountEntry = accountEntry,
                    sourceGroups = modelSourceGroups,
                    onConfigureSource = intents.onConfigureModelSource,
                    onRefreshModels = intents.onRefreshModels,
                    openRequest = modelPickerRequest,
                    reasoning = runControl.reasoning,
                    sessionKey = screen.openSessionId,
                    onDetectReasoning = intents.onDetectReasoning,
                )
            },
            permissionMode = permissionMode,
            onPermission = intents.onSettings,
            onPermissionMode = intents.onSelectPermission,
            contextUsage = screen.contextUsage,
            onCompact = intents.onCompact,
            canCompact =
                !screen.isDraft && !screen.isSending &&
                    screen.pendingDisclosure == null && screen.pendingAttachments.isEmpty() &&
                    composerAvailability.modelSelected,
            turnState = screen.activeTurn?.state,
            availability = composerAvailability,
            actions =
                ComposerActions(
                    onFile = {
                        fileTarget = screen.openSessionId
                        inputNotice = null
                        if (!launchExternalUi { attachmentPicker.launch(arrayOf("*/*")) }) {
                            fileTarget = null
                            inputNotice = pickerUnavailable
                        }
                    },
                    onCamera = {
                        cameraTarget = screen.openSessionId
                        coroutineScope.launch {
                            try {
                                val capture =
                                    withContext(Dispatchers.IO) {
                                        val directory = File(context.filesDir, "attachments/camera")
                                        check(directory.mkdirs() || directory.isDirectory)
                                        val file = File.createTempFile("helix-camera-", ".jpg", directory)
                                        val uri =
                                            FileProvider.getUriForFile(
                                                context,
                                                "${context.packageName}.fileprovider",
                                                file,
                                            )
                                        file to uri
                                    }
                                cameraPath = capture.first.path
                                cameraLauncher.launch(capture.second)
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                // User-initiated camera boundary: preserve the draft and show no raw platform error.
                                cameraPath?.let { File(it).delete() }
                                cameraPath = null
                                cameraTarget = null
                                inputNotice = captureUnavailable
                            }
                        }
                    },
                    onReference = intents.onReference,
                    onKnowledgeReference = intents.onKnowledgeReference,
                    onExpert = intents.onExpert,
                    onSkills = intents.onSkills,
                    onConnectors = intents.onConnectors,
                    onVoice = { voiceModeOpen = true },
                    onSend = intents.onSend,
                    onStop = {
                        val turnId = screen.activeTurn?.id
                        if (turnId != null && intents.onStopTurn != null) {
                            intents.onStopTurn.invoke(turnId)
                        } else {
                            intents.onStop()
                        }
                    },
                ),
        )
    }
}

fun pickerMatches(
    target: String?,
    current: String?,
): Boolean = target != null && target == current
