package com.hilex.app.automation

import android.content.Context
import androidx.compose.runtime.Composable
import com.hilex.app.agent.WorkflowReviewTarget
import com.hilex.app.diagnostics.BackgroundDisplayDiagnostics
import com.hilex.core.model.AgentMode
import com.hilex.core.policy.UserScope
import com.hilex.extensions.mobileuse.MobileUsePlugin
import com.hilex.extensions.mobileuse.MobileWorkflowFiles
import com.hilex.extensions.mobileuse.automation.AutomationActionStatus
import com.hilex.extensions.mobileuse.automation.AutomationDisplayLifecycle
import com.hilex.extensions.mobileuse.automation.AutomationPrivilegedBackend
import com.hilex.extensions.mobileuse.automation.backend.ShizukuAutomationBackend
import com.hilex.extensions.mobileuse.config.MobileUseGrantStore
import com.hilex.extensions.plugin.PluginRegistry
import com.hilex.feature.conversation.presentation.DisplayExecutionIssue
import com.hilex.tools.android.LaunchResult
import com.hilex.tools.android.NavigationReceipt
import com.hilex.tools.android.RoutedNavigation
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Flavor-local adapter for plugin configuration and device grants; conversation selection lives in the catalog. */
@Suppress("TooManyFunctions") // One flavor-local Mobile Use composition/configuration adapter.
internal object AutomationModule {
    @Volatile internal var computerAdbBackend: AutomationPrivilegedBackend? = null

    fun isConfigurationResetRequired(error: Exception): Boolean =
        error is com.hilex.extensions.mobileuse.config.MobileUseConfigurationUnreadable

    private var appContext: Context? = null

    @Volatile private var runtime: MobileUsePlugin? = null

    fun observeBackgroundConversations(application: com.hilex.app.HelixApplication) {
        application.registerActivityLifecycleCallbacks(BackgroundConversationLifecycle(application) { runtime })
    }

    @Volatile private var workflowSelection: ((String) -> String?)? = null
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
        workflowSelection = { session ->
            if (plugins.ready(MobileUsePlugin.PLUGIN_ID)) selectionId(session) else null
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

    object Navigation {
        fun scope(session: String): UserScope? = settingsStore?.navigationScope(session)

        @Suppress("ReturnCount") // Refuse a changed session scope or unavailable handler before dispatch.
        fun route(
            call: com.hilex.tools.framework.ExecutableToolCall,
            intent: android.content.Intent,
        ): RoutedNavigation? {
            val scope = call.sessionId?.let(::scope)
            if (scope == null && call.authorizationScopeRef == null) return null
            if (scope == null || scope.toScopeRef() != call.authorizationScopeRef) {
                return RoutedNavigation(LaunchResult.ERROR, reason = "MOBILE_USE_SCOPE_CHANGED")
            }
            val context = checkNotNull(appContext)
            val pm = context.packageManager
            val handler = intent.resolveActivity(pm) ?: return RoutedNavigation(LaunchResult.NO_HANDLER)
            if (!isCallable(context, intent, handler)) {
                return RoutedNavigation(
                    LaunchResult.ERROR,
                    reason = "Handler unavailable within scope; ask the user to open it.",
                )
            }
            var receipt = NavigationReceipt(handlerPackage = handler.packageName)
            val result =
                checkNotNull(runtime).permissionCenter.openExternal(call, intent, handler) { actual ->
                    receipt =
                        NavigationReceipt(actual.requestedDisplayId, actual.observedDisplayId, handler.packageName)
                }
            return if (result.status == AutomationActionStatus.SUCCEEDED) {
                val reason =
                    when {
                        receipt.handoff -> "Android opened the handler on the main display. Ask the user to take over."
                        receipt.observedDisplayId == null -> "Placement unknown. Observe before continuing."
                        else -> "Handler observed on the requested display. Verify the page before continuing."
                    }
                RoutedNavigation(LaunchResult.LAUNCHED, receipt, reason)
            } else {
                RoutedNavigation(
                    LaunchResult.ERROR,
                    reason = result.status.name,
                    requiresReview =
                        result.status == AutomationActionStatus.ACTION_OUTCOME_UNKNOWN,
                )
            }
        }

        private fun isCallable(
            context: Context,
            intent: android.content.Intent,
            handler: android.content.ComponentName,
        ): Boolean {
            val candidates =
                context.packageManager.queryIntentActivities(
                    intent,
                    android.content.pm.PackageManager.MATCH_DEFAULT_ONLY,
                )
            val activity =
                candidates
                    .firstOrNull {
                        it.activityInfo.packageName == handler.packageName && it.activityInfo.name == handler.className
                    }?.activityInfo ?: return false
            return activity.exported && activity.permission?.let {
                context.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED
            } != false
        }
    }

    fun workflowSelectionId(session: String): String? = workflowSelection?.invoke(session)

    fun workflowFile(call: com.hilex.tools.framework.ExecutableToolCall): com.hilex.tools.framework.ToolExecutorResult =
        appContext?.let { MobileWorkflowFiles(it.noBackupFilesDir, ::workflowSelectionId).execute(call) }
            ?: ToolExecutorResult.Failed("WORKFLOW_TARGET_NOT_AUTHORIZED", sideEffectFree = true)

    object ScreenSchema {
        fun project(
            sessionId: String,
            mode: AgentMode,
            schema: com.hilex.core.model.ModelToolSchema,
        ): com.hilex.core.model.ModelToolSchema {
            if (schema.name.value != "mobile_screen" ||
                schema.bindingRef?.owner != WorkflowReviewTarget.owner
            ) {
                return schema
            }
            val permitsImages = mode in setOf(AgentMode.ACT, AgentMode.GOAL)
            val views = runtime?.screenViews(sessionId).orEmpty().filter { it != "image" || permitsImages }
            val original = Json.parseToJsonElement(schema.inputSchemaJson).jsonObject
            val props = original.getValue("properties").jsonObject
            val view =
                props.getValue("view").jsonObject.filterKeys { it != "default" || "tree" in views } +
                    ("enum" to JsonArray(views.map(::JsonPrimitive)))
            val fields = props.filterKeys { it != "limit" || "tree" in views } + ("view" to JsonObject(view))
            val input = (original + ("properties" to JsonObject(fields))).toMutableMap()
            if ("tree" !in views) input["required"] = JsonArray(listOf(JsonPrimitive("view")))
            val usage =
                if ("image" in views) {
                    " For one screenshot use mobile_screen({\"view\":\"image\"}); use only attached pixels."
                } else {
                    ""
                }
            return schema.copy(
                description =
                    "Available views: ${views.joinToString().ifEmpty { "none" }}. " +
                        "Tree returns fresh node refs; summary reports window and capabilities.$usage",
                inputSchemaJson = JsonObject(input).toString(),
            )
        }
    }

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
