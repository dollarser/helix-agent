package com.hilex.app.terminal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.feature.conversation.R as ConversationR
import com.hilex.ui.shared.R as SharedR

@OptIn(ExperimentalLayoutApi::class)
@Composable
@Suppress("FunctionName")
internal fun ManualTerminalScreen(
    model: ManualTerminalViewModel,
    directory: String?,
    onBack: () -> Unit,
    onRuntimeSettings: () -> Unit = {},
) {
    val state by model.state.collectAsState()
    LaunchedEffect(state.connection) { state.connection?.let { model.observe(it) } }
    var keyboard by remember(state.connection) { mutableStateOf(false) }
    var licenses by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    var info by remember(state.activeSessionId) { mutableStateOf(false) }
    val recovery = remember { TerminalRecoveryUi() }
    val imeVisible = WindowInsets.isImeVisible
    ObserveTerminalIme(imeVisible) { keyboard = false }
    Surface {
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding()
                .testTag("manual-terminal-screen"),
        ) {
            TerminalTopBar(
                state = state,
                model = model,
                directory = directory,
                onBack = onBack,
                onInfo = {
                    keyboard = false
                    info = true
                },
                onHelp = {
                    keyboard = false
                    help = true
                },
                keyboardVisible = imeVisible || keyboard,
                onToggleKeyboard = { keyboard = !(imeVisible || keyboard) },
                onRuntimeSettings = onRuntimeSettings,
                onClose = { recovery.closingId = state.activeSessionId },
            )
            TerminalBody(state, directory, model, keyboard) { keyboard = true }
        }
    }
    recovery.Dialogs(model)
    if (state.capacityRejected) TerminalCapacityNotice(model::dismissCapacityNotice)
    if (info) TerminalInfo(state.session, directory) { info = false }
    if (help) {
        TerminalHelp(
            onDismiss = { help = false },
            onLicenses = {
                help = false
                licenses = true
            },
        )
    }
    if (licenses) TerminalLicenses { licenses = false }
}

@Composable
@Suppress("FunctionName")
private fun ColumnScope.TerminalBody(
    state: TerminalPageState,
    directory: String?,
    model: ManualTerminalViewModel,
    keyboard: Boolean,
    onTerminalTap: () -> Unit,
) {
    TerminalStatusBanners(state.errorMessage, !state.isWriter && state.connection != null)
    if (state.failed) Text(stringResource(R.string.terminal_failed), Modifier.testTag("terminal-error"))
    val connection = state.connection
    if (connection != null) {
        ManualTerminalViewport(
            connection,
            keyboard && state.isWriter,
            Modifier.weight(1f),
            onEnded = { model.refresh() },
            displayRevision = state.displayRevision,
            onTerminalTap = onTerminalTap,
        )
    } else {
        TerminalEmptyState(state, directory, model)
    }
}

