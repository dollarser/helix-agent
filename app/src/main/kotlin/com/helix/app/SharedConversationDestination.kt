package com.helix.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.helix.app.projects.ProjectParentDirectory
import com.helix.app.projects.ui.projectRoute
import com.helix.app.ui.AppConversationRoute
import com.helix.app.ui.CONVERSATION_SETTINGS_ROUTE
import com.helix.app.ui.EXPERTS_ROUTE
import com.helix.app.ui.SETTINGS_DEFAULTS_ROUTE
import com.helix.app.ui.SETTINGS_SYSTEM_PERMISSIONS_ROUTE
import com.helix.app.ui.commandDetailRoute
import com.helix.app.ui.configurePluginFrom
import com.helix.app.ui.navigateFrom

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
        accountEntry = { changed ->
            com.helix.app.ui.AccountAccessEntry(
                com.helix.app.ui.AccountEntryPresentation.MODEL_PICKER,
                application.account,
                onRefreshProviders = container.providerService::refresh,
                onChanged = changed,
            )
        },
        voiceInput = { dictation, actions ->
            com.helix.app.ui.OfflineAsrGate(
                application.account,
                application.speechSettings,
                application.offlineAsr,
                actions.onDismiss,
                actions.onError,
            ) {
                com.helix.app.ui.InlineVoiceInput(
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
                        com.helix.app.voice.VoiceCapture(
                            context,
                            scope,
                            application.speechSettings.asrFactory(application.account) {
                                com.helix.app.voice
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
        onSessionSettings = { navController.navigateFrom(sourceEntry, CONVERSATION_SETTINGS_ROUTE) },
        projects = container.projects,
        projectParent = remember(container, application) { ProjectParentDirectory(application, container) },
        onOpenProject = { id ->
            navController.navigateFrom(sourceEntry, projectRoute(id))
        },
        onOpenWorkingDirectory = { path ->
            navController.navigateFrom(
                sourceEntry,
                com.helix.app.ui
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
