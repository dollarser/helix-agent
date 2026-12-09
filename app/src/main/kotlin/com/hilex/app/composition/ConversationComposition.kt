package com.hilex.app.composition

import android.util.Log
import com.hilex.app.agent.AgentLoopHost
import com.hilex.app.agent.GoalDetachedBudget
import com.hilex.app.agent.GoalLeaseControl
import com.hilex.app.agent.TurnInputDelivery
import com.hilex.app.application.agent.AppAgentRuntime
import com.hilex.app.application.agent.GoalContinuationDriver
import com.hilex.app.application.agent.GoalUserRequest
import com.hilex.app.application.agent.TurnSubmissionCommandHandler
import com.hilex.app.application.tools.AppConversationTools
import com.hilex.app.application.tools.ApplicationToolGateway
import com.hilex.app.application.tools.BoundFileIdentity
import com.hilex.app.application.tools.ToolExecution
import com.hilex.app.chat.ChatRequestAssembler
import com.hilex.app.chat.ChatToolMessages
import com.hilex.app.chat.HumanHandoff
import com.hilex.app.chat.TaskDashboardProjection
import com.hilex.app.chat.loadTurnRecoverySources
import com.hilex.app.infrastructure.agent.ProviderSubmissionSnapshots
import com.hilex.app.infrastructure.agent.RoomGoalContinuationFacts
import com.hilex.app.infrastructure.agent.RoomSessionWorkStore
import com.hilex.app.infrastructure.agent.RoomSubmissionAdmissionFacts
import com.hilex.app.infrastructure.agent.RoomTurnRecoveryStore
import com.hilex.app.infrastructure.agent.createRoomTurnEngine
import com.hilex.app.infrastructure.chat.AppInputDeliveryProvider
import com.hilex.app.infrastructure.chat.AppInputDeliveryRuntime
import com.hilex.app.infrastructure.chat.AttachmentStagingSupport
import com.hilex.app.infrastructure.chat.ConversationReferenceResolver
import com.hilex.app.infrastructure.chat.ProotRecoveryAdapter
import com.hilex.app.infrastructure.chat.RoomRecoveryObservationStore
import com.hilex.app.infrastructure.chat.RoomSessionInputCommands
import com.hilex.app.infrastructure.chat.RoomSessionInputDeliveryStore
import com.hilex.app.infrastructure.chat.SessionInputAttachments
import com.hilex.app.infrastructure.chat.StorageAttachmentAdapter
import com.hilex.app.infrastructure.conversation.AppConversationGoalRuntime
import com.hilex.app.infrastructure.conversation.AppConversationProviders
import com.hilex.app.infrastructure.conversation.ConversationExperts
import com.hilex.app.infrastructure.conversation.ConversationWorkspaceDetails
import com.hilex.app.infrastructure.conversation.LineConversationLaunchStore
import com.hilex.app.infrastructure.conversation.RoomConversationGoals
import com.hilex.app.infrastructure.conversation.RoomConversationHistoryReader
import com.hilex.app.infrastructure.conversation.RoomConversationKnowledge
import com.hilex.app.infrastructure.conversation.RoomConversationScreenReader
import com.hilex.app.infrastructure.conversation.RoomConversationSubmissionHistory
import com.hilex.app.infrastructure.conversation.RoomConversationTurnHistory
import com.hilex.app.infrastructure.conversation.RoomConversationWorkspace
import com.hilex.app.infrastructure.conversation.RoomSessionCatalog
import com.hilex.app.infrastructure.conversation.StoredConversationInputCache
import com.hilex.app.infrastructure.conversation.UserMessageEditor
import com.hilex.app.infrastructure.conversation.roomSessionDirectory
import com.hilex.app.infrastructure.conversation.toConversationDisplay
import com.hilex.app.infrastructure.prompt.packagedPromptTemplates
import com.hilex.app.internal.InMemoryLineStore
import com.hilex.app.internal.LineStore
import com.hilex.app.knowledge.KnowledgeNoteService
import com.hilex.app.knowledge.KnowledgeReferenceService
import com.hilex.app.memory.MemoryService
import com.hilex.app.plan.PlanReviewService
import com.hilex.app.plan.StoragePlanReviewPort
import com.hilex.app.profile.SafetyProfileStore
import com.hilex.app.provider.ProviderService
import com.hilex.app.provider.ProviderTurnSnapshot
import com.hilex.app.runcontrol.PersistedRunControlStore
import com.hilex.app.runcontrol.RunControlStore
import com.hilex.app.runcontrol.SessionRunControlStore
import com.hilex.app.scheduled.ScheduledModelRequestGuard
import com.hilex.app.tool.ToolPipeline
import com.hilex.app.vision.MobileUseScreenConsent
import com.hilex.app.vision.ToolVisionConsent
import com.hilex.core.agent.AgentRuntime
import com.hilex.core.agent.SessionInputConfiguration
import com.hilex.core.agent.runtime.StopTurnCommandHandler
import com.hilex.core.agent.runtime.TurnDeliveryControl
import com.hilex.core.agent.runtime.TurnEngine
import com.hilex.core.agent.turn.TurnSteeringInput
import com.hilex.core.model.AgentMode
import com.hilex.core.model.Clock
import com.hilex.core.model.SystemClock
import com.hilex.core.policy.AutomationSessionScope
import com.hilex.core.policy.ForbiddenContentGuard
import com.hilex.core.policy.NetworkOriginScope
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.RoomInputRecoveryStore
import com.hilex.core.workspace.FileScopePath
import com.hilex.feature.conversation.application.ChatService
import com.hilex.feature.conversation.application.ConversationLaunchStore
import com.hilex.feature.conversation.application.input.SessionInputDeliveryCoordinator
import com.hilex.feature.conversation.presentation.ChatStatusLabels
import com.hilex.feature.conversation.presentation.conversationScreenProjection
import com.hilex.provider.api.SubscriptionRecoveredOutput
import com.hilex.provider.api.SubscriptionRecoveryStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.util.concurrent.ConcurrentHashMap

