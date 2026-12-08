package com.hilex.app.automation

import android.content.Context
import androidx.compose.runtime.Composable
import com.hilex.app.diagnostics.BackgroundDisplayDiagnostics
import com.hilex.core.policy.UserScope
import com.hilex.extensions.mobileuse.MobileUsePlugin
import com.hilex.extensions.mobileuse.MobileWorkflowAccess
import com.hilex.extensions.mobileuse.MobileWorkflowFiles
import com.hilex.extensions.mobileuse.automation.AutomationDisplayLifecycle
import com.hilex.extensions.mobileuse.automation.AutomationPrivilegedBackend
import com.hilex.extensions.mobileuse.automation.backend.ShizukuAutomationBackend
import com.hilex.extensions.mobileuse.config.MobileUseGrantStore
import com.hilex.extensions.plugin.PluginRegistry
import com.hilex.feature.conversation.presentation.DisplayExecutionIssue
import com.hilex.tools.framework.ToolExecutorResult

/** Flavor-local adapter for plugin configuration and device grants; conversation selection lives in the catalog. */
@Suppress("TooManyFunctions") // One flavor-local Mobile Use composition/configuration adapter.
internal object AutomationModule {
    @Volatile internal var computerAdbBackend: AutomationPrivilegedBackend? = null

    fun isConfigurationResetRequired(error: Exception): Boolean =
        error is com.hilex.extensions.mobileuse.config.MobileUseConfigurationUnreadable

    private var appContext: Context? = null
    private var runtime: MobileUsePlugin? = null

    @Volatile private var workflowAccess: MobileWorkflowAccess? = null
    private var settingsStore: MobileUseGrantStore? = null

    private fun permissionCenter(context: Context) =
        com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter(
            context.applicationContext,
            ShizukuAutomationBackend(context.applicationContext),
            com.hilex.extensions.mobileuse.automation.backend.RootAutomationBackend {
                com.hilex.tools.deviceaccess.DeviceAccess
                    .root("mobile-use")
            },
            recordDisplayDiagnostic = BackgroundDisplayDiagnostics::record,
            adb = { computerAdbBackend },
        )

