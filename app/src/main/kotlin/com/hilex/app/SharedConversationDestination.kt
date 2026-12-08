package com.hilex.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.hilex.app.projects.ProjectParentDirectory
import com.hilex.app.ui.AppConversationRoute
import com.hilex.app.ui.CONVERSATION_SETTINGS_ROUTE
import com.hilex.app.ui.EXPERTS_ROUTE
import com.hilex.app.ui.SETTINGS_DEFAULTS_ROUTE
import com.hilex.app.ui.SETTINGS_SYSTEM_PERMISSIONS_ROUTE
import com.hilex.app.ui.commandDetailRoute
import com.hilex.app.ui.configurePluginFrom
import com.hilex.app.ui.conversationScheduleRoute
import com.hilex.app.ui.navigateFrom

@Composable
@Suppress("FunctionName", "LongMethod") // The same chat and all its pickers/actions in either Activity window.
internal fun SharedConversationDestination(
    container: AppContainer,
    navController: NavController,
    sourceEntry: androidx.navigation.NavBackStackEntry,
    onMobileUseSession: (String) -> Unit,
    onOpenDrawer: () -> Unit,
) {
    val application = androidx.compose.ui.platform.LocalContext.current.applicationContext as HelixApplication
    val accountIdentity by application.account.identityState.collectAsStateWithLifecycle()
    val accountStatus by application.account.status.collectAsStateWithLifecycle()
    AppConversationRoute(
        container.chatService,
        container.toolVisionConsent,
        container.taskDashboard,
        container.conversationDetails,
        container.conversationExperts,
        container.providerService,
        container.privacyDeletionService,
        container.fileManager,
        userQuestions = container.userQuestions,
        diagnostics = container.diagnosticReport,
        accountEntry = { changed ->
            com.hilex.app.ui.AccountAccessEntry(
                com.hilex.app.ui.AccountEntryPresentation.MODEL_PICKER,
                application.account,
                onRefreshProviders = container.providerService::refresh,
                onChanged = changed,
            )
        },
        voiceInput = { dictation, actions ->
            com.hilex.app.ui.OfflineAsrGate(
                application.account,
                application.speechSettings,
                application.offlineAsr,
                actions.onDismiss,
                actions.onError,
            ) {
                com.hilex.app.ui.InlineVoiceInput(
                    onDismiss = actions.onDismiss,
                    onAccept = actions.onAccept,
                    onPreview = actions.onPreview,
                    onError = actions.onError,
                    dictation = dictation,
                    account = application.account,
                    speechSettings = application.speechSettings,
                    consent = application.speechConsent,
                    onStopSpeech = application::stopSpeechForInput,
                    captureFactory = { context, scope ->
                        com.hilex.app.voice.VoiceCapture(
                            context,
                            scope,
                            application.speechSettings.asrFactory(application.account) {
                                com.hilex.app.voice
                                    .OfflineAsrFactory(context)
                            },
                        )
                    },
                )
            }
        },
        knowledge = application.knowledge.references,
        reader = application.readAloud,
        speechConsent = application.speechConsent,
        replyAudioSettings = application.replyAudioSettings,
        accountIdentity = accountIdentity,
        accountStatus = accountStatus,
        sessionPermissionEdit = container.sessionPermissionEdit,
        skills = container.skillRepository,
        sessionExport = container.sessionExport,
        sessionAccess = container.sessionAccessService,
        sessionCreation = container.sessionCreationService,
        connectors = container.pluginService,
        onManageExperts = { navController.navigateFrom(sourceEntry, EXPERTS_ROUTE) },
        onExtensions = { navController.navigateFrom(sourceEntry, ShellDestination.Extensions.route) },
        onPluginConfigure = { id, reason -> navController.configurePluginFrom(sourceEntry, id, reason) },
        onMobileUseSession = onMobileUseSession,
        onNavigation = onOpenDrawer,
        onModels = { navController.navigateFrom(sourceEntry, ShellDestination.Models.route) },
        onConfigureModelSource = { source ->
            navController.navigateFrom(sourceEntry, "${ShellDestination.Models.route}?source=${source.name}")
        },
        onAgentDefaults = { navController.navigateFrom(sourceEntry, SETTINGS_DEFAULTS_ROUTE) },
        onPermissions = { navController.navigateFrom(sourceEntry, SETTINGS_SYSTEM_PERMISSIONS_ROUTE) },
        onCreateScheduledTask =
            container.scheduledAgents?.let {
                { id -> navController.navigateFrom(sourceEntry, conversationScheduleRoute(id)) }
            },
        onSessionSettings = { navController.navigateFrom(sourceEntry, CONVERSATION_SETTINGS_ROUTE) },
        projects = container.projects,
        projectParent = remember(container, application) { ProjectParentDirectory(application, container) },
        onOpenWorkingDirectory = { path ->
            navController.navigateFrom(
                sourceEntry,
                com.hilex.app.ui
                    .fileLocationRoute(path, directory = true),
            )
        },
        onGit = { navController.navigateFrom(sourceEntry, ShellDestination.Git.route) },
        onOpenCommandDetail = { turnId, callId ->
            navController.navigateFrom(sourceEntry, commandDetailRoute(turnId, callId))
        },
    )
}

/** Only the interactive host consumes one-shot requests, including permission and model questions. */
@Composable
@Suppress("FunctionName")
internal fun ActiveConversationHost(
    floating: Boolean,
    content: @Composable () -> Unit,
) {
    val expanded by FloatingChatActivity.expanded.collectAsStateWithLifecycle()
    if (floating || !expanded) content()
}
