package com.hilex.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.hilex.app.language.AppLanguageStore
import com.hilex.app.projects.ProjectParentDirectory
import com.hilex.app.projects.ui.ProjectConversationList
import com.hilex.app.projects.ui.projectRoute
import com.hilex.app.root.RootModule
import com.hilex.app.ui.AppAgentDefaultsScreen
import com.hilex.app.ui.AppConversationRoute
import com.hilex.app.ui.ArtifactsScreenDestination
import com.hilex.app.ui.AuditScreen
import com.hilex.app.ui.COMMAND_DETAIL_ROUTE
import com.hilex.app.ui.CONVERSATION_HISTORY_ROUTE
import com.hilex.app.ui.CONVERSATION_SEARCH_ROUTE
import com.hilex.app.ui.CONVERSATION_SETTINGS_ROUTE
import com.hilex.app.ui.CapabilitiesScreenDestination
import com.hilex.app.ui.CapabilityReadinessScreen
import com.hilex.app.ui.CommandResultDetailScreen
import com.hilex.app.ui.CompactPageHeader
import com.hilex.app.ui.ConversationDrawerState
import com.hilex.app.ui.EXPERTS_ROUTE
import com.hilex.app.ui.ExtensionsScreen
import com.hilex.app.ui.FilesScreen
import com.hilex.app.ui.FirstLaunchNoticeScreen
import com.hilex.app.ui.GitStatusScreenDestination
import com.hilex.app.ui.GroupedNavigation
import com.hilex.app.ui.ModelsConnectionsScreen
import com.hilex.app.ui.PROJECT_MANAGEMENT_ROUTE
import com.hilex.app.ui.PermissionsSafetyScreen
import com.hilex.app.ui.RuntimeSetupScreen
import com.hilex.app.ui.SETTINGS_AUDIT_ROUTE
import com.hilex.app.ui.SETTINGS_DEFAULTS_ROUTE
import com.hilex.app.ui.SETTINGS_PERMISSIONS_ROUTE
import com.hilex.app.ui.SETTINGS_STORAGE_ROUTE
import com.hilex.app.ui.SETTINGS_SYSTEM_PERMISSIONS_ROUTE
import com.hilex.app.ui.SETUP_CAPABILITIES_ROUTE
import com.hilex.app.ui.SETUP_READINESS_ROUTE
import com.hilex.app.ui.SETUP_RUNTIME_ROUTE
import com.hilex.app.ui.SessionSettingsScreen
import com.hilex.app.ui.SettingsScreen
import com.hilex.app.ui.StorageUsageScreen
import com.hilex.app.ui.TASKS_TURN_ROUTE
import com.hilex.app.ui.TasksScreen
import com.hilex.app.ui.commandDetailRoute
import com.hilex.app.ui.completionFor
import com.hilex.app.ui.configurePluginFrom
import com.hilex.app.ui.conversationListRoutes
import com.hilex.app.ui.drawerDraftAction
import com.hilex.app.ui.mobileUseSettingsDestination
import com.hilex.app.ui.navigateFrom
import com.hilex.app.ui.openSection
import com.hilex.app.ui.openSectionFrom
import com.hilex.app.ui.pluginConfigurationDestination
import com.hilex.app.ui.returnFrom
import com.hilex.app.ui.secondaryRouteTitle
import com.hilex.app.ui.tasksTurnRoute
import com.hilex.core.model.ProviderProvisioningKind
import com.hilex.feature.browser.BrowserViewOwner
import com.hilex.feature.browser.ui.BrowserScreen
import com.hilex.ui.shared.HelixUiDesign
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Suppress("TooManyFunctions") // Android lifecycle callbacks plus this Activity's startup/intent handling.
class MainActivity : ComponentActivity() {
    private var consumedReminderId: String? = null
    private var shareIntentConsumed = false

    /**
     * HXA-069: apply the app UI language to this activity's context (and every Composable
     * resource it reads) at attach time, via the platform [Context.createConfigurationContext]
     * (see [AppLanguageStore.wrapForLocale]). [AppLanguageStore.effectiveLocaleList] is
     * fail-closed — a read error degrades to the system default, never to an empty/invalid locale.
     */
    override fun attachBaseContext(base: Context) {
        val localeList = AppLanguageStore.effectiveLocaleList(base)
        val wrapped = AppLanguageStore.wrapForLocale(base, localeList)
        super.attachBaseContext(wrapped)
    }

    private var browserOwner: BrowserViewOwner? = null
    private var readyContainer by mutableStateOf<AppContainer?>(null)
    private var contentReady by mutableStateOf(false)
    private var contentInitialization: kotlinx.coroutines.Job? = null
    private var startupFailed by mutableStateOf(false)
    private val pendingIntents = mutableListOf<Intent>()
    private var startupIntent: Intent? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        consumedReminderId = savedInstanceState?.getString("consumed_goal_reminder")
        shareIntentConsumed = savedInstanceState?.getBoolean("share_intent_consumed") ?: false
        @Suppress("DEPRECATION")
        val initialIntent = savedInstanceState?.getParcelable<Intent>("startup_initial_intent") ?: intent