    fun backgroundApplicationName(value: com.hilex.feature.conversation.presentation.DisplayExecutionUi): String? {
        val context = appContext
        val name = value.lastObservedPackage
        return if (context == null || name == null) {
            null
        } else {
            try {
                val info = context.packageManager.getApplicationInfo(name, 0)
                context.packageManager
                    .getApplicationLabel(info)
                    .toString()
                    .take(120)
            } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                null
            }
        }
    }

    fun backgroundPreview(
        value: com.hilex.feature.conversation.presentation.DisplayExecutionUi,
        width: Int,
    ): android.graphics.Bitmap? =
        runtime?.permissionCenter?.backgroundPreview(value.sessionId, value.turnId, value.generation, width)

    fun overlayWindowOwner(context: Context): Context? =
        if (android.provider.Settings.canDrawOverlays(context)) {
            context.applicationContext
        } else {
            runtime?.permissionCenter?.accessibilityOverlayContext()
        }

    fun backgroundUnavailableReason(): Int? =
        when {
            android.os.Build.VERSION.SDK_INT < 31 -> com.hilex.app.R.string.mobile_use_background_unsupported
            runtime?.permissionCenter?.backgroundBackendReady() == true -> null
            else -> com.hilex.app.R.string.mobile_use_shell_unavailable
        }

    private fun backgroundDefault(): Boolean =
        android.os.Build.VERSION.SDK_INT >= 31 &&
            com.hilex.tools.deviceaccess.DeviceAccess
                .shizukuReady() &&
            com.hilex.tools.deviceaccess.DeviceAccess
                .shizukuGranted()

    private fun createGrants(
        read: (String) -> List<String>,
        write: (String, List<String>) -> Unit,
        selection: (String) -> String?,
    ) = MobileUseGrantStore(read, write, selection, defaultBackground = ::backgroundDefault)

    @Synchronized
    @Suppress("LongParameterList") // composition root injects storage, selection, images and task services
    fun register(
        context: Context,
        plugins: PluginRegistry,
        images: com.hilex.tools.framework.ToolImagePublication,
        readConfiguration: (String) -> List<String>,
        writeConfiguration: (String, List<String>) -> Unit,
        selectionId: (String) -> String?,
        conversationExists: (String) -> Boolean,
        callActive: (String, String) -> Boolean = { _, _ -> false },
        displayPresentation: (com.hilex.feature.conversation.presentation.DisplayExecutionUi) -> Unit = {},
        taskHost: com.hilex.extensions.plugin.PluginTaskHost? = null,
    ) {
        com.hilex.tools.deviceaccess.DeviceAccess
            .configure(
                context,
                "mobile-use",
                com.hilex.extensions.mobileuse.automation.backend.RootAutomationService::class.java,
                enabled = { plugins.hasPublishedTools(MobileUsePlugin.PLUGIN_ID) },
            )
        val grants = createGrants(readConfiguration, writeConfiguration, selectionId)
        val plugin =
            runtime
                ?: MobileUsePlugin(
                    context.applicationContext,
                    images,
                    permissionCenter(context),
                    taskHost,
                    callActive = callActive,
                    overlayLocales = {
                        val store = com.hilex.app.language.AppLanguageStore
                        store.localeListFor(store.stored(context)).unwrap() as android.os.LocaleList
                    },
                    overlayContext = { overlayWindowOwner(context) },
                ) {
                    plugins.hasPublishedTools(MobileUsePlugin.PLUGIN_ID)
                }.also { runtime = it }
        if (plugins.find(MobileUsePlugin.PLUGIN_ID) == null) plugins.register(plugin)
        plugin.permissionCenter.displayPresentation = { event ->
            if (event.lifecycle != AutomationDisplayLifecycle.ACTIVE &&
                event.lifecycle != AutomationDisplayLifecycle.CREATING
            ) {
                android.util.Log.i("HelixDisplay", "generation=${event.generation} display=${event.lifecycle}")
            }
            displayPresentation(
                com.hilex.feature.conversation.presentation.DisplayExecutionUi(
                    event.sessionId,
                    event.turnId,
                    com.hilex.feature.conversation.presentation.DisplayExecutionState
                        .valueOf(event.lifecycle.name),
                    event.lastObservedPackage,
                    event.generation,
                    event.issue?.let { DisplayExecutionIssue.valueOf(it.name) },
                ),
            )
        }
        plugin.permissionCenter.configureConversations(grants, conversationExists, plugin::isAvailable)
        workflowAccess =
            MobileWorkflowAccess({ plugins.ready(MobileUsePlugin.PLUGIN_ID) }) { session ->
                plugin.permissionCenter.conversationGrant(session)?.scope
            }
        if (plugins.find(com.hilex.extensions.chatreply.ChatReplyPlugin.PLUGIN_ID) == null) {
            plugins.register(
                com.hilex.extensions.chatreply
                    .ChatReplyPlugin(context.applicationContext),
            )
        }
        appContext = context.applicationContext
        settingsStore = grants
    }

    fun capabilityState(): com.hilex.core.policy.GrantState =
        if (runtime?.isAvailable() == true) {
            com.hilex.core.policy.GrantState.GRANTED
        } else {
            com.hilex.core.policy.GrantState.UNAVAILABLE
        }

    fun workflowScope(session: String) = workflowAccess?.scope(session)

    fun workflowFile(call: com.hilex.tools.framework.ExecutableToolCall): com.hilex.tools.framework.ToolExecutorResult =
        appContext?.let { MobileWorkflowFiles(it.noBackupFilesDir, ::workflowScope).execute(call) }
            ?: ToolExecutorResult.Failed("WORKFLOW_TARGET_NOT_AUTHORIZED", sideEffectFree = true)

    fun scopeFor(
        toolName: String?,
        conversationId: String?,
    ): UserScope? = runtime?.scopeFor(toolName, conversationId)

    @Composable
    @Suppress("FunctionName")
    fun Settings(
        onBack: () -> Unit = {},
        onSaved: () -> Unit = {},
    ) {
        val context = appContext ?: return
        val store = settingsStore ?: return
        MobileUseSettings(context, store, onBack = onBack, onSaved = onSaved)
    }
}
