package com.hilex.app

import android.app.Application
import android.content.Context
import com.hilex.app.a2a.A2aAppService
import com.hilex.app.a2a.A2aStorageBridge
import com.hilex.app.a2a.A2aTaskRunner
import com.hilex.app.approval.SessionPermissionEditService
import com.hilex.app.approval.SessionPermissionService
import com.hilex.app.approval.StorageApprovalBroker
import com.hilex.app.approval.StorageAuditSink
import com.hilex.app.audit.CommandOutputSearch
import com.hilex.app.automation.AutomationModule
import com.hilex.app.capability.StorageCapabilityGrantRecorder
import com.hilex.app.capability.SystemCapabilityResolver
import com.hilex.app.diagnostics.DiagnosticReportService
import com.hilex.app.diagnostics.ProcessEvidenceStore
import com.hilex.app.diagnostics.recordAuthorizationChange
import com.hilex.app.files.FileManagerService
import com.hilex.app.files.SharedStorageAccess
import com.hilex.app.foreground.AndroidForegroundServiceLauncher
import com.hilex.app.foreground.DataSyncForegroundController
import com.hilex.app.infrastructure.chat.AttachmentStagingSupport
import com.hilex.app.infrastructure.conversation.LineConversationLaunchStore
import com.hilex.app.internal.PrefsLineStore
import com.hilex.app.language.AppLanguageStore
import com.hilex.app.mcp.McpAppService
import com.hilex.app.mcp.McpStorageBridge
import com.hilex.app.plugin.mcpEndpointAliases
import com.hilex.app.privacy.PrivacyDeletionService
import com.hilex.app.profile.ChannelCapabilities
import com.hilex.app.profile.ChannelSafetyProfileStore
import com.hilex.app.profile.SafetyProfileStore
import com.hilex.app.proot.ProotToolModule
import com.hilex.app.provider.ArtifactVisionImageSource
import com.hilex.app.provider.ManagedProviderHooks
import com.hilex.app.provider.ProviderFactory
import com.hilex.app.provider.ProviderService
import com.hilex.app.provider.ProviderTestStatusStore
import com.hilex.app.provider.SubscriptionProviderModule
import com.hilex.app.root.RootFileModule
import com.hilex.app.root.RootModule
import com.hilex.app.runcontrol.AndroidResourceGate
import com.hilex.app.runcontrol.PersistedRunControlStore
import com.hilex.app.runcontrol.PlatformDeviceResourceProbe
import com.hilex.app.runcontrol.RunControlStore
import com.hilex.app.storage.StorageUsageService
import com.hilex.app.tool.ApprovalCardSinkHolder
import com.hilex.app.tool.SessionToolEffectClassifier
import com.hilex.app.tool.ToolPipeline
import com.hilex.app.vision.ToolVisionConsent
import com.hilex.core.agent.AgentRuntime
import com.hilex.core.model.IdGenerator
import com.hilex.core.model.RandomIdGenerator
import com.hilex.core.model.SystemClock
import com.hilex.core.model.ToolAvailabilityState
import com.hilex.core.policy.CapabilityCenter
import com.hilex.core.policy.LiveEgressRules
import com.hilex.core.policy.PolicyEngine
import com.hilex.core.policy.effectiveAvailability
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.publishNewWorkspaceFile
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ScopeNotAvailable
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.resolveFileScopePath
import com.hilex.extensions.a2a.A2aClients
import com.hilex.extensions.plugin.imageScopes
import com.hilex.extensions.skills.SkillImportService
import com.hilex.extensions.skills.SkillRepository
import com.hilex.extensions.skills.SkillTools
import com.hilex.feature.browser.BrowserController
import com.hilex.feature.browser.BrowserToolBridgeImpl
import com.hilex.feature.conversation.application.ChatService
import com.hilex.feature.files.AttachmentImporter
import com.hilex.feature.files.SafGrantStore
import com.hilex.feature.files.SafTreeScopeService
import com.hilex.provider.api.CredentialLookup
import com.hilex.runtime.quickjs.JsExecutionClient
import com.hilex.runtime.quickjs.tool.CodeJavascriptRunTool
import com.hilex.tools.android.EgressPolicy
import com.hilex.tools.android.EgressPolicyProvider
import com.hilex.tools.framework.TimeNowTool
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDispatcher
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.ToolScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.nio.file.Files
import java.nio.file.Path