        @Suppress("DEPRECATION")
        val restoredIntents = savedInstanceState?.getParcelableArrayList<Intent>("startup_pending_intents")
        pendingIntents.addAll(restoredIntents.orEmpty())
        startupIntent = initialIntent
        val app = application as HelixApplication
        val queuedRestore =
            synchronized(com.hilex.app.backup.ProfileReplacement.lock) {
                com.hilex.app.backup.ProfileReplacement
                    .pending(app) && app.readyAppContainerOrNull() != null
            }
        app.refreshStartupOnboarding()
        setContent {
            val onboarding by app.startupOnboarding.collectAsStateWithLifecycle()
            val startup by app.startupState.collectAsStateWithLifecycle()
            val visible =
                if (queuedRestore) {
                    AppStartupState.RestoreFailed
                } else if (startupFailed) {
                    AppStartupState.Failed
                } else {
                    startup
                }
            StartupExperience(
                visible,
                onboarding,
                contentReady,
                onNotice = app::acceptStartupNotice,
                onPermissionsDone = app::finishStartupPermissions,
                content = { readyContainer?.let { HelixApp(it) } },
                onConfirmReset = app::confirmPreviewReset,
                onExit = {
                    finishAndRemoveTask()
                    if (visible ==
                        AppStartupState.RestoreFailed
                    ) {
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }
                },
                onRecheck = {
                    if (startupFailed) {
                        startupFailed = false
                        contentInitialization?.cancel()
                        contentInitialization = lifecycleScope.launch { initializeContent(initialIntent) }
                    } else {
                        app.recheckPreviewState()
                    }
                },
            )
        }
        if (!queuedRestore) contentInitialization = lifecycleScope.launch { initializeContent(initialIntent) }
    }

    @Suppress("TooGenericExceptionCaught") // Show startup failure; cancellation must not attach a destroyed Activity.
    private suspend fun initializeContent(initialIntent: Intent) {
        try {
            val app = application as HelixApplication
            app.startupState.first { it == AppStartupState.Ready }
            val container = app.awaitAppContainer()
            startupPhase("browser-ready") { container.browser.sessionReady.await() }
            val owner = BrowserViewOwner(this)
            browserOwner = owner
            readyContainer = container
            container.browser.attach(owner)
            app.startupOnboarding.first { it == StartupOnboarding.COMPLETE }
            acceptLaunchIntent(container, initialIntent, restore = true)
            pendingIntents.forEach {
                consumedReminderId = null
                acceptLaunchIntent(container, it, restore = false)
            }
            pendingIntents.clear()
            startupIntent = null
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                container.browser.resume(owner)
                container.providerService.refresh()
            }
            contentReady = true
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            browserOwner?.let { readyContainer?.browser?.detach(it) }
            browserOwner = null
            readyContainer = null
            startupFailed = true
            Log.e("HelixStartup", "Application initialization failed", failure)
        }
    }

    private fun acceptLaunchIntent(
        container: AppContainer,
        request: Intent,
        restore: Boolean,
    ) {
        val automation =
            if (request.action == Intent.ACTION_VIEW) {
                request.dataString?.let(com.hilex.app.scheduled.ScheduledOpenRequest::parse)
            } else {
                null
            }
        automation?.let { container.scheduledAgents?.openRequest?.value = it }
        val isShare = request.action in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)
        com.hilex.app.reminder.localReminderId(request)?.let {
            (application as HelixApplication).reminders.openRequest.value = it
        }
        if (isShare && !(restore && shareIntentConsumed)) {
            (application as HelixApplication).knowledge.capture(request, callingPackage ?: "Android share")
            shareIntentConsumed = true
        }
        val goalId =
            com.hilex.app.goal
                .goalReminderId(request)
        if (goalId != null && goalId != consumedReminderId) {
            consumedReminderId = goalId
            container.chatService.openGoalReminder(goalId)
        }
        val ordinaryLaunch = !isShare && goalId == null && automation == null
        if (restore && ordinaryLaunch) {
            container.chatService.restoreConversationLaunchTarget()
        }
    }

    // Best-effort WebView pause on background; onPause does not pause JavaScript globally.
    override fun onPause() {
        super.onPause()
        browserOwner?.let { readyContainer?.browser?.pause(it) }
    }

    override fun onStop() {
        (application as HelixApplication).leaveReadAloudIfInitialized()
        // A Root manager may revoke policy without killing an existing libsu shell. Never retain
        // developer Root authority after the app leaves the foreground; REQUESTING is preserved
        // so the manager's grant dialog can complete normally.
        RootModule.onAppBackgrounded()
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        readyContainer?.browser?.trimMemory(level)
    }

    override fun onResume() {
        super.onResume()
        if (com.hilex.app.backup.ProfileReplacement
                .pending(this)
        ) {
            return
        }
        if (readyContainer != null) (application as HelixApplication).reminders.recoverAsync()
        browserOwner?.let { readyContainer?.browser?.resume(it) }
        readyContainer?.providerService?.refresh()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && FloatingChatActivity.expanded.value) FloatingChatActivity.collapse()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val container = readyContainer
        if (container == null || !contentReady) {
            pendingIntents += intent
        } else {
            consumedReminderId = null
            acceptLaunchIntent(container, intent, restore = false)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("consumed_goal_reminder", consumedReminderId)
        outState.putBoolean("share_intent_consumed", shareIntentConsumed)
        startupIntent?.let { outState.putParcelable("startup_initial_intent", it) }
        outState.putParcelableArrayList("startup_pending_intents", ArrayList(pendingIntents))
        super.onSaveInstanceState(outState)
    }

    /**
     * The tab STATE (app-scoped [BrowserController]) survives activity recreation, but its
     * WebViews are UI resources: destroy them with the activity. A tab whose host was just
     * destroyed renders its placeholder until the next navigation rebuilds the host lazily.
     */
    override fun onDestroy() {
        super.onDestroy()
        browserOwner?.let { readyContainer?.browser?.detach(it) }
        browserOwner = null
        readyContainer = null
    }
}

