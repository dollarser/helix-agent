package com.helix.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.helix.app.R
import com.helix.app.tool.DevicePermissionTool
import com.helix.app.tool.PermissionRequestStatus
import com.helix.tools.framework.ExecutableToolCall
import com.helix.tools.framework.ToolExecutorResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.Instant

/** Main-thread only. Removing the host drops its reference; requests never wait for the next resume. */
internal class PermissionRequestHost {
    private var launch: ((PermissionFlow) -> PermissionRequestStatus)? = null

    fun attach(handler: (PermissionFlow) -> PermissionRequestStatus): () -> Unit {
        launch = handler
        return { if (launch === handler) launch = null }
    }

    fun dispatch(
        flow: PermissionFlow,
        call: ExecutableToolCall,
    ): ToolExecutorResult {
        DevicePermissionTool.stopBeforeLaunch(call)?.let { return it }
        val status =
            (flow as? PermissionFlow.NoLaunch)?.status ?: launch?.invoke(flow) ?: PermissionRequestStatus.BACKGROUND
        return DevicePermissionTool.result(status, flow.recovery)
    }
}

private val foregroundHost = PermissionRequestHost()

internal fun requestSystemPermission(
    context: Context,
    name: String,
    call: ExecutableToolCall,
): ToolExecutorResult {
    val flow =
        try {
            SystemPermissionRequest(context).resolve(name)
        } catch (_: SecurityException) {
            return DevicePermissionTool.result(PermissionRequestStatus.UNAVAILABLE)
        }
    // Only bridge the actual launch to the main thread. No queued effect survives this call/deadline.
    return runBlocking {
        withTimeoutOrNull(Duration.between(Instant.now(), call.deadline).toMillis()) {
            withContext(Dispatchers.Main.immediate) { foregroundHost.dispatch(flow, call) }
        } ?: ToolExecutorResult.TimedOut
    }
}

@Composable
@Suppress("FunctionName")
internal fun ForegroundPermissionRequests() {
    val activity = requireNotNull(LocalActivity.current)
    var inProgress by rememberSaveable { mutableStateOf(false) }
    var runtimeNames by rememberSaveable { mutableStateOf(emptyArray<String>()) }
    var recovery by rememberSaveable { mutableStateOf<String?>(null) }

    fun notGranted(name: String) = activity.checkSelfPermission(name) != PackageManager.PERMISSION_GRANTED

    fun finishRequest() {
        // Android can return immediately without showing a dialog. The result code is not a grant.
        recovery = runtimeNames.firstOrNull(::notGranted)
        runtimeNames = emptyArray()
        inProgress = false
    }
    val runtime =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { finishRequest() }
    val settings =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { finishRequest() }

    fun launch(flow: PermissionFlow): PermissionRequestStatus {
        if (inProgress) return PermissionRequestStatus.BUSY
        inProgress = true
        val previousRecovery = recovery
        recovery = null
        val status =
            when (flow) {
                is PermissionFlow.Runtime -> {
                    submitPermissionRequest {
                        runtimeNames = flow.names.toTypedArray()
                        runtime.launch(runtimeNames)
                    }
                }

                is PermissionFlow.SettingsPage -> {
                    flow.launch { settings.launch(it) }
                }

                is PermissionFlow.NoLaunch -> {
                    error("Not a launchable permission request")
                }
            }
        if (status != PermissionRequestStatus.REQUESTED) {
            recovery = previousRecovery
            runtimeNames = emptyArray()
            inProgress = false
        }
        return status
    }
    LifecycleResumeEffect(runtime, settings) {
        // Resume can precede the Activity result; only the registered callback ends a request.
        recovery = recovery?.takeIf(::notGranted)
        val detach = foregroundHost.attach(::launch)
        onPauseOrDispose { detach() }
    }
    recovery?.let { name ->
        PermissionRecoveryDialog(activity, name, onDismiss = { recovery = null }) {
            if (!notGranted(name)) {
                recovery = null
            } else if (!inProgress && recovery == name) {
                runtimeNames = arrayOf(name)
                val intent =
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${activity.packageName}".toUri())
                if (launch(PermissionFlow.SettingsPage(intent)) == PermissionRequestStatus.UNAVAILABLE) {
                    Toast.makeText(activity, R.string.permissions_settings_unavailable, Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}

internal inline fun submitPermissionRequest(submit: () -> Unit): PermissionRequestStatus =
    try {
        submit()
        PermissionRequestStatus.REQUESTED
    } catch (_: ActivityNotFoundException) {
        PermissionRequestStatus.UNAVAILABLE
    } catch (_: SecurityException) {
        PermissionRequestStatus.UNAVAILABLE
    }

@Composable
@Suppress("FunctionName")
private fun PermissionRecoveryDialog(
    context: Context,
    name: String,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val pm = context.packageManager
    val label =
        try {
            pm.getPermissionInfo(name, 0).loadLabel(pm).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            name
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(label) },
        text = { Text(stringResource(R.string.permissions_not_granted)) },
        confirmButton = {
            TextButton(onClick = onOpenSettings, modifier = Modifier.testTag("permissionRecoveryOpenSettings")) {
                Text(stringResource(R.string.permissions_open_app_settings))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("permissionRecoveryDismiss")) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}
