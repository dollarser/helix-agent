package com.hilex.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.hilex.app.R
import com.hilex.app.connector.MOBILE_USE_PLUGIN_ID
import com.hilex.app.connector.MobileUseSessionState
import com.hilex.app.plugin.PluginService
import com.hilex.app.plugin.PluginSetupReason
import kotlinx.coroutines.launch
import com.hilex.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName", "LongParameterList", "LongMethod")
internal fun MobileUseSessionDialog(
    service: PluginService,
    sessionId: String,
    requestId: String,
    isCurrent: () -> Boolean,
    onPermissions: () -> Unit,
    onConfigure: () -> Unit,
    onDismiss: () -> Unit,
    selectOnReturn: Boolean = false,
    onReturnConsumed: () -> Unit = {},
) {
    val state =
        remember(requestId) {
            MobileUseSessionState(
                { service.sessionRows(sessionId, MOBILE_USE_PLUGIN_ID).singleOrNull() },
                { enabled -> service.selectFromUser(sessionId, MOBILE_USE_PLUGIN_ID, enabled) },
                isCurrent,
            )
        }
    var revision by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { revision++ }
    if (selectOnReturn) {
        LaunchedEffect(state) {
            state.returnedFromConfiguration()
            if (isCurrent()) {
                onReturnConsumed()
                if (state.active) onDismiss()
            }
        }
    } else {
        LaunchedEffect(state, revision) { state.refresh() }
    }
    val reason = state.setupReason ?: state.row?.setupReason
    val unavailable = !state.loading && !state.failed && state.row?.available != true
    val scope = rememberCoroutineScope()
    val callbacks = MobileUseDialogCallbacks(onPermissions, onConfigure, onDismiss)
    val confirm = { confirmMobileUseDialog(state, reason, unavailable, scope, callbacks, isCurrent) }
    MobileUseSessionPrompt(state, isCurrent, confirm, onDismiss)
}

@Composable
@Suppress("FunctionName")
internal fun MobileUseSessionPrompt(
    state: MobileUseSessionState,
    isCurrent: () -> Boolean,
    confirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    // Resolve local readiness before opening the modal; a placeholder dialog only
    // flashes and resizes before there is an actual decision the user can make.
    if (state.loading || !isCurrent()) return
    if (!state.failed && state.row == null) return
    val reason = state.setupReason ?: state.row?.setupReason
    val unavailable = !state.failed && state.row?.available != true
    AlertDialog(
        onDismissRequest = { if (!state.busy) onDismiss() },
        title = { Text(stringResource(R.string.mobile_use_session_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(
                        mobileUseDialogMessage(state, reason, unavailable),
                    ),
                )
            }
        },
        confirmButton = {
            TextButton(
                confirm,
                enabled = !state.loading && !state.busy && isCurrent(),
                modifier = Modifier.testTag("mobile-use-dialog-confirm"),
            ) {
                Text(
                    stringResource(
                        mobileUseDialogConfirmLabel(state, reason, unavailable),
                    ),
                )
            }
        },
        dismissButton = {
            if (!state.active && !unavailable) {
                TextButton(
                    { if (!state.busy) onDismiss() },
                    enabled = !state.busy,
                ) { Text(stringResource(SharedR.string.common_cancel)) }
            }
        },
        modifier = Modifier.testTag("mobile-use-dialog"),
    )
}

private fun mobileUseDialogMessage(
    state: MobileUseSessionState,
    reason: PluginSetupReason?,
    unavailable: Boolean,
): Int =
    when {
        state.failed -> R.string.connector_session_failed
        unavailable -> R.string.plugin_setup_unsupported
        state.active -> R.string.mobile_use_session_enabled
        reason == PluginSetupReason.MOBILE_BACKEND -> R.string.plugin_setup_mobile_backend
        reason == PluginSetupReason.MOBILE_CONFIGURATION -> R.string.mobile_use_configuration_error
        else -> R.string.mobile_use_session_hint
    }

private fun mobileUseDialogConfirmLabel(
    state: MobileUseSessionState,
    reason: PluginSetupReason?,
    unavailable: Boolean,
): Int =
    when {
        state.active || unavailable -> SharedR.string.chat_details_close
        state.failed -> SharedR.string.chat_retry
        reason == PluginSetupReason.MOBILE_BACKEND -> R.string.mobile_use_go_authorize
        reason == PluginSetupReason.MOBILE_CONFIGURATION -> R.string.plugin_setup_continue
        else -> R.string.mobile_use_session_enable
    }

private data class MobileUseDialogCallbacks(
    val permissions: () -> Unit,
    val configure: () -> Unit,
    val dismiss: () -> Unit,
)

private fun confirmMobileUseDialog(
    state: MobileUseSessionState,
    reason: PluginSetupReason?,
    unavailable: Boolean,
    scope: kotlinx.coroutines.CoroutineScope,
    callbacks: MobileUseDialogCallbacks,
    isCurrent: () -> Boolean,
) {
    when {
        state.active || unavailable -> {
            callbacks.dismiss()
        }

        state.failed -> {
            scope.launch { state.refresh() }
        }

        reason == PluginSetupReason.MOBILE_BACKEND -> {
            callbacks.permissions()
        }

        reason == PluginSetupReason.MOBILE_CONFIGURATION -> {
            callbacks.configure()
        }

        else -> {
            scope.launch {
                state.choose(true)
                if (state.active && isCurrent()) callbacks.dismiss()
            }
        }
    }
}