/**
 * Application composition, shared by production and fixture hosts. The supplied Engine owns all
 * live/durable execution; callbacks below keep settlement synchronous even without a visible page.
 * Construction only wires the graph. [start] starts the conversation's disposable observation.
 */
@Suppress("LongParameterList") // One explicit application graph, not a second execution owner.
internal class ConversationComposition(
    storage: HelixStorage,
    providerService: ProviderService,
    profileStore: SafetyProfileStore,
    runControlStore: RunControlStore =
        PersistedRunControlStore(InMemoryLineStore()).also { it.setMode(AgentMode.ACT) },
    conversationLaunchStore: ConversationLaunchStore = LineConversationLaunchStore(InMemoryLineStore()),
    toolPipeline: ToolPipeline,
    clock: Clock = SystemClock(),
    idGenerator: () -> String,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    attachmentStaging: AttachmentStagingSupport,
    strings: (Int, Array<out Any>) -> String = { resId, _ -> "§$resId" },
    turnEngine: TurnEngine = createRoomTurnEngine(storage, clock, idGenerator),
    lanScopes: () -> Set<NetworkOriginScope> = { emptySet() },
    subscriptionResultRecovery: (String, String, Boolean) -> SubscriptionRecoveredOutput? = { _, _, _ -> null },
    subscriptionRecovery: (String, String, Boolean) -> SubscriptionRecoveryStatus =
        { _, _, _ -> SubscriptionRecoveryStatus.UNKNOWN },
    goalReminderSync: (String) -> Unit = {},
    bindSessionDirectory: (String) -> String = { it },
    projectInstructionsReader: (FileScopePath) -> String = { "" },
    memory: MemoryService? = null,
    mobileScreenScope: (String) -> AutomationSessionScope? = { null },
    mobileScreenSources: LineStore = InMemoryLineStore(),
    knowledgeReferences: KnowledgeReferenceService? = null,
    knowledgeNotes: KnowledgeNoteService? = null,
    scheduledModelGuard: ScheduledModelRequestGuard = ScheduledModelRequestGuard(),
    nativeWebSearchEnabled: () -> Boolean = { false },
    absoluteFilePaths: com.hilex.app.application.tools.AbsoluteFileToolPath? = null,
    fileIdentity: BoundFileIdentity = BoundFileIdentity(),
    defaultNativeJavascript: () -> Boolean = { false },
) {
    private val sessionRunControls = SessionRunControlStore(storage, runControlStore)
    private val goalContinuation = GoalContinuationDriver(RoomGoalContinuationFacts(storage))
    private val goalUserRequests = ConcurrentHashMap<String, List<GoalUserRequest>>()
    val toolVisionConsent =
        ToolVisionConsent(
            storage.interactionReceipts,
            clock,
            MobileUseScreenConsent(clock, mobileScreenSources, mobileScreenScope),
            permitsImageDelivery = { image, recipient ->
                com.hilex.app.vision
                    .allowsToolImageDisclosure(storage, image, recipient, fileIdentity)
            },
        )
    private val requestAssembler =
        ChatRequestAssembler(
            storage,
            providerService,
            toolPipeline,
            attachmentStaging,
            projectInstructionsReader,
            memory,
            toolVisionConsent,
            profile = { profileStore.flow.value },
            nativeWebSearchEnabled = nativeWebSearchEnabled,
        )
    private val toolCalls =
        ApplicationToolGateway(
            com.hilex.app.infrastructure.tools
                .RoomToolGatewayStore(storage, clock),
            com.hilex.app.infrastructure.tools.RoomToolSettlementStore(
                storage,
                toolPipeline.auditSink,
                clock,
                idGenerator,
            ),
            toolPipeline,
            clock,
            profileStore.flow,
            scope,
            presentation = { fact -> chatService.toolPresentation.publish(fact.toConversationDisplay()) },
            turnEngine.liveHandles,
            lanScopes,
            attachmentStaging.workspaceScopeId,
            absoluteFilePaths,
            fileIdentity,
            defaultNativeJavascript,
        )
    val toolExecution: ToolExecution get() = toolCalls

    private val agentLoop =
        AgentLoopHost(
            storage,
            providerService,
            requestAssembler,
            toolCalls,
            ChatToolMessages(storage, toolPipeline, strings),
            clock,
            idGenerator,
            turnEngine.liveHandles,
            strings,
            refreshScreen = { chatService.refreshScreen() },
            onTextChanged = { turn, text -> chatService.publishModelText(turn, text) },
            beforeModelStream = scheduledModelGuard::verify,
            plugins = toolPipeline.plugins,
            inputDelivery =
                object : TurnInputDelivery {
                    override suspend fun prepareSteering(
                        sessionId: String,
                        turnId: String,
                    ): TurnSteeringInput? = chatService.sessionInputDelivery.prepareSteering(sessionId, turnId)

                    override fun requestStarting(
                        sessionId: String,
                        turnId: String,
                        modelCallId: String,
                        messageIds: Set<String>,
                    ) {
                        chatService.bindInputAuthority(sessionId, turnId, modelCallId, messageIds)
                    }
                },
        )
    private val submissionCommands =
        TurnSubmissionCommandHandler(
            admissionFacts = RoomSubmissionAdmissionFacts(storage),
            clock = clock,
            idGenerator = idGenerator,
            providerSnapshots = ProviderSubmissionSnapshots(providerService),
            sessionRunControls = sessionRunControls,
            turnEngine = turnEngine,
            goalContinuation = goalContinuation,
            goalUserRequests = goalUserRequests,
            workScope = scope,
            agentLoop = agentLoop,
            executionHooks = { session -> chatService.executionHooks(session) },
            inspectOriginal = { turn -> chatService.recovery.inspectOriginal(turn) },
            promptTemplates = packagedPromptTemplates,
        )
    private val stopCommands =
        StopTurnCommandHandler(
            turnEngine,
            delivery =
                object : TurnDeliveryControl {
                    override fun handoffOwner(sessionId: String) = goalContinuation.handoffOwner(sessionId)

                    override fun disarmTurn(
                        sessionId: String,
                        turnId: String,
                    ) = goalContinuation.disarmTurn(sessionId, turnId)

                    override fun disarm(sessionId: String) = goalContinuation.disarm(sessionId)

                    override fun forgetUserRequests(turnId: String) {
                        goalUserRequests.remove(turnId)
                    }
                },
            pendingApprovals = toolCalls::cancelPendingApproval,
        )
    val goalRuntime =
        AppConversationGoalRuntime(
            storage,
            clock,
            idGenerator,
            turnEngine,
            goalContinuation,
            goalUserRequests,
        )
    private val goals =
        RoomConversationGoals(
            storage,
            clock,
            idGenerator,
            contextFits = { session, goal ->
                requestAssembler.contextFits(
                    session,
                    sessionRunControls.forSession(session) ?: sessionRunControls.defaultSnapshot(),
                    goal,
                )
            },
            turnGate = turnEngine.executionGate,
            goalReminderSync = goalReminderSync,
        )
    private val plans = PlanReviewService(StoragePlanReviewPort(storage, clock, idGenerator))
    private val detachedGoalBudget =
        GoalDetachedBudget(
            storage,
            clock,
            { turn -> turnEngine.liveHandles.goalTime(turn) as? GoalLeaseControl },
        )
    val agentRuntime: AgentRuntime = AppAgentRuntime(submissionCommands, stopCommands, turnEngine.runtimeView)
    private val workspaceRecovery = RoomConversationWorkspace(storage, bindSessionDirectory)
    private val recoveryObservationStore =
        RoomRecoveryObservationStore(storage, toolPipeline, workspaceRecovery::sharedDirectory)
    private val historyReader =
        RoomConversationHistoryReader(
            storage,
            providerService,
            strings,
            ChatStatusLabels(strings)::modelTerminalCodeRes,
        )
    val taskDashboard =
        TaskDashboardProjection(storage, scope, turnEngine.executionGate, clock) { goalRuntime.hasHandoff }
    val conversationDetails =
        ConversationWorkspaceDetails(storage, historyReader, conversationScreenProjection(strings)) {
            chatService.screen.value.openSessionId
        }
    val conversationExperts = ConversationExperts(storage, clock, scope) { chatService.screen.value.openSessionId }
    private val inputDeliveryStore = RoomSessionInputDeliveryStore(storage)
    private val sessionInputDelivery =
        SessionInputDeliveryCoordinator(
            store = inputDeliveryStore,
            provider =
                AppInputDeliveryProvider(providerService) { provider, model ->
                    ProviderTurnSnapshot.capture(providerService, provider, model)
                },
            runtime =
                AppInputDeliveryRuntime(turnEngine, sessionRunControls, submissionCommands, clock) { session, result ->
                    chatService.projectSubmission(session, result)
                },
            materialize = { input ->
                inputDeliveryStore.materialize(input, attachmentStaging, ForbiddenContentGuard::reasonFor)
            },
            clock = clock,
            turnGate = turnEngine.executionGate,
            reportFailure = { Log.w("SessionInputDelivery", "Queued input revalidation failed", it) },
            knowledgeReferencesValid = { items -> items.isEmpty() || knowledgeReferences?.valid(items) == true },
            referenceToolsAvailable = { session, conversation, knowledge ->
                chatService.referenceToolsAvailable(session, conversation, knowledge)
            },
            skillActivationsValid = { session, items -> chatService.validSkillActivations(session, items) },
        )
    private val sessionCatalog =
        RoomSessionCatalog(
            storage,
            providerService,
            sessionRunControls,
            workspaceRecovery,
            clock,
            idGenerator,
            bindSessionDirectory,
        )
    val sessionCreationService =
        com.hilex.app.session.SessionCreationService(
            com.hilex.app.session
                .RoomSessionCreationStore(storage),
            { title -> sessionCatalog.create(title, null, null) },
            { clock.now().toEpochMilli() },
        )
    val sessionDelegationService =
        com.hilex.app.session.SessionDelegationService(
            storage,
            configuration = { target, expectedTurnId ->
                val session = storage.sessions.resolve(target)
                require(session.archivedAt == null) { "SESSION_DATA_UNAVAILABLE" }
                val provider = requireNotNull(session.providerId) { "SESSION_CONFIGURATION_UNAVAILABLE" }
                require(providerService.chatSelectable(provider)) { "SESSION_CONFIGURATION_UNAVAILABLE" }
                val model = session.modelId ?: providerService.storedConfig(provider).model
                val control =
                    if (expectedTurnId == null) {
                        sessionRunControls.ensure(target, clock.now().toEpochMilli())
                    } else {
                        val active = turnEngine.liveExecution.byTurn(expectedTurnId)?.takeIf { it.sessionId == target }
                        requireNotNull(active) {
                            "INPUT_TARGET_UNAVAILABLE"
                        }.control
                    }
                val facts = ProviderTurnSnapshot.capture(providerService, provider, model)
                if (expectedTurnId != null) {
                    require(
                        storage.modelCalls
                            .listByTurn(expectedTurnId)
                            .firstOrNull()
                            ?.providerSnapshot == facts,
                    ) {
                        "INPUT_CONFIGURATION_CHANGED"
                    }
                }
                val fingerprint = SessionInputConfiguration.hash(facts, control, control.mode.name)
                com.hilex.core.model.input.InputConfiguration(
                    provider,
                    model,
                    control.mode.name,
                    "v1:$fingerprint:0",
                )
            },
            wakeTarget = { target -> chatService.notifyAcceptedInput(target) },
            now = { clock.now().toEpochMilli() },
            id = idGenerator,
        )
    val chatService: ChatService =
        ChatService(
            providers = AppConversationProviders(providerService),
            profile = profileStore.flow,
            catalog = sessionCatalog,
            historyReader = historyReader,
            screenReader =
                RoomConversationScreenReader(
                    storage,
                    historyReader,
                    providerService,
                    sessionRunControls::defaultSnapshot,
                    workspaceRecovery,
                    recoveryObservationStore,
                ),
            directoryService = roomSessionDirectory(scope, storage, providerService),
            recoveryObservationStore = recoveryObservationStore,
            prootRecovery = ProotRecoveryAdapter(storage),
            inputRecoveryStore = RoomInputRecoveryStore(storage, turnEngine.executionGate),
            turnRecoveryStore =
                RoomTurnRecoveryStore(
                    storage,
                    turnEngine.executionGate,
                    turnEngine::finishAutomaticRecovery,
                ),
            sessionWorkStore = RoomSessionWorkStore(storage),
            recoverySources = { session, turn -> loadTurnRecoverySources(storage, session, includeTurnId = turn) },
            sessionInputDelivery = sessionInputDelivery,
            inputCommands = RoomSessionInputCommands(storage),
            inputCache = StoredConversationInputCache(storage.composerDrafts),
            submissionHistory = RoomConversationSubmissionHistory(storage),
            messageEditor = UserMessageEditor(storage),
            turnHistory = RoomConversationTurnHistory(storage),
            acceptedInputDisclosure =
                SessionInputAttachments(
                    storage,
                    attachmentStaging,
                    ForbiddenContentGuard::reasonFor,
                ),
            conversationLaunchStore = conversationLaunchStore,
            clock = clock,
            idGenerator = idGenerator,
            scope = scope,
            attachmentPort = StorageAttachmentAdapter(storage, attachmentStaging, idGenerator, strings),
            strings = strings,
            turnEngine = turnEngine,
            sessionRunControls = sessionRunControls,
            goals = goals,
            goalRuntime = goalRuntime,
            dashboards = taskDashboard,
            humanHandoff = HumanHandoff(storage) { clock.now().toEpochMilli() },
            conversationReferences = ConversationReferenceResolver(storage),
            knowledge = RoomConversationKnowledge(storage, knowledgeReferences, knowledgeNotes, strings),
            planReview = plans,
            detachedGoalBudget = detachedGoalBudget,
            toolCalls = AppConversationTools(toolPipeline, toolCalls),
            submissionCommands = submissionCommands,
            stopCommands = stopCommands,
            agentRuntime = agentRuntime,
            subscriptionResultRecovery = subscriptionResultRecovery,
            subscriptionRecovery = subscriptionRecovery,
            bindSessionDirectory = bindSessionDirectory,
        )

    fun start() = chatService.start()
}
