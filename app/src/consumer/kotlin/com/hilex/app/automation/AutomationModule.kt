@file:Suppress("FunctionName", "UnusedParameter", "FunctionOnlyReturningConstant")

package com.hilex.app.automation

import android.content.Context
import androidx.compose.runtime.Composable
import com.hilex.core.policy.UserScope
import com.hilex.extensions.plugin.PluginRegistry

internal object AutomationModule {
    fun backgroundApplicationName(value: com.hilex.feature.conversation.presentation.DisplayExecutionUi): String? = null

    fun backgroundPreview(
        value: com.hilex.feature.conversation.presentation.DisplayExecutionUi,
        width: Int,
    ): android.graphics.Bitmap? = null

    fun isConfigurationResetRequired(error: Exception): Boolean = false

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
    ) = Unit

    fun capabilityState() = com.hilex.core.policy.GrantState.UNAVAILABLE

    fun workflowScope(session: String): UserScope? = null

    fun workflowFile(call: com.hilex.tools.framework.ExecutableToolCall): com.hilex.tools.framework.ToolExecutorResult =
        com.hilex.tools.framework.ToolExecutorResult
            .Failed("WORKFLOW_TARGET_NOT_AUTHORIZED", sideEffectFree = true)

    fun scopeFor(
        toolName: String?,
        conversationId: String?,
    ): UserScope? = null

    @Composable
    fun Settings(
        onPermissions: () -> Unit,
        onBack: () -> Unit = {},
        onSaved: () -> Unit = {},
    ) = Unit
}