@Suppress("LargeClass") // Existing composition root; stateful runtime recovery is delegated, not duplicated here.
internal class DefaultAppContainer(
    context: Context,
    private val account: com.hilex.app.account.AccountSession,
    private val knowledge: com.hilex.app.knowledge.KnowledgeService,
) : AppContainer {
    private val appContext: Context = context.applicationContext
    private val processEvidenceStore = ProcessEvidenceStore(context.applicationContext as Application)
    override val storageUsage = StorageUsageService(appContext)
    override val diagnosticReport by lazy {
        DiagnosticReportService(appContext as Application, storage) { pluginRegistry.performance.json() }
    }

    override val storage: HelixStorage = HelixStorage.create(context, ::recordAuthorizationChange)

    init {
        com.hilex.app.diagnostics.DiagnosticArchives.bindProtectedOwners {
            storage.turns.diagnosticProtectedOwners()
        }
    }

    override val egressRules by lazy {
        com.hilex.app.egress
            .EgressRuleService(storage.highSensitivityRules)
    }
    override val sessionExport =
        com.hilex.app.export.SessionExportService(
            context,
            storage.sessionExports,
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown",
        )

    override val executionOwnership =
        com.hilex.tools.framework.ExecutionOwnership(
            com.hilex.app.proot
                .ExecutionOwnershipStore
                .shared(
                    java.io.File(appContext.filesDir, "execution-admission/owner"),
                    java.io.File(appContext.noBackupFilesDir, "execution-admission-evidence"),
                ) {
                    try {
                        android.provider.Settings.Global.getInt(
                            appContext.contentResolver,
                            android.provider.Settings.Global.BOOT_COUNT,
                            -1,
                        )
                    } catch (_: SecurityException) {
                        -1 // No boot witness: retain uncertainty, without blocking independent launches.
                    }
                },
            admissionAllowed = {
                !com.hilex.app.backup.ProfileReplacement
                    .pending(appContext)
            },
        )

    private val lineStore = PrefsLineStore(context, PREFS_NAME)
    private val providerLines = PrefsLineStore(context, PREFS_NAME, synchronous = true)
    private val mobileUseLines = PrefsLineStore(context, "helix-mobile-use", synchronous = true)

    override val profileStore: SafetyProfileStore =
        ChannelSafetyProfileStore(ChannelCapabilities.PROFILE)

    override val manualTerminal =
        com.hilex.app.terminal.ManualTerminalModule.create(
            appContext,
            executionOwnership,
            profileStore,
            directoryResolver = { reference ->
                val path =
                    if (reference.startsWith("scope:")) {
                        FileScopePath.fromModelReference(reference)
                    } else {
                        // Drawer terminals own a stable directory independent of chat selection.
                        val relative = FileScopePath("app", reference).relativePath
                        FileScopePath("app", listOf("terminal", relative).filter(String::isNotEmpty).joinToString("/"))
                    }
                resolveFileScopePath(path, directScopeRoots).toFile().also { target ->
                    val supported = directWorkspaceRoots().map { it.toPath() }
                    require(supported.any { target.canonicalFile.toPath().startsWith(it) }) {
                        appContext.getString(com.hilex.app.R.string.workspace_local_backend_unavailable)
                    }
                    if (!reference.startsWith("scope:")) check(target.isDirectory || target.mkdirs())
                }
            },
        )

    @Suppress("SENSELESS_COMPARISON")
    override val shellRepository: ShellRepository =
        FakeShellRepository(terminalAvailable = manualTerminal != null)

    override val runControlStore: RunControlStore =
        PersistedRunControlStore(PrefsLineStore(context, PREFS_NAME, synchronous = true))
    override val lanScopeStore =
        com.hilex.app.network.LanScopeStore(
            PrefsLineStore(context, "helix-lan-scopes", synchronous = true),
            { profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED },
        )

    private val resourceGate =
        AndroidResourceGate(PlatformDeviceResourceProbe(context.applicationContext as Application))

    override val firstLaunch: FirstLaunchStore = FirstLaunchStore(lineStore)

    private val idGenerator: IdGenerator = RandomIdGenerator()

    /**
     * Request-time credential resolution (HXA-025 seam): the Keystore secret is
     * read when the wire request is built — never at UI construction, never
     * into UI state (NFR-007). Keyless providers use the fixed non-secret
     * placeholder (their servers ignore the auth header).
     */
    private val credentials: CredentialLookup =
        CredentialLookup { alias ->
            if (alias.value == ProviderFactory.NO_KEY_ALIAS) {
                ProviderFactory.NO_KEY_PLACEHOLDER
            } else {
                storage.secrets.get(alias)
            }
        }

    /**
     * The production image source for the protocol adapters (HXA-055): session-bound,
     * hash-verified app-private artifacts + the reserved 1x1 vision-probe image. Lazy AND
     * handed to the factory as a supplier: it depends on [workspaceStore], which is declared
     * later in this container, so the source must never be materialized during container
     * construction — only at stream time, when a message actually carries an image.
     */
    private val visionImageSource: ArtifactVisionImageSource get() = toolVision.imageSource

    private val providerContextSettings =
        com.hilex.app.provider
            .ProviderContextSettingsStore(providerLines)

    private val debugCustomApis =
        com.hilex.app.provider.DebugCustomApiStore(
            providerLines,
            appContext.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0,
        )

    private val localModels =
        com.hilex.app.localmodel
            .LocalModelService(appContext, storage) { config ->
                (providerContextSettings.read(config.id, config.transport.cacheKey, config.model).manualWindow ?: 4096L)
                    .coerceIn(1024L, 32768L)
                    .toInt()
            }

    override val providerService: ProviderService =
        run {
            com.hilex.app.provider.BuiltInModelRegistration
                .ensureRegistered(storage)
            SubscriptionProviderModule.ensureRegistered(storage)
            ProviderService(
                storage = storage,
                localModels = localModels,
                managedAccountsEnabled = SubscriptionProviderModule.providerIds.isNotEmpty(),
                factory =
                    productionProviderFactory(
                        appContext,
                        account,
                        credentials,
                        localModels,
                        debugCustomApis,
                    ) { visionImageSource },
                testStatus =
                    ProviderTestStatusStore(providerLines) {
                        account.identity
                    },
                debugCustomApis = debugCustomApis,
                contextSettingsStore = providerContextSettings,
                idGenerator = { idGenerator.next() },
                managed =
                    ManagedProviderHooks(
                        providerIds = SubscriptionProviderModule.providerIds,
                        isManaged = SubscriptionProviderModule::isManaged,
                        account = { SubscriptionProviderModule.accountState(appContext, it) },
                        accounts = { SubscriptionProviderModule.accountStates(appContext) },
                        probe = SubscriptionProviderModule::probe,
                        openAccount = { providerId ->
                            SubscriptionProviderModule.openAccount(appContext, providerId)
                        },
                    ),
            )
        }

    /**
     * Capability Center (HXA-032, doc 9 section 2): [SystemCapabilityResolver] queries the real
     * system state on every check; [StorageCapabilityGrantRecorder] writes the result to
     * `capability_grants` for audit only — the stored rows never replace the execution-time
     * check (doc 02 section 9.1).
     */
    override val capabilityCenter: CapabilityCenter =
        CapabilityCenter(
            SystemCapabilityResolver(context),
            StorageCapabilityGrantRecorder(storage),
        )

    // --- HXA-036: the tool pipeline (dispatcher + storage-backed approval broker + audit sink) ---

    /** One process clock shared by the chat service, the policy engine, the broker and the sink. */
    private val appClock: SystemClock = SystemClock()

    // --- HXA-066: dataSync foreground service for user-initiated transport / file processing ---

    /** App-lifetime scope that observes the chat screen to drive the dataSync foreground service. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        com.hilex.app.diagnostics.DiagnosticArchives.bindMaintenance {
            sessionExport.cleanupExpiredLocalStaging()
        }
    }

    private val dataSyncLauncher = AndroidForegroundServiceLauncher(context.applicationContext)

    private val dataSyncController =
        DataSyncForegroundController(dataSyncLauncher) {
            chatService.stopContinuousGoals("FGS_START_REJECTED")
            taskDashboard.tasks.value.filter { it.running && it.goalId == null }.forEach {
                chatService.stopTask(it.id, systemReason = "FGS_START_REJECTED")
            }
        }

    private val toolRegistry: ToolRegistry =
        ToolRegistry(
            hostImplementationRevision = "${context.packageName}:${context.packageManager.getPackageInfo(
                context.packageName,
                0,
            ).lastUpdateTime}",
        )

    private val skillsRoot: Path = java.io.File(context.filesDir, "skills").toPath()

    override val skillImportService: SkillImportService =
        SkillImportService(skillsRoot.resolve("staging"))

    private val pluginCatalog: com.hilex.app.plugin.PluginCatalog =
        com.hilex.app.plugin
            .PluginCatalog(storage) { plugin -> pluginRegistry.validateSelection(plugin) }

    private val documentSnapshots by lazy {
        com.hilex.app.documents
            .RoomDocumentSnapshots(storage, workspaceStore)
    }

    override val pluginRegistry: com.hilex.extensions.plugin.PluginRegistry =
        com.hilex.extensions.plugin.PluginRegistry(
            toolRegistry,
            com.hilex.app.plugin
                .RoomNativePluginCatalog(pluginCatalog, setOf(com.hilex.extensions.browser.BrowserPlugin.PLUGIN_ID)),
        )

    override val skillRepository: SkillRepository =
        SkillRepository(
            snapshotsRoot = skillsRoot.resolve("snapshots"),
            stateFile = skillsRoot.resolve("enablement.txt"),
            trashRoot = skillsRoot.resolve("trash"),
            builtIns =
                com.hilex.app.skills
                    .bundledSkills(context),
            sourceAvailable = { key, session ->
                pluginCatalog.skillAvailable(key, session) && pluginRegistry.skillAvailable(key, session)
            },
            contributedDocuments = pluginRegistry::skillDocuments,
            independentlySelectable = pluginCatalog::independentlyInstalled,
            pluginAvailable = pluginCatalog::pluginSkillAvailable,
            expertEnablement = pluginCatalog::expertSkillSelected,
            metadataLock = pluginCatalog.mutationLock,
            userActivations = { session, turn ->
                storage.sessionInputs.skillActivations(session, turn).map { activation ->
                    com.hilex.extensions.skills.UserSkillActivation(
                        com.hilex.extensions.skills.SkillKey(
                            com.hilex.extensions.skills.SkillSource
                                .valueOf(activation.source),
                            activation.name,
                            activation.snapshotHash,
                            activation.ownerId,
                        ),
                        activation.arguments,
                    )
                }
            },
            beforeRemove = { key ->
                require(pluginCatalog.list().none { key in it.skills }) { "SKILL_REFERENCED_BY_CONNECTOR" }
            },
        )

    /**
     * The app's own workspace scope (HXA-042): a fixed scope id whose root is the app-private
     * `workspaces/app` directory. The SAF import pipeline (HXA-044) also targets this scope's
     * `input/` region.
     * The root is created lazily on first use and never handed to the model (doc 10).
     */
    private val appScopeRoot: Path =
        java.io.File(context.filesDir, "workspaces/app").toPath().also {
            java.nio.file.Files
                .createDirectories(it)
        }

    private val sharedStorage = SharedStorageAccess(context.applicationContext)
    private val directScopeRoots =
        ScopeRootResolver { scope ->
            when {
                scope == APP_SCOPE_ID -> appScopeRoot
                SharedStorageAccess.isScope(scope) -> sharedStorage.resolveRoot(scope)
                else -> throw ScopeNotAvailable("unknown scope: $scope")
            }
        }

    private val sessionWorkspaces: com.hilex.app.chat.SessionWorkspaceService =
        com.hilex.app.chat.SessionWorkspaceService(
            storage.workspaces,
            directScopeRoots,
        ) { path ->
            documentBackends.raw(path.scopeId).directoryIdentity(path.relativePath)
        }

    /** Dynamic OS grant and catalog lookup; scope resolution independently checks the selected resource. */
    private fun directWorkspaceRoots(): List<java.io.File> =
        listOf("app", "managed").map { java.io.File(appContext.filesDir.canonicalFile, "workspaces/$it") } +
            sharedStorage.directories().map { it.path.toFile().canonicalFile }

    private val fileIdentity =
        com.hilex.app.application.tools
            .BoundFileIdentity(sessionWorkspaces::sharedFileIdentity)

    private val scopeRoots = ScopeRootResolver(sessionWorkspaces::resolveRoot)

    init {
        com.hilex.app.infrastructure.chat
            .AttachmentOrphanRecovery(
                sessionWorkspaces.resolveRoot(APP_SCOPE_ID),
                storage.artifacts::referenceCount,
                onFailure = { android.util.Log.w("HelixAttachments", "Orphan recovery retained an entry", it) },
            ).recover()
    }

    private val documentBackends: AppDocumentBackends =
        AppDocumentBackends(context, { storage.workspaces.find(it)?.backend == "SAF" }, sessionWorkspaces::source)

    private fun workspaceWritable(scope: String): Boolean =
        runCatching {
            val resource = requireNotNull(storage.workspaces.find(scope))
            if (resource.backend == "SAF") {
                val source = sessionWorkspaces.source(FileScopePath(scope, ""))
                documentBackends.raw(source.scopeId).supportsMutation(source.relativePath)
            } else {
                checkSharedWriteAccess(scope)
                java.nio.file.Files
                    .isWritable(sessionWorkspaces.resolveRoot(scope))
            }
        }.getOrDefault(false)

    private fun workspaceMetadata(scope: String): Path? =
        if (SharedStorageAccess.isScope(scope) || storage.workspaces.find(scope) != null || scope.startsWith("saf-")) {
            java.io.File(appContext.filesDir, "workspace-metadata/$scope").toPath()
        } else {
            null
        }

    private fun checkSharedWriteAccess(scope: String) {
        val resource = storage.workspaces.find(scope)
        val sourceScope =
            if (resource?.ownership == "EXTERNAL" && resource.backend == "PATH") {
                FileScopePath.fromModelReference(resource.locator).scopeId
            } else {
                scope
            }
        if (SharedStorageAccess.isScope(sourceScope) && !sharedStorage.isWritable(sourceScope)) {
            throw ScopeNotAvailable("Shared storage is read-only, unavailable, or write permission was revoked")
        }
    }

    private val workspaceStore: WorkspaceArtifactStore =
        WorkspaceArtifactStore(
            scopeRoots,
            documentBackend = documentBackends::select,
            metadataRoot = ::workspaceMetadata,
            checkWriteAccess = ::checkSharedWriteAccess,
            atomicCreate = ::publishNewWorkspaceFile,
            externalScope = { SharedStorageAccess.isScope(it) || storage.workspaces.find(it)?.ownership == "EXTERNAL" },
        ).also { it.ensureLayout(APP_SCOPE_ID) }

    override val skillAuthoringService =
        com.hilex.app.skills.SkillAuthoringService(
            workspaceStore,
            skillImportService,
            java.io.File(context.cacheDir, "skill-authoring").toPath(),
        )

    override val skillInstallationService =
        com.hilex.app.skills.SkillInstallationService(
            skillAuthoringService,
            skillImportService,
            skillRepository,
            java.io.File(context.filesDir, "skills/snapshots").toPath(),
        )

    override val connectorInstallationService =
        com.hilex.app.plugin.PluginInstallationService(
            workspaceStore,
            java.io.File(context.cacheDir, "connector-installation").toPath(),
            { pluginService },
        )

    /**
     * The main-process QuickJS execution client (HXA-053): a stateless Binder façade that binds
     * the non-exported one-shot [com.hilex.runtime.quickjs.JsExecutionService] per execution.
     * Constructed once for the process; the Service manifest entry ships with :runtime:quickjs
     * and merges into both variants. The QuickJS tool executes through it on the dispatcher's
     * (never main) executor thread.
     */
    private val jsExecutionClient: JsExecutionClient = JsExecutionClient(context)
    internal val javascriptRuntime = SessionRuntimeTools(jsExecutionClient)
    private val nativeRecovery by lazy {
        com.hilex.app.chat
            .NativeJavascriptRecovery(executionOwnership, jsExecutionClient, appScope)
    }
    override val userQuestions by lazy {
        com.hilex.app.chat
            .UserQuestionService(storage)
    }

    /**
     * The persisted SAF tree grant registry (HXA-044/HXA-057): one shared [SafGrantStore] under the
     * app-private `workspaces/` directory, used by BOTH the SAF import/export bundle and the SAF
     * tree scope service. The `content://` URIs it holds never reach the model (doc 10: 模型只看到
     * scopeId).
     */
    private val fileServices =
        AppFileServices(
            context,
            workspaceStore,
            scopeRoots,
            APP_SCOPE_ID,
            appContext::resolveLocalized,
            checkSharedWriteAccess = ::checkSharedWriteAccess,
            rootOperations = RootFileModule.create(context),
            documents = documentBackends,
            workspaceWritable = ::workspaceWritable,
            workspaceCleanup = { scope ->
                val cleanup = {
                    com.hilex.app.files.WorkspaceCleanupAdmission(executionOwnership).run {
                        storage.workspaceCleanup.cleanup(scope) {
                            val metadata = workspaceMetadata(scope)
                            metadata != null &&
                                java.nio.file.Files
                                    .exists(metadata) &&
                                java.nio.file.Files.walk(metadata).use { paths ->
                                    paths.anyMatch { path ->
                                        !java.nio.file.Files
                                            .isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                    }
                                }
                        }
                    }
                }
                val terminal = manualTerminal
                if (terminal == null) {
                    cleanup()
                } else {
                    terminal.withWorkspaceCleanup(storage.workspaces.managedDirectory(scope).toFile(), cleanup)
                }
            },
            workspaceSources = {
                com.hilex.app.files
                    .workspaceFileSources(storage, ::workspaceWritable)
            },
        )
    override val safTree: SafTreeScopeService get() = fileServices.safTree
    override val featureFiles: FeatureFiles get() = fileServices.featureFiles
    override val fileManager: FileManagerService get() = fileServices.fileManager

    /**
     * The browser facade (HXA-060). App-scoped on purpose: the tab state machine outlives
     * activity recreation; the (main-thread) WebViews it owns are destroyed by the activity's
     * onDestroy and rebuilt lazily on the next navigation.
     */
    override val browser: BrowserController = BrowserController(context)

    override val projects by lazy {
        com.hilex.app.projects
            .ProjectService(
                storage,
                com.hilex.app.projects.projectDirectoryAccess(
                    storage.workspaces,
                    sessionWorkspaces,
                    directScopeRoots,
                    documentBackends::raw,
                    fileServices::verifiedLocalDirectory,
                    com.hilex.app.projects
                        .PublicHelixRoot(appContext, this)::primaryLocation,
                ),
            )
    }

    override val memory =
        com.hilex.app.memory
            .createMemoryService(
                context,
                project = { sessionId ->
                    storage.projects.forSession(sessionId)?.id?.let {
                        com.hilex.core.workspace.memory
                            .ProjectMemoryScopeKey(it)
                    }
                },
                projectForTool = { sessionId, turnId, toolCallId ->
                    storage.projects.forTool(sessionId, turnId, toolCallId)?.id?.let {
                        com.hilex.core.workspace.memory
                            .ProjectMemoryScopeKey(it)
                    }
                },
            )

    private val toolVision by lazy {
        com.hilex.app.vision.ToolVisionServices(
            storage,
            workspaceStore,
            scopeRoots,
            APP_SCOPE_ID,
            java.io.File(context.cacheDir, "tool-image-preparation"),
            appClock,
            providerService,
        ) { toolVisionConsent }
    }

    init {
        // Initialize localized Developer scope labels.
        // The first real tool (HXA-035): `time_now` — the canonical L0 no-approval path.
        TimeNowTool.register(toolRegistry, appClock)
        com.hilex.app.memory.MemoryTools
            .register(toolRegistry, memory)
        com.hilex.app.session.SessionDelegationTool
            .register(toolRegistry) { sessionDelegationService }
        com.hilex.app.session.SessionCreationTool
            .register(toolRegistry) { sessionCreationService }
        com.hilex.app.chat.SessionTools
            .register(
                toolRegistry,
                storage.sessionHistory,
                onRenamed = { chatService.refreshSessions() },
                accessRepository = storage.sessionAccess,
            )
        com.hilex.app.goal.GoalLifecycleTools
            .register(
                toolRegistry,
                executionOwnership::metadataExecutor,
            ) { conversation.goalRuntime.executeGoalTool(it) }
        com.hilex.app.goal.GoalReportTool
            .register(toolRegistry, storage, executionOwnership::metadataExecutor)
        // HX2-05: `plan_submit` — Plan mode's structured termination tool; persists the
        // versioned PlanArtifact REVIEW_REQUIRED through the same repository the review
        // loop (ChatService.planReview) drives.
        com.hilex.app.plan.PlanTools
            .register(toolRegistry, storage.plans, {
                idGenerator.next()
            }, executionOwnership::metadataExecutor)
        // HX2-07: `todo_write` — the model's working-memory ledger; read-only L0 echo whose
        // durable record is the dispatcher's own tool-call row (like `goal_report`).
        com.hilex.app.todo.TodoWriteTool
            .register(toolRegistry, executionOwnership::metadataExecutor)
        // HXA-095: developer registers only the five high-level Root reads; consumer is a
        // flavor-local no-op and therefore has neither libsu classes nor Root descriptors.
        RootModule.register(context, appClock, toolRegistry)
        // HXA-097: developer exposes the accepted snapshot/token/action contracts; consumer
        // remains a flavor-local no-op with no Accessibility tool descriptors.
        AutomationModule.register(
            context,
            pluginRegistry,
            toolVision.imagePublisher,
            readConfiguration = mobileUseLines::lines,
            writeConfiguration = mobileUseLines::setLines,
            selectionId = { session -> pluginCatalog.selectionId(session, "mobile-use") },
            taskHost =
                com.hilex.app.plugin
                    .PluginTaskHostAdapter(
                        context,
                        { session, turn -> toolVisionConsent.hasPending(session, turn) },
                        com.hilex.app.plugin.PluginTaskAccess(
                            task = { identity ->
                                taskDashboard.tasks.value
                                    .singleOrNull {
                                        it.id == identity.turnId && it.sessionId == identity.conversationId
                                    }?.let { task ->
                                        com.hilex.app.plugin.PluginTaskState(
                                            task.state,
                                            task.running,
                                            if (task.running) chatService.nativeApprovals(task.id) else emptyList(),
                                        )
                                    }
                            },
                            conversationVisible = { chatService.conversationVisible },
                            reviewApproval = { task, approval, approve ->
                                chatService.reviewNativeApproval(task.conversationId, task.turnId, approval, approve)
                            },
                            requestStop = { task -> chatService.takeOverTask(task.conversationId, task.turnId) },
                        ),
                    ),
            conversationExists = { storage.sessions.find(it) != null },
            callActive = { session, turn ->
                storage.turns.find(turn)?.let { row ->
                    val state =
                        com.hilex.core.model.TurnState.entries
                            .singleOrNull { it.name == row.state }
                    row.sessionId == session && row.pauseRequestedAt == null &&
                        state != com.hilex.core.model.TurnState.CANCELLING &&
                        state?.canBecomeInterruptedOnProcessDeath() == true
                } == true
            },
            displayPresentation = { chatService.publishDisplayExecution(it) },
        )
        // HXA-076/097: Skill discovery/activation/resource/enablement/removal run through the same
        // Dispatcher/Policy/Approval/Audit pipeline. Built-ins are instruction-only; their text
        // and allowed-tools hints cannot register tools or grant authority.
        SkillTools.registerAll(toolRegistry, skillRepository)
        com.hilex.app.skills.SkillAuthoringTools
            .register(toolRegistry, skillAuthoringService)
        com.hilex.app.skills.SkillInstallationTools.register(
            toolRegistry,
            skillInstallationService,
        )
        com.hilex.app.plugin.PluginInstallationTools.register(
            toolRegistry,
            connectorInstallationService,
        )
        // Tool writes register their artifacts through the sink (doc 02 §8): the file is
        // published first, then the artifacts row is re-verified on disk and stamped with the
        // writing session/turn — the same file-first contract as the A2A import path.
        AppWorkspaceTools.register(
            toolRegistry,
            workspaceStore,
            toolVision.artifactSink,
        )
        toolVision.registerTools(toolRegistry)
        val documentParser =
            com.hilex.app.documents
                .AndroidDocumentParser(context, documentSnapshots::file)
        val officeEdits =
            com.hilex.app.documents.OfficeTextExport(
                workspaceStore,
                context.cacheDir,
                ownsTurn = { session, turn -> storage.turns.resolve(turn).sessionId == session },
                register = toolVision.artifactSink::registerAndGetId,
                edit = documentParser::editOffice,
                resolveSource = sessionWorkspaces::source,
            )
        pluginRegistry.register(
            com.hilex.extensions.documents.DocumentsPlugin(
                context,
                documentSnapshots,
                documentParser,
                toolVision.imagePublisher,
                com.hilex.app.documents.HtmlPdfExport(
                    workspaceStore,
                    context.cacheDir,
                    ownsTurn = { session, turn -> storage.turns.resolve(turn).sessionId == session },
                    register = toolVision.artifactSink::registerAndGetId,
                    render = { html, output ->
                        com.hilex.app.documents
                            .renderHtmlPdf(context, html, output)
                    },
                ),
                officeEdits,
            ),
        )
        pluginRegistry.register(
            com.hilex.extensions.browser.BrowserPlugin(
                context,
                BrowserToolBridgeImpl(browser, workspaceStore, APP_SCOPE_ID),
                toolVision.preparation,
            ),
        )
        // HXA-053: the isolated QuickJS tool. Registered for BOTH consumer and developer
        // (ADR-0013: Standard is the complete product; QuickJS is APK-embedded, no native
        // download). L2 CODE_EXECUTION on the platform's single-concurrency QuickJS lane.
        val scriptBridge =
            com.hilex.app.runtimebridge.ScriptBridgeProvider(
                context,
                storage,
                {
                    parent,
                    id,
                    tool,
                    args,
                    cancel,
                    ->
                    toolExecution.dispatchScriptToolCall(parent, id, tool, args, cancel)
                },
                { job, pid, uid -> ProotToolModule.scriptJobPeer(context, job, pid, uid) },
                { job -> ProotToolModule.scriptJobActive(context, job) },
            )
        registerSessionRuntimeTools(toolRegistry, javascriptRuntime, userQuestions, executionOwnership, scriptBridge) {
            nativeRecovery.observe()
        }
        // HXA-085: the PRoot `bash` tool (developer flavor only; the consumer
        // no-op registers nothing). Registration does NO bind and starts NO process
        // (ADR-0007): the availability gate runs per execution, and the only bind paths
        // are the user-click zero-Job verification and the approved job's own cold bind.
        ProotToolModule.registerTools(
            context,
            toolRegistry,
            storage,
            executionOwnership,
            { chatService },
            scope = appScope,
            resolveWorkspacePath = { path -> resolveFileScopePath(path, scopeRoots).toFile() },
            allowedWorkspaceRoots = ::directWorkspaceRoots,
            bridgeDecorator = {
                com.hilex.app.runtimebridge
                    .ScriptToolBridgeExecutor(it, scriptBridge)
            },
            skills = skillRepository,
        )
        com.hilex.app.provider.ProviderSetupTool
            .register(toolRegistry)
        com.hilex.app.settings.HelixSettingsTool
            .register(toolRegistry) { this }
        AppAndroidTools.register(
            context,
            toolRegistry,
            object : EgressPolicyProvider {
                override fun current(): EgressPolicy = EgressPolicy(profileStore.profile, lanScopeStore.current())
            },
            storage,
        )
        com.hilex.app.tool.DeviceFileTools.register(
            toolRegistry,
            com.hilex.app.tool
                .DeviceFileHandoff(context, workspaceStore),
        )
    }

    /**
     * The broker publishes approval cards to the chat service. The holder breaks the
     * construction cycle (the broker is built before the chat service that renders its
     * cards); application startup installs the sink after the full graph is constructed.
     */
    private val approvalCardSink: ApprovalCardSinkHolder = ApprovalCardSinkHolder()

    /**
     * The production approval broker (roadmap HXA-036): pending records with the full
     * binding hash + 24h window, the UI-decided [decide], and the HXA-034 mint/consume
     * guards as the ONLY path to a typed proof (ADR-0005: no auto-approve path exists).
     */
    override val toolPipeline: ToolPipeline =
        run {
            val broker =
                StorageApprovalBroker(
                    approvals = storage.approvals,
                    clock = appClock,
                    idGenerator = { idGenerator.next() },
                    cardSink = { approvalId, request ->
                        approvalCardSink.deliver(approvalId, request)
                    },
                )
            val auditSink = StorageAuditSink(storage)
            // HXA-209 B3: the additive session-permission + tool-availability path. ONE service
            // instance backs both dispatcher seams (config + availability), and the shared
            // disabled predicate feeds the model schema, the search window and the execution
            // entry through ToolPipeline.disabledToolFilter, so a disable can never be visible
            // on one surface and refused on another (ADR section 1.1).
            // HXA-209 C1/C2: the session's trusted workspace is the ONE workspace anchor for
            // the availability read — the dispatcher's execution entry and the exposure
            // predicate both resolve through it, so a WORKSPACE-scope disable can never be
            // visible on one surface and missed on another (ADR section 1.1).
            val sessionWorkspace: (String) -> String? = { sessionId ->
                storage.sessions
                    .find(sessionId)
                    ?.let { it.directoryRef ?: APP_SCOPE_ID }
            }
            val sessionPermissions =
                SessionPermissionService(
                    storage.sessionPermissionConfigs,
                    storage.toolAvailability,
                    sessionWorkspace,
                    pluginCatalog::sourceAvailable,
                )
            val effectClassifier =
                SessionToolEffectClassifier(
                    sessionWorkspace,
                    documentSource = documentSnapshots::sourcePath,
                    fileIdentity = fileIdentity,
                )
            val disabledToolFilter: (String, ToolDescriptor) -> Boolean = { sessionId, descriptor ->
                val states =
                    sessionPermissions.statesFor(
                        descriptor.origin.canonicalOf(),
                        descriptor.name.value,
                        sessionId,
                        null, // SessionPermissionService resolves the session workspace once.
                    )
                effectiveAvailability(states.global, states.workspace, states.session) !=
                    ToolAvailabilityState.DISABLED
            }
            val dispatcher =
                ToolDispatcher(
                    clock = appClock,
                    registry = toolRegistry,
                    capabilityCenter = capabilityCenter,
                    policyEngine = PolicyEngine(appClock),
                    approvals = broker,
                    audit = auditSink,
                    observations = com.hilex.app.diagnostics.runObservationSink,
                    // ADVANCED high-sensitivity egress rules (HXA-068, ADR-0005/0012): rehydrated
                    // from Room on every evaluation. [LiveEgressRules.current] is the single
                    // fail-closed gate — it hands the engine the full bound set ONLY while the
                    // current profile is ADVANCED (a Standard profile, or a consumer build which
                    // can never be ADVANCED, yields nothing), and yields NOTHING when the store
                    // cannot be read or holds a corrupt row, so neither a profile switch nor
                    // storage corruption ever auto-approves a possibly-wrong rule.
                    ruleProvider = {
                        LiveEgressRules.current(profileStore.profile) {
                            storage.highSensitivityRules.all().map { it.rule }
                        }
                    },
                    // HXA-209 (B3 wired, B4 final): the session-permission stage is the single card
                    // driver — config, availability and effect classification compile to one
                    // config through one resolver (ADR-PERMISSIONS-001 section 2); all three
                    // seams are wired together (required by the dispatcher's init contract).
                    sessionPermissions = sessionPermissions,
                    toolAvailability = sessionPermissions,
                    effectClassifier = effectClassifier,
                    executionOwnership = executionOwnership,
                )
            // CPU-sized admission within the existing four-worker pool; live background/memory/
            // thermal facts reduce new admissions without changing approval or result ordering.
            val scheduler =
                ToolScheduler(
                    clock = appClock,
                    dispatcher = dispatcher,
                    registry = toolRegistry,
                    maxConcurrency = ToolScheduler.HARD_MAX_CONCURRENCY,
                    resourceGate = resourceGate::allowance,
                )
            ToolPipeline(
                toolRegistry,
                dispatcher,
                broker,
                auditSink,
                scheduler,
                plugins = pluginRegistry,
                disabledToolFilter = disabledToolFilter,
                skills = skillRepository,
                pluginPromptContext = { session, turn -> pluginService.promptContext(session, turn) },
                mcpEndpointAliases = { pluginCatalog.list().mcpEndpointAliases() },
            ).also {
                com.hilex.app.chat.ToolResultReadTool
                    .register(it, storage)
                it.mcpDiscovery.register(toolRegistry, executionOwnership::metadataExecutor)
            }
        }

    /**
     * The session-authorization WRITE service (HXA-209 D, ADR-PERMISSIONS-001 section 5): the
     * settings UI's ONLY path to a mode / rule-set / tool-availability change. It shares the
     * SAME B2 repositories the read path ([SessionPermissionService]) reads, so a write is
     * linearized against execution starts by the single-row atomic upsert + monotonic revision
     * (section 4: an approval WAIT holds no mode write lock). JSONL observes the change after
     * the outer Room transaction commits. Storage failures propagate to the caller.
     */
    override val sessionPermissionEdit: SessionPermissionEditService =
        SessionPermissionEditService(
            configs = storage.sessionPermissionConfigs,
            transaction = storage::withTransaction,
            availability = storage.toolAvailability,
            afterCommit = storage::afterCommit,
            observeChange = ::recordAuthorizationChange,
        )

    override val turnEngine: com.hilex.core.agent.runtime.TurnEngine by lazy {
        com.hilex.app.infrastructure.agent.createRoomTurnEngine(
            storage = storage,
            clock = appClock,
            idGenerator = { idGenerator.next() },
            beforeAdmission = {
                check(
                    !com.hilex.app.backup.ProfileReplacement
                        .pending(appContext),
                ) { "RESTORE_RESTART_REQUIRED" }
            },
        )
    }

    override val toolEffectReviewService: com.hilex.app.review.ToolEffectReviewService by lazy {
        com.hilex.app.review.ToolEffectReviewService(
            storage = storage,
            clock = appClock,
            turnEngine = turnEngine,
        )
    }

    override val commandOutputSearch: CommandOutputSearch = CommandOutputSearch(storage)

    private val mcpArtifacts =
        com.hilex.app.mcp.McpResourceArtifactPublisher(
            workspaceStore,
            toolVision.artifactSink,
            APP_SCOPE_ID,
        ) { session, turn -> storage.turns.resolve(turn).sessionId == session }

    override val mcpService: McpAppService =
        McpAppService(
            storage = McpStorageBridge(storage),
            publishResourceBlob = mcpArtifacts::publish,
            media =
                com.hilex.extensions.mcp.McpResultMedia(
                    publish = { call, blob, index ->
                        mcpArtifacts.publish(call, blob, index) { session, path ->
                            val registered = storage.artifacts.findBySessionAndPath(session, path.toModelReference())
                            if (registered == null) {
                                val file = resolveFileScopePath(path, scopeRoots)
                                Files.deleteIfExists(file)
                            }
                        }
                    },
                    prepareImage = toolVision.preparation::prepareForResult,
                ),
            prepareCredential = { config -> mcpOAuthCoordinator.prepareCredential(config) },
            sourceAvailable = pluginCatalog::endpointAvailable,
            profile = { profileStore.profile },
            lanScopes = lanScopeStore::current,
            registry = toolRegistry,
        ).also { service ->
            toolPipeline.installMcpFactsProvider(service::dispatchFacts)
        }

    override val mcpOAuthCoordinator: com.hilex.app.mcp.oauth.McpOAuthCoordinator by lazy {
        val gate =
            com.hilex.extensions.mcp.McpSsrfEndpointGate(
                { profileStore.profile },
                lanScopeStore::current,
            )
        val oauthClient =
            com.hilex.extensions.mcp.oauth
                .McpOAuthClient(gate)
        val attemptStore =
            com.hilex.app.mcp.oauth.McpOAuthAttemptStore(
                java.io.File(context.filesDir, "mcp_oauth_attempts"),
                storage.secrets,
            )
        com.hilex.app.mcp.oauth
            .McpOAuthCoordinator(storage.secrets, attemptStore, oauthClient, context.packageName)
    }

    override val pluginService by lazy {
        com.hilex.app.plugin.PluginService(
            context,
            storage,
            mcpService,
            skillImportService,
            skillRepository,
            mcpOAuthCoordinator,
            pluginCatalog,
            nativeRegistry = pluginRegistry,
            browserHostAvailable = browser::hostAvailable,
            toolNames = {
                toolRegistry
                    .snapshot()
                    .filter {
                        it.descriptor.origin ==
                            com.hilex.tools.framework.ToolOrigin.BuiltInOrigin
                    }.map { it.descriptor.name.value }
                    .toSet()
            },
        )
    }

    override val marketplaceService by lazy {
        com.hilex.app.marketplace.MarketplaceService(
            pluginService,
            skillRepository,
            com.hilex.app.marketplace
                .MarketplaceSourceStore(appContext.filesDir.toPath().resolve("marketplaces")),
        )
    }

    override val a2aService: A2aAppService =
        A2aAppService(
            storage = A2aStorageBridge(storage),
            registry = toolRegistry,
            runner =
                A2aTaskRunner(
                    storage = storage,
                    workspace = workspaceStore,
                    workspaceScopeId = APP_SCOPE_ID,
                    resolveWorkspaceFile = { path -> resolveFileScopePath(path, scopeRoots).toFile() },
                    client = A2aClients.task(),
                ),
        ).also { service ->
            toolPipeline.installA2aFactsProvider(service::dispatchFacts)
        }

    /**
     * The chat-attachment staging seams (HXA-049, ADR-0014): the EXISTING one-time private SAF
     * import over the shared [featureFiles] pipeline, the source-metadata reader, the app
     * workspace scope the attachments pin into, and the containment-enforced scope-path resolver.
     * [AttachmentStagingSupport.resolveWorkspacePath] returns a REAL path consumed ONLY inside
     * the chat service for hashing / re-materialization — it never reaches UI, logs or the model.
     */
    private val attachmentStaging: AttachmentStagingSupport =
        AttachmentStagingSupport(
            importer = AttachmentImporter(featureFiles.importPipeline),
            workspaceScopeId = APP_SCOPE_ID,
            sourceMetadata = featureFiles.metadataReader::metadata,
            resolveWorkspacePath = { scopePath -> resolveFileScopePath(scopePath, scopeRoots) },
            openPreviewSource = featureFiles.sourceOpener::openStream,
            releaseCopiedSource = com.hilex.app.infrastructure.chat
                .CopiedCameraSource(context)::release,
        )

    private val scheduledModelGuard =
        com.hilex.app.scheduled
            .ScheduledModelRequestGuard()

    override val scheduledAgents by lazy {
        val ledger =
            com.hilex.core.storage.scheduled
                .ScheduledAgentStore(appContext)
        com.hilex.app.scheduled.ScheduledAgentService(
            ledger,
            com.hilex.app.scheduled.RuntimeScheduledAgentExecution(
                storage,
                providerService,
                agentRuntime,
                scheduledModelGuard,
                chatService::stopScheduledTurn,
                turnEngine,
                toolPipeline,
                ledger,
            ),
            com.hilex.app.scheduled
                .AndroidScheduledAgentWake(appContext),
        )
    }

    private val conversation =
        com.hilex.app.composition.ConversationComposition(
            defaultNativeJavascript = com.hilex.runtime.quickjs
                .JsNativeAccessSettings(context)::enabled,
            fileIdentity = fileIdentity,
            absoluteFilePaths =
                com.hilex.app.application.tools.AbsoluteFileToolPath(
                    volumeRoots = { sharedStorage.directories().associate { it.scopeId to it.path } },
                    primaryStorage = sharedStorage::root,
                    currentRoot = sessionWorkspaces::currentFileRoot,
                ),
            scheduledModelGuard = scheduledModelGuard,
            nativeWebSearchEnabled = {
                com.hilex.app.search.WebSearchSettings
                    .create(context, storage.secrets)
                    .nativeOpenAiEnabled
            },
            knowledgeReferences = knowledge.references,
            knowledgeNotes = knowledge.noteService,
            storage = storage,
            providerService = providerService,
            profileStore = profileStore,
            runControlStore = runControlStore,
            conversationLaunchStore = LineConversationLaunchStore(lineStore),
            lanScopes = lanScopeStore::current,
            clock = appClock,
            idGenerator = { idGenerator.next() },
            turnEngine = turnEngine,
            toolPipeline = toolPipeline,
            attachmentStaging = attachmentStaging,
            mobileScreenScope = { id ->
                if (storage.sessions.find(id) != null) {
                    pluginRegistry
                        .imageScopes(
                            id,
                        ).filterIsInstance<com.hilex.core.policy.AutomationSessionScope>()
                        .singleOrNull()
                } else {
                    null
                }
            },
            mobileScreenSources = mobileUseLines,
            // P1 (research doc section 8): the session workspace's project-instruction file
            // (AGENTS.md / CLAUDE.md / HELIX.md) becomes the goal prompt's PROJECT section; the
            // reader degrades to "" on any failure (no workspace / revoked scope / missing file).
            bindSessionDirectory = sessionWorkspaces::bind,
            memory = memory,
            projectInstructionsReader = { directory ->
                com.hilex.app.chat
                    .readProjectInstructionsText(directory, workspaceStore::readWindow)
            },
            // HXA-069: chat user-visible texts are stable ids, localized per emit (see [resolveLocalized]).
            strings = { resId, args -> appContext.resolveLocalized(resId, args) },
            subscriptionResultRecovery = { turnId, modelCallId, localOnly ->
                com.hilex.app.provider.SubscriptionProviderModule
                    .recoverInterruptedResult(context, storage, turnId, modelCallId, localOnly)
            },
            subscriptionRecovery = { turnId, modelCallId, stop ->
                com.hilex.app.provider.SubscriptionProviderModule
                    .inspectInterruptedJob(context, storage, turnId, modelCallId, stop)
            },
            goalReminderSync = { goalId ->
                com.hilex.app.goal
                    .GoalReminderReconciler(
                        storage,
                        com.hilex.app.goal.GoalReminderScheduler
                            .create(context),
                        appClock,
                    ).reconcile(goalId)
            },
        )

    override val sessionAccessService by lazy {
        com.hilex.app.session
            .SessionAccessService(storage.sessionAccess)
    }
    override val sessionDelegationService get() = conversation.sessionDelegationService
    override val sessionCreationService get() = conversation.sessionCreationService
    override val chatService: ChatService get() = conversation.chatService
    override val conversationDetails get() = conversation.conversationDetails
    override val conversationExperts get() = conversation.conversationExperts
    override val taskDashboard get() = conversation.taskDashboard
    override val toolExecution: com.hilex.app.application.tools.ToolExecution get() = conversation.toolExecution
    override val toolVisionConsent: ToolVisionConsent get() = conversation.toolVisionConsent

    // Production, UI and background producers share the exact same runtime and Engine.
    override val agentRuntime: AgentRuntime get() = conversation.agentRuntime

    override val privacyDeletionService: PrivacyDeletionService by lazy {
        PrivacyDeletionService(
            storage = storage,
            workspace = workspaceStore,
            browser = browser,
            providers = providerService,
            mcp = mcpService,
            a2a = a2aService,
            skills = skillRepository,
            chat = chatService,
            stopSessionJobs = { ProotToolModule.stopSessionJobsForDeletion(context, storage, it, executionOwnership) },
            cleanProviderEvidence = { after ->
                com.hilex.app.provider.SubscriptionProviderModule
                    .cleanReplayEvidence(context, storage, after)
            },
            cancelGoalReminder = { goalId ->
                com.hilex.app.goal.GoalReminderScheduler
                    .create(context)
                    .cancelReminder(goalId)
            },
        )
    }

    private val started =
        java.util.concurrent.atomic
            .AtomicBoolean(false)

    /** Application-owned observers start once, after the complete graph has been constructed. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        val chat = chatService
        approvalCardSink.sink = { approvalId, request ->
            val (descriptor, task) = toolExecution.onApprovalCard(approvalId, request)
            pluginRegistry.presentApproval(descriptor, task)
        }
        appScope.launch {
            chat.screen.collect { screen ->
                val turn = screen.activeTurn
                processEvidenceStore.checkpointTurn(turn?.id, turn?.id, turn?.state?.name)
            }
        }
        appScope.launch {
            chat.foregroundTransportState.collect { state -> dataSyncController.onTurnState(state) }
        }
        conversation.start()
        appScope.launch {
            account.identityState.collect {
                providerService.refresh()
                providerService.refreshBuiltInModels()
            }
        }
        appScope.launch(Dispatchers.IO) { pluginService.cleanupRetired() }
        appScope.launch(Dispatchers.IO) {
            runCatching { ProotToolModule.observeForegroundExecution(storage) }
                .onFailure { android.util.Log.e("ProotRecovery", "Original execution remains unconfirmed") }
        }
        nativeRecovery.observe()
        com.hilex.app.provider
            .startSubscriptionAcknowledgementRecovery(appContext, appScope)
    }

    private companion object {
        const val PREFS_NAME = "helix-ui"
    }
}

private fun productionProviderFactory(
    context: Context,
    account: com.hilex.app.account.AccountSession,
    credentials: com.hilex.provider.api.CredentialLookup,
    localModels: com.hilex.app.localmodel.LocalModelService,
    debugCustomApis: com.hilex.app.provider.DebugCustomApiStore,
    images: () -> com.hilex.app.provider.VisionImageSource,
) = ProviderFactory(
    credentials,
    ProviderFactory.defaultWire(),
    images,
    debuggable = context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0,
    customApiForDebug = debugCustomApis::enabled,
    builtInWire =
        com.hilex.app.account
            .BuiltInAccountWire(account),
) { config ->
    localModels.provider(config) ?: SubscriptionProviderModule.create(context, config, images)
}

/**
 * HXA-069: resolves a stable string-resource [resId] + already-localized [args] against the
 * CHOSEN app language at emit time. The app-level [appContext] does not carry the chosen
 * language (only the activity's wrapped context does), so a context is wrapped per emit from
 * the stored choice. Emits are discrete (chat blocks/terminals/tool states, file ops), never
 * per token — so the one-shot array spread is not a hot path.
 */
@Suppress("SpreadOperator") // discrete string resolve; getString's vararg API has no array overload
private fun Context.resolveLocalized(resId: Int, args: Array<out Any>): String {
    val base = this
    return AppLanguageStore
        .wrapForLocale(
            base,
            AppLanguageStore.localeListFor(AppLanguageStore.stored(base)),
        ).getString(resId, *args)
}