@Composable
@Suppress("FunctionName")
private fun ColumnScope.TerminalEmptyState(
    state: TerminalPageState,
    directory: String?,
    model: ManualTerminalViewModel,
) {
    Column(
        Modifier
            .weight(1f)
            .fillMaxWidth()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (state.busy) {
            androidx.compose.material3.CircularProgressIndicator(Modifier.testTag("terminal-opening"))
        } else if (!state.failed && state.errorMessage == null) {
            TerminalEmptyMessage(state)
        }
        if (state.hasSession) {
            TextButton(onClick = { model.start(directory) }, enabled = !state.busy) {
                Text(
                    stringResource(
                        if (state.failed ||
                            state.errorMessage != null
                        ) {
                            R.string.terminal_retry_open
                        } else {
                            R.string.terminal_new_tab
                        },
                    ),
                )
            }
        }
        if (!state.hasSession) {
            TextButton(
                onClick = { model.start(directory) },
                enabled = !state.busy,
                modifier = Modifier.testTag("terminal-start"),
            ) {
                Text(
                    stringResource(
                        if (state.failed ||
                            state.errorMessage != null
                        ) {
                            R.string.terminal_retry_open
                        } else {
                            R.string.terminal_start
                        },
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        } else if (state.session?.canConnect == true) {
            TextButton(
                onClick = { model.reconnect() },
                enabled = !state.busy,
                modifier = Modifier.testTag("terminal-connect"),
            ) { Text(stringResource(R.string.terminal_connect)) }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun TerminalEmptyMessage(state: TerminalPageState) {
    val message =
        when {
            state.session?.phase == "UNKNOWN" -> R.string.terminal_runtime_unknown
            state.hasSession -> R.string.terminal_detached
            else -> R.string.terminal_initial_help
        }
    Text(
        stringResource(message),
        modifier = Modifier.testTag("terminal-empty-message"),
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
@Suppress("FunctionName")
private fun TerminalStatusBanners(
    errorMessage: String?,
    isObserver: Boolean,
) {
    if (errorMessage != null) {
        val message =
            when (errorMessage) {
                "CAPACITY_FULL" -> {
                    stringResource(R.string.terminal_capacity_full)
                }

                com.hilex.runtime.proot.ipc.TerminalWorkspaceUnavailable.OUTCOME -> {
                    stringResource(R.string.workspace_local_backend_unavailable)
                }

                "CLOSE_UNCONFIRMED" -> {
                    stringResource(R.string.terminal_close_unconfirmed)
                }

                "OLD_CONNECTION_UNCONFIRMED" -> {
                    stringResource(R.string.terminal_old_connection_failed)
                }

                "SHELL_START_FAILED" -> {
                    stringResource(R.string.terminal_shell_failed)
                }

                "SHELL_START_TIMEOUT" -> {
                    stringResource(R.string.terminal_shell_timeout)
                }

                "OLD_STATE_INCOMPATIBLE" -> {
                    stringResource(R.string.old_state_reopen)
                }

                "ENVIRONMENT_BUSY" -> {
                    stringResource(R.string.terminal_environment_busy)
                }

                "ENVIRONMENT_UPDATE_REQUIRED" -> {
                    stringResource(R.string.terminal_environment_update)
                }

                "ENVIRONMENT_DAMAGED", "ENVIRONMENT_RESET_REQUIRED", "ENVIRONMENT_RECOVERY_AVAILABLE" -> {
                    stringResource(R.string.terminal_environment_repair)
                }

                else -> {
                    stringResource(R.string.terminal_environment_prepare_failed)
                }
            }
        Text(
            text = message,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("terminal-capacity-error").padding(horizontal = 8.dp),
        )
    }
    if (isObserver) {
        Text(
            text = stringResource(R.string.terminal_observer_mode),
            color = MaterialTheme.colorScheme.tertiary,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.testTag("terminal-observer-banner").padding(horizontal = 8.dp),
        )
    }
}

@Composable
@Suppress("FunctionName")
private fun TerminalLicenses(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val text =
        remember {
            listOf(
                "NOTICE.txt",
                "Apache-2.0.txt",
                "libvterm-MIT.txt",
                "Inconsolata-NOTICE.txt",
                "Inconsolata-OFL.txt",
            ).joinToString("\n\n") { name ->
                context.assets
                    .open("terminal-licenses/$name")
                    .bufferedReader()
                    .use { it.readText() }
            }
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.terminal_licenses)) },
        text = {
            androidx.compose.foundation.text.selection.SelectionContainer {
                Column(Modifier.verticalScroll(rememberScrollState())) { Text(text) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(ConversationR.string.files_close)) } },
    )
}

@Composable
@Suppress("FunctionName")
private fun TerminalRecoveryConfirmation(
    title: Int,
    body: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(body)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(title)) } },
    )
}

private class TerminalRecoveryUi {
    var closingId by mutableStateOf<String?>(null)

    @Composable
    @Suppress("FunctionName")
    fun Dialogs(model: ManualTerminalViewModel) {
        closingId?.let { sessionId ->
            TerminalRecoveryConfirmation(
                R.string.terminal_stop_close,
                R.string.terminal_stop_close_body,
                onDismiss = { closingId = null },
                onConfirm = {
                    closingId = null
                    model.closeSession(sessionId)
                },
            )
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun ObserveTerminalIme(
    imeVisible: Boolean,
    onHidden: () -> Unit,
) {
    var imeWasVisible by remember { mutableStateOf(false) }
    LaunchedEffect(imeVisible) {
        if (imeVisible) {
            imeWasVisible = true
        } else if (imeWasVisible) {
            onHidden()
            imeWasVisible = false
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun TerminalCapacityNotice(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.terminal_capacity_full)) },
        confirmButton = {
            TextButton(onDismiss, Modifier.testTag("terminal-capacity-dismiss")) {
                Text(stringResource(SharedR.string.chat_details_close))
            }
        },
        modifier = Modifier.testTag("terminal-capacity-notice"),
    )
}