/**
 * The app shell (HXA-028): the first-launch privacy notice gates the whole UI
 * (ADR-0006: fresh install / reset → the notice + STANDARD), then the standard
 * drawer + NavHost shell. The routes that exist in M2 get real screens
 * (sessions = chat, settings = profile + providers); the not-yet-milestoned
 * destinations keep their honest empty states. ADR-0006: the UI shows only the
 * product name “Helix” — never a distribution/edition label.
 */
private fun androidx.navigation.NavBackStackEntry?.routeWithoutQuery(defaultRoute: String): String =
    (this?.destination?.route ?: defaultRoute).substringBefore("?")

private fun drawerDirection(direction: androidx.compose.ui.unit.LayoutDirection): Int =
    if (direction == androidx.compose.ui.unit.LayoutDirection.Rtl) -1 else 1

@OptIn(ExperimentalMaterial3Api::class)
// The Compose UI DSL keeps this screen intentionally in one composable; detekt's LongMethod
// threshold does not model UI composition well, so it is suppressed here only.
@Suppress("FunctionName", "LongMethod")
@Composable
internal fun HelixApp(container: AppContainer, floating: Boolean = false) {
    val application = androidx.compose.ui.platform.LocalContext.current.applicationContext as HelixApplication
    val repository = container.shellRepository
    val navController = rememberNavController()
    val mobileUseDialog =
        androidx.compose.runtime.saveable.rememberSaveable(
            saver = com.hilex.app.ui.MobileUseDialogState.Saver,
        ) {
            com.hilex.app.ui
                .MobileUseDialogState()
        }
    val departure =
        remember {
            com.hilex.app.ui
                .NavigationDeparture(mobileUseDialog::dismiss)
        }
    val knowledge = (androidx.compose.ui.platform.LocalContext.current.applicationContext as HelixApplication).knowledge
    var citationUrl by androidx.compose.runtime.saveable
        .rememberSaveable { mutableStateOf<String?>(null) }
    var metricsMessageId by androidx.compose.runtime.saveable
        .rememberSaveable { mutableStateOf<String?>(null) }
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val direction = drawerDirection(androidx.compose.ui.platform.LocalLayoutDirection.current)
    ActiveConversationHost(floating) {
        com.hilex.app.ui
            .DevicePageNavigation(navController, departure)
        com.hilex.app.ui
            .ForegroundPermissionRequests()
        com.hilex.app.reminder.ReminderNavigation(
            (androidx.compose.ui.platform.LocalContext.current.applicationContext as HelixApplication).reminders,
            navController,
            departure,
        )
        com.hilex.app.scheduled
            .ScheduledNavigation(container.scheduledAgents, navController, departure)
        com.hilex.app.knowledge
            .KnowledgeNavigation(knowledge, navController, departure)
        com.hilex.app.goal
            .GoalReminderNavigation(container.chatService, navController, departure)
    }
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val newFromDrawer = drawerDraftAction(container.chatService, navController, departure)
    val currentEntry by navController.currentBackStackEntryAsState()
    val currentRoute = currentEntry.routeWithoutQuery(repository.initialDestination.route)
    val currentDestination = repository.destinations.firstOrNull { it.route == currentRoute }
    val currentSecondaryTitle = secondaryRouteTitle(currentRoute)
    val drawerIdentity =
        remember(container.chatService) {
            container.chatService.screen
                .map { it.openSessionId to it.sessionTitle }
                .distinctUntilChanged()
        }
    val drawerScreen by drawerIdentity.collectAsStateWithLifecycle(initialValue = null to "")
    val conversationDrawerState =
        ConversationDrawerState(
            currentSessionId = drawerScreen.first,
            currentTitle = drawerScreen.second,
        )

    fun leavePage(action: () -> Unit) {
        val source = navController.currentBackStackEntry
        departure.request({ navController.currentBackStackEntry === source }, navigate = action)
    }

    fun navigateToConversationRoot() {
        leavePage { navController.openSection(ShellDestination.Sessions.route) }
    }

    com.hilex.app.ui.AppUpdateHost(automatic = !floating) {
        metricsMessageId?.let { id ->
            com.hilex.app.ui
                .MessageRunMetricsDialog(
                    id,
                    container.conversationDetails::messageRunMetrics,
                ) { metricsMessageId = null }
        }
        citationUrl?.let(com.hilex.core.model.citation.Citation::parse)?.let { citation ->
            com.hilex.app.ui.CitationPreviewDialog(citation, resolve = {
                if (it.kind ==
                    "session"
                ) {
                    container.conversationDetails.resolveCitation(it)
                } else {
                    knowledge.resolveCitation(it)
                }
            }, onDismiss = { citationUrl = null })
        }
        com.hilex.app.ui.AdaptiveHelixNavigation(
            drawerState = drawerState,
            drawerContent = {
                val context = androidx.compose.ui.platform.LocalContext.current
                GroupedNavigation(
                    destinations = repository.destinations,
                    header = {
                        com.hilex.app.ui.AccountAccessEntry(
                            com.hilex.app.ui.AccountEntryPresentation.DRAWER,
                            application.account,
                            onRefreshProviders = container.providerService::refresh,
                            onChanged = {},
                        )
                    },
                    currentRoute = currentRoute,
                    conversation = conversationDrawerState,
                    onCurrentConversation = {
                        navigateToConversationRoot()
                        scope.launch { drawerState.close() }
                    },
                    onNewConversation = {
                        newFromDrawer()
                        scope.launch { drawerState.close() }
                    },
                    onAllConversations = {
                        container.chatService.clearSessionSearch()
                        leavePage { navController.openSection(CONVERSATION_HISTORY_ROUTE) }
                        scope.launch { drawerState.close() }
                    },
                ) { route ->
                    if (route == ShellDestination.Terminal.route) {
                        com.hilex.app.terminal.ManualTerminalModule
                            .open(context, ".")
                        scope.launch { drawerState.close() }
                    } else {
                        leavePage { navController.openSection(route) }
                        scope.launch { drawerState.close() }
                    }
                }
            },
        ) {
            Scaffold(
                topBar = {
                    ShellTopBar(
                        currentDestination = currentDestination,
                        secondaryTitleRes = currentSecondaryTitle,
                        nested =
                            currentEntry?.savedStateHandle?.get<Boolean>(com.hilex.app.ui.SECTION_ROOT_KEY) != true &&
                                navController.previousBackStackEntry != null,
                        onNavigation = { scope.launch { drawerState.open() } },
                        onBack = { backDispatcher?.onBackPressed() },
                    )
                },
            ) { padding ->
                androidx.compose.runtime.CompositionLocalProvider(
                    com.hilex.app.ui.LocalNavigationDeparture provides departure,
                    com.hilex.ui.shared.LocalCitationHandler provides { url -> citationUrl = url },
                    com.hilex.app.ui.LocalRunMetricsHandler provides { id -> metricsMessageId = id },
                    com.hilex.app.ui.LocalFileLocation provides { path ->
                        navController.navigate(
                            com.hilex.app.ui
                                .fileLocationRoute(path),
                        )
                    },
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = repository.initialDestination.route,
                        modifier =
                            Modifier
                                .padding(padding)
                                .fillMaxSize()
                                .wrapContentWidth(androidx.compose.ui.Alignment.CenterHorizontally)
                                .widthIn(max = HelixUiDesign.contentWidth),
                        enterTransition = {
                            fadeIn(tween(180)) + slideInHorizontally(tween(180)) { direction * it / 12 }
                        },
                        exitTransition = {
                            fadeOut(
                                tween(140),
                            ) + slideOutHorizontally(tween(180)) { -direction * it / 12 }
                        },
                        popEnterTransition = {
                            fadeIn(
                                tween(180),
                            ) + slideInHorizontally(tween(180)) { -direction * it / 12 }
                        },
                        popExitTransition = {
                            fadeOut(
                                tween(140),
                            ) + slideOutHorizontally(tween(180)) { direction * it / 12 }
                        },
                    ) {
                        repository.destinations.forEach { destination ->
                            composable(
                                destination.navigationRoute(),
                                arguments = destination.navigationArguments(),
                            ) { entry ->
                                androidx.compose.runtime.CompositionLocalProvider(
                                    com.hilex.app.ui.LocalPageReturn provides { navController.returnFrom(entry) },
                                ) {
                                    DestinationScreen(
                                        destination,
                                        container,
                                        navController,
                                        entry,
                                        onMobileUseSession = { target ->
                                            navController.completionFor(entry).complete {
                                                mobileUseDialog.open(target, entry.id)
                                            }
                                        },
                                        onOpenDrawer = { scope.launch { drawerState.open() } },
                                        initialModelSource =
                                            ProviderProvisioningKind.entries.firstOrNull {
                                                it.name ==
                                                    entry.arguments?.getString("source")
                                            },
                                    )
                                }
                            }
                        }
                        composable(
                            com.hilex.app.ui.FILE_LOCATION_ROUTE,
                            arguments =
                                listOf(
                                    navArgument("reference") { type = NavType.StringType },
                                    navArgument("directory") { type = NavType.BoolType },
                                ),
                        ) { entry ->
                            val directory = entry.arguments?.getBoolean("directory") == true
                            val path =
                                com.hilex.core.workspace.FileScopePath.fromModelReference(
                                    requireNotNull(entry.arguments?.getString("reference")),
                                )
                            FilesScreen(
                                container.fileManager,
                                container.safTree,
                                container.featureFiles,
                                terminalAvailable = container.manualTerminal != null,
                                initialDirectory = if (directory) path else path.parent,
                                initialFile = path.takeUnless { directory },
                                handoff =
                                    com.hilex.app.ui.FileConversationHandoff(container.chatService) {
                                        navigateToConversationRoot()
                                    },
                            )
                        }
                        composable(PROJECT_MANAGEMENT_ROUTE) { entry ->
                            ProjectManagementDestination(container, application, navController, entry)
                        }
                        composable(com.hilex.app.projects.ui.PROJECT_ROUTE) { entry ->
                            com.hilex.app.projects.ui.ProjectDetailScreen(
                                container,
                                requireNotNull(entry.arguments?.getString("projectId")),
                                onOpenSession = { id ->
                                    navController.completionFor(entry).complete {
                                        container.chatService.openSession(id)
                                        navController.navigateFrom(entry, ShellDestination.Sessions.route)
                                    }
                                },
                                onOpenDraft = { navController.navigateFrom(entry, ShellDestination.Sessions.route) },
                                onDeleted = { navController.returnFrom(entry) },
                                onOpenTask = {
                                    navController.navigateFrom(
                                        entry,
                                        com.hilex.app.ui
                                            .tasksTurnRoute(it),
                                    )
                                },
                                onOpenCommand = {
                                    turnId,
                                    callId,
                                    ->
                                    navController.navigateFrom(entry, commandDetailRoute(turnId, callId))
                                },
                            )
                        }
                        conversationListRoutes
                            .forEach { route ->
                                composable(route) { entry ->
                                    ProjectConversationList(
                                        container,
                                        entry.arguments?.getString("projectId"),
                                        focusSearch = route == CONVERSATION_SEARCH_ROUTE,
                                        onProject = { id ->
                                            navController.navigateFrom(entry, "$CONVERSATION_HISTORY_ROUTE/$id") {
                                                launchSingleTop = false
                                            }
                                        },
                                        onManageProjects = {
                                            navController.navigateFrom(entry, PROJECT_MANAGEMENT_ROUTE)
                                        },
                                        onDetails = { navController.navigateFrom(entry, projectRoute(it)) },
                                        completion = { navController.completionFor(entry) },
                                        openChat = {
                                            navController.navigateFrom(entry, ShellDestination.Sessions.route)
                                        },
                                    )
                                }
                            }
                        composable(EXPERTS_ROUTE) { entry ->
                            DestinationScreen(
                                ShellDestination.Extensions,
                                container,
                                navController,
                                entry,
                                onMobileUseSession = { target -> mobileUseDialog.open(target, entry.id) },
                                onOpenDrawer = { scope.launch { drawerState.open() } },
                                initialCapabilitiesTab = 1,
                            )
                        }
                        composable(CONVERSATION_SETTINGS_ROUTE) { entry ->
                            SessionSettingsScreen(
                                accountEntry = { changed ->
                                    com.hilex.app.ui.AccountAccessEntry(
                                        com.hilex.app.ui.AccountEntryPresentation.MODEL_PICKER,
                                        application.account,
                                        onRefreshProviders = container.providerService::refresh,
                                        onChanged = changed,
                                    )
                                },
                                chatService = container.chatService,
                                dashboard = container.taskDashboard,
                                skills = container.skillRepository,
                                providerService = container.providerService,
                                permissionEdit = container.sessionPermissionEdit,
                                files = container.fileManager,
                                projects = container.projects,
                                projectParent =
                                    remember(container, application) {
                                        ProjectParentDirectory(application, container)
                                    },
                                onProject = {
                                    navController.navigateFrom(
                                        entry,
                                        com.hilex.app.projects.ui
                                            .projectRoute(it),
                                    )
                                },
                                onConfigureModelSource = { source ->
                                    navController.navigateFrom(
                                        entry,
                                        "${ShellDestination.Models.route}?source=${source.name}",
                                    )
                                },
                                onExtensions = { navController.navigateFrom(entry, ShellDestination.Extensions.route) },
                            )
                        }
                        composable(SETUP_READINESS_ROUTE) { entry ->
                            CapabilityReadinessScreen(
                                container,
                                onOpenModels = { navController.navigateFrom(entry, ShellDestination.Models.route) },
                                onOpenRuntime = { navController.navigateFrom(entry, SETUP_RUNTIME_ROUTE) },
                            )
                        }
                        composable(SETUP_CAPABILITIES_ROUTE) { entry ->
                            CapabilitiesScreenDestination(
                                container,
                                onOpenSystemPermissions = {
                                    navController.navigateFrom(
                                        entry,
                                        SETTINGS_SYSTEM_PERMISSIONS_ROUTE,
                                    )
                                },
                                onOpenSafety = { navController.navigateFrom(entry, SETTINGS_PERMISSIONS_ROUTE) },
                                onOpenRuntime = { navController.navigateFrom(entry, SETUP_RUNTIME_ROUTE) },
                                onOpenExtensions = {
                                    navController.navigateFrom(
                                        entry,
                                        ShellDestination.Extensions.route,
                                    )
                                },
                            )
                        }
                        composable(SETUP_RUNTIME_ROUTE) {
                            RuntimeSetupScreen(container.profileStore)
                        }
                        composable(SETTINGS_DEFAULTS_ROUTE) {
                            AppAgentDefaultsScreen(container.runControlStore, container.chatService)
                        }
                        composable(SETTINGS_PERMISSIONS_ROUTE) {
                            PermissionsSafetyScreen(
                                profileStore = container.profileStore,
                                egressRules = container.egressRules,
                                lanScopeStore = container.lanScopeStore,
                                sessionPermissionEdit = container.sessionPermissionEdit,
                                toolPipeline = container.toolPipeline,
                            )
                        }
                        composable(SETTINGS_SYSTEM_PERMISSIONS_ROUTE) { entry ->
                            PermissionsScreenDestination(
                                container,
                            ) { navController.navigateFrom(entry, ShellDestination.Files.route) }
                        }
                        mobileUseSettingsDestination(navController)
                        pluginConfigurationDestination(navController, container.pluginService)
                        composable(SETTINGS_STORAGE_ROUTE) {
                            StorageUsageScreen(
                                load = { checkNotNull(container.storageUsage).snapshot() },
                                cleanProviderEvidence =
                                    if (com.hilex.app.profile.ChannelCapabilities.ADVANCED_AVAILABLE) {
                                        { after ->
                                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                container.privacyDeletionService.cleanReplayEvidence(after)
                                            }
                                        }
                                    } else {
                                        null
                                    },
                            )
                        }
                        composable(SETTINGS_AUDIT_ROUTE) { entry ->
                            AuditScreenDestination(container, navController, entry)
                        }
                        // HXA-194: the command details page — its OWN route, not one of the drawer's
                        // destinations: the back button (and the system back) return to exactly
                        // the page the detail was opened from (the task page or the chat tool row).
                        composable(
                            COMMAND_DETAIL_ROUTE,
                            arguments =
                                listOf(
                                    navArgument("turnId") { type = NavType.StringType },
                                    navArgument("callId") { type = NavType.StringType },
                                ),
                        ) { entry ->
                            CommandResultDetailScreen(
                                container.conversationDetails,
                                requireNotNull(entry.arguments?.getString("turnId")),
                                requireNotNull(entry.arguments?.getString("callId")),
                                onBack = { navController.returnFrom(entry) },
                                onOpenSession = { sessionId ->
                                    container.chatService.openSession(sessionId)
                                    navController.openSection(ShellDestination.Sessions.route)
                                },
                            )
                        }
                        // HXA-203: "return to the producing task" — the task dashboard's own route
                        // (same pattern as command details): it lands on the turn's result dialog
                        // and system back returns to the page the artifact row was opened from.
                        composable(
                            TASKS_TURN_ROUTE,
                            arguments =
                                listOf(
                                    navArgument("turnId") { type = NavType.StringType },
                                ),
                        ) { entry ->
                            TasksScreen(
                                container.chatService,
                                container.taskDashboard,
                                container.conversationDetails,
                                container.fileManager,
                                onOpenSession = { sessionId ->
                                    container.chatService.openSession(sessionId)
                                    navController.openSection(ShellDestination.Sessions.route)
                                },
                                onOpenCommandDetail = { turnId, callId ->
                                    navController.navigate(commandDetailRoute(turnId, callId))
                                },
                                initialTurnId = requireNotNull(entry.arguments?.getString("turnId")),
                                onBack = { navController.returnFrom(entry) },
                            )
                        }
                    }
                }
            }
        }
        com.hilex.app.ui.MobileUseDialogHost(
            mobileUseDialog,
            navController,
            container.pluginService,
            container.chatService,
        )
    }
    // Register when the overlay opens: NavHost page handlers may be composed later than
    // the shell. A permanently registered handler cannot claim priority just by enabling it.
    if (drawerState.currentValue != DrawerValue.Closed || drawerState.targetValue != DrawerValue.Closed) {
        BackHandler { scope.launch { drawerState.close() } }
    }
}

@Composable
@Suppress("FunctionName")
private fun ProjectManagementDestination(
    container: AppContainer,
    application: HelixApplication,
    navController: NavController,
    entry: androidx.navigation.NavBackStackEntry,
) {
    container.projects?.let { service ->
        com.hilex.app.projects.ui.ProjectsScreen(
            service,
            container.fileManager,
            remember(container, application) { ProjectParentDirectory(application, container) },
            onOpen = { id -> navController.navigateFrom(entry, projectRoute(id)) },
            onCreated = { id ->
                val chat = container.chatService
                val completion = navController.completionFor(entry)
                try {
                    val expected = chat.screen.value.openSessionId
                    val draft = chat.newProjectDraft(id, expected, completion::isActive)
                    draft != null &&
                        completion.complete {
                            navController.navigateFrom(entry, ShellDestination.Sessions.route)
                        }
                } finally {
                    completion.invalidate()
                }
            },
        )
    }
}

@Composable
@Suppress("FunctionName", "LongMethod", "CyclomaticComplexMethod", "LongParameterList")
// Exhaustive shell destination dispatch.
private fun DestinationScreen(
    destination: ShellDestination,
    container: AppContainer,
    navController: NavController,
    sourceEntry: androidx.navigation.NavBackStackEntry,
    onMobileUseSession: (String) -> Unit,
    onOpenDrawer: () -> Unit,
    initialModelSource: ProviderProvisioningKind? = null,
    initialCapabilitiesTab: Int = 0,
) {
    when (destination) {
        ShellDestination.Reminders -> {
            val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as HelixApplication
            val openSession: (String) -> Unit = { sessionId ->
                container.chatService.openSession(sessionId)
                navController.openSectionFrom(sourceEntry, ShellDestination.Sessions.route)
            }
            AuxiliaryPreviewContent(
                maintenance = app.auxiliaryPreview,
                reminders = { schedulesAvailable ->
                    com.hilex.app.reminder.ReminderScreen(
                        app.reminders,
                        providers = container.providerService,
                        scheduled = if (schedulesAvailable) container.scheduledAgents else null,
                        onOpenSession = openSession,
                    )
                },
                schedules = { back ->
                    container.scheduledAgents?.let {
                        com.hilex.app.scheduled
                            .ScheduledAgentScreen(it, back, openSession)
                    }
                },
            )
        }

        ShellDestination.Knowledge -> {
            val context = androidx.compose.ui.platform.LocalContext.current
            com.hilex.app.knowledge.KnowledgeScreen(
                (context.applicationContext as HelixApplication).knowledge,
                onReference = { references ->
                    val completion = navController.completionFor(sourceEntry)
                    val target = container.chatService.screen.value.openSessionId
                    try {
                        val applied = container.chatService.stageKnowledgeReferences(target, references).await()
                        if (applied) completion.complete { navController.openSection(ShellDestination.Sessions.route) }
                        applied
                    } finally {
                        completion.invalidate()
                    }
                },
            )
        }

        ShellDestination.Sessions -> {
            val expanded by FloatingChatActivity.expanded.collectAsStateWithLifecycle()
            if (!expanded || androidx.activity.compose.LocalActivity.current is FloatingChatActivity) {
                androidx.compose.runtime.key(FloatingChatActivity.editorGeneration) {
                    SharedConversationDestination(
                        container,
                        navController,
                        sourceEntry,
                        onMobileUseSession,
                        onOpenDrawer,
                    )
                }
            }
        }

        // P0-B: the cross-session task dashboard (doc section 13).
        // Opening a row binds that session and returns to chat.
        ShellDestination.Tasks -> {
            TasksScreen(
                container.chatService,
                container.taskDashboard,
                container.conversationDetails,
                container.fileManager,
                onOpenSession = { sessionId ->
                    container.chatService.openSession(sessionId)
                    navController.openSectionFrom(sourceEntry, ShellDestination.Sessions.route)
                },
                // HXA-194: the task page's command entry opens the details page; the system
                // back from there returns to the tasks dashboard.
                onOpenCommandDetail = { turnId, callId ->
                    navController.navigateFrom(sourceEntry, commandDetailRoute(turnId, callId))
                },
            )
        }

        // P0-B: the Artifact Center (doc section 28) — the deliverable results of finished
        // tasks, each shareable and openable, so outcomes are reachable outside the chat.
        ShellDestination.Artifacts -> {
            ArtifactsScreenDestination(
                container,
                onOpenSession = { sessionId ->
                    container.chatService.openSession(sessionId)
                    navController.openSectionFrom(sourceEntry, ShellDestination.Sessions.route)
                },
                // HXA-203: an artifact's "view task" action returns to the turn that wrote
                // it, through the dedicated tasks-turn route (system back pops back here).
                onOpenTask = { turnId ->
                    navController.navigateFrom(sourceEntry, tasksTurnRoute(turnId))
                },
            )
        }

        // P0-B: the Git status / diff / changed-files surface (doc section 29) — the workspace
        // repository's staged / unstaged / untracked changes, read on-device with JGit.
        ShellDestination.Git -> {
            GitStatusScreenDestination(container.chatService, container.fileManager)
        }

        ShellDestination.Settings -> {
            val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
            val backup =
                remember(container, context) {
                    com.hilex.app.backup.AppBackupService(
                        context,
                        container.storage,
                        container.fileManager,
                        (context as HelixApplication).knowledge,
                        requireNotNull(container.executionOwnership),
                    )
                }
            val application = context as HelixApplication
            SettingsScreen(
                accountEntry = {
                    com.hilex.app.ui.AccountAccessEntry(
                        com.hilex.app.ui.AccountEntryPresentation.SETTINGS,
                        application.account,
                        onRefreshProviders = container.providerService::refresh,
                        onChanged = {},
                    )
                },
                speechSettings = {
                    com.hilex.app.ui.CloudSpeechSettingsEntry(
                        application.speechSettings,
                        application.account,
                        application.offlineAsr,
                        application.readAloud,
                    )
                },
                memory = container.memory,
                contentBackup = backup,
            )
        }

        ShellDestination.Models -> {
            ModelsConnectionsScreen(container.providerService, initialModelSource)
        }

        ShellDestination.Extensions -> {
            com.hilex.app.ui.CapabilitiesScreen(
                container.conversationExperts,
                container.pluginService,
                initialCapabilitiesTab,
            ) {
                ExtensionsScreen(
                    container.skillAuthoringService,
                    container.skillInstallationService,
                    container.pluginService,
                    container.marketplaceService,
                    skillRepository = container.skillRepository,
                    onSkillInvoke = { target, activation ->
                        val completion = navController.completionFor(sourceEntry)
                        try {
                            val applied =
                                container.chatService
                                    .stageSkillActivation(
                                        target,
                                        com.hilex.core.model.input.InputSkillActivation(
                                            activation.key.source.name,
                                            activation.key.name,
                                            activation.key.snapshotHash,
                                            activation.arguments,
                                            activation.key.ownerId,
                                        ),
                                    ).await()
                            if (applied && container.chatService.screen.value.openSessionId == target) {
                                completion.complete {
                                    navController.openSection(
                                        ShellDestination.Sessions.route,
                                    )
                                }
                            }
                            applied
                        } finally {
                            completion.invalidate()
                        }
                    },
                    onSessionSettings = { navController.navigateFrom(sourceEntry, CONVERSATION_SETTINGS_ROUTE) },
                    prepareSession = container.chatService::materializeDraftSession,
                    currentSession = { container.chatService.screen.value.openSessionId },
                    onPluginConfigure = { id, reason -> navController.configurePluginFrom(sourceEntry, id, reason) },
                    onMobileUseSession = onMobileUseSession,
                    onMobileUseSettings = {
                        navController.navigateFrom(sourceEntry, com.hilex.app.ui.MOBILE_USE_SETTINGS_ROUTE) {
                            launchSingleTop =
                                true
                        }
                    },
                    onPermissions = { navController.navigateFrom(sourceEntry, SETTINGS_SYSTEM_PERMISSIONS_ROUTE) },
                    importFiles = container.fileManager,
                    filePicker = { selected, cancel ->
                        com.hilex.app.ui.FileSelectionDialog(
                            container.fileManager,
                            container.safTree,
                            container.featureFiles,
                            selected,
                            cancel,
                        )
                    },
                )
            }
        }

        ShellDestination.Setup -> {
            CapabilityReadinessScreen(
                container,
                onOpenModels = { navController.navigateFrom(sourceEntry, ShellDestination.Models.route) },
                onOpenRuntime = { navController.navigateFrom(sourceEntry, SETUP_RUNTIME_ROUTE) },
            )
        }

        // HXA-046: the file-management screen over the always-available
        // workspace and available storage sources
        // + HXA-058: the import/export entries over the HXA-044 pipelines.
        ShellDestination.Files -> {
            FilesScreen(
                container.fileManager,
                container.safTree,
                container.featureFiles,
                container.manualTerminal != null,
                handoff =
                    com.hilex.app.ui.FileConversationHandoff(container.chatService) {
                        navController.openSectionFrom(sourceEntry, ShellDestination.Sessions.route)
                    },
            )
        }

        // HXA-060: the minimal hardened WebView browser.
        ShellDestination.Browser -> {
            BrowserScreen(
                container.browser,
                onExitBrowser = {
                    if (navController.currentBackStackEntry === sourceEntry) {
                        navController.openSectionFrom(sourceEntry, ShellDestination.Sessions.route)
                    }
                },
            ) { sessionId ->
                if (navController.currentBackStackEntry === sourceEntry) {
                    container.chatService.openSession(sessionId)
                    navController.openSectionFrom(sourceEntry, ShellDestination.Sessions.route)
                }
            }
        }

        ShellDestination.Terminal -> {
            val context = androidx.compose.ui.platform.LocalContext.current
            androidx.compose.runtime.LaunchedEffect(Unit) {
                com.hilex.app.terminal.ManualTerminalModule
                    .open(context, ".")
                if (navController.currentBackStackEntry === sourceEntry) navController.popBackStack()
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun PermissionsScreenDestination(
    container: AppContainer,
    onFileLocations: () -> Unit,
) {
    val profile by container.profileStore.flow.collectAsStateWithLifecycle()
    com.hilex.app.ui.SystemPermissionsScreen(
        onFileLocations = onFileLocations,
        devicePermissions =
            if (com.hilex.app.deviceaccess.DeviceAccessModule.AVAILABLE) {
                {
                    com.hilex.app.deviceaccess.DeviceAccessModule
                        .Permissions()
                }
            } else {
                null
            },
        advancedPermissions =
            if (com.hilex.app.profile.ChannelCapabilities.ADVANCED_AVAILABLE &&
                profile == com.hilex.core.model.SafetyProfile.ADVANCED
            ) {
                {
                    com.hilex.app.root.RootModule
                        .Section(profile)
                }
            } else {
                null
            },
    )
}

/**
 * Observes the chat session list as Compose state so the audit page's 会话 filter stays in
 * sync (reading `StateFlow.value` directly in composition would never recompose on change).
 */
@Composable
@Suppress("FunctionName")
private fun AuditScreenDestination(
    container: AppContainer,
    navController: NavController,
    sourceEntry: androidx.navigation.NavBackStackEntry,
) {
    val sessions by container.chatService.sessions.collectAsStateWithLifecycle()
    AuditScreen(
        container.auditLogService,
        sessions,
        container.diagnosticReport,
        onReadiness = { navController.navigateFrom(sourceEntry, SETUP_READINESS_ROUTE) },
        onCapabilities = { navController.navigateFrom(sourceEntry, SETUP_CAPABILITIES_ROUTE) },
        onOpenCommand = { turnId, callId ->
            navController.navigateFrom(sourceEntry, commandDetailRoute(turnId, callId))
        },
    )
}

/** Sessions own their header; all other routes share the same compact visual style. */
@Composable
@Suppress("FunctionName")
private fun ShellTopBar(
    currentDestination: ShellDestination?,
    secondaryTitleRes: Int?,
    nested: Boolean,
    onNavigation: () -> Unit,
    onBack: () -> Unit,
) {
    if (currentDestination != ShellDestination.Sessions || secondaryTitleRes != null) {
        // Scaffold delegates top insets to its topBar; our compact Row is not a Material TopAppBar.
        Box(
            Modifier.windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            ),
        ) {
            if (secondaryTitleRes != null) {
                CompactPageHeader(stringResource(secondaryTitleRes), onBack, back = true)
            } else if (currentDestination != null) {
                CompactPageHeader(
                    stringResource(currentDestination.titleRes),
                    if (nested) onBack else onNavigation,
                    back = nested,
                )
            }
        }
    }
}

internal fun ShellDestination.navigationRoute(): String =
    if (this == ShellDestination.Models) "$route?source={source}&setupId={setupId}" else route

internal fun ShellDestination.navigationArguments(): List<androidx.navigation.NamedNavArgument> =
    if (this == ShellDestination.Models) {
        listOf(
            navArgument("setupId") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
            navArgument("source") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
        )
    } else {
        emptyList()
    }
