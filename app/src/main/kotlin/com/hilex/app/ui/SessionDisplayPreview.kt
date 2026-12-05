package com.hilex.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import com.hilex.app.R
import com.hilex.app.automation.CrossAppPreviewHost
import com.hilex.app.diagnostics.BackgroundDisplayDiagnostics
import com.hilex.feature.conversation.presentation.DisplayExecutionState
import com.hilex.feature.conversation.presentation.DisplayExecutionUi

internal fun List<DisplayExecutionUi>.activePreviewFor(sessionId: String?): DisplayExecutionUi? =
    filter { it.sessionId == sessionId && it.state == DisplayExecutionState.ACTIVE }.maxByOrNull { it.generation }

@Composable
@Suppress("FunctionName")
internal fun SessionDisplayPreview(
    sessionId: String?,
    displays: List<DisplayExecutionUi>,
) {
    val display = displays.activePreviewFor(sessionId) ?: return
    key(display.sessionId, display.turnId, display.generation) { PinnablePreview(display) }
}

@Composable
@Suppress("FunctionName")
private fun PinnablePreview(display: DisplayExecutionUi) {
    val context = LocalContext.current
    var floating by remember { mutableStateOf(false) }
    var requestPermission by remember { mutableStateOf(false) }
    val failed = { Toast.makeText(context, R.string.background_preview_float_failed, Toast.LENGTH_SHORT).show() }

    fun open() {
        floating = CrossAppPreviewHost.open(context, display) { floating = false }
        if (!floating) failed()
    }
    val settings =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (CrossAppPreviewHost.available(context)) open()
        }
    DisposableEffect(Unit) {
        BackgroundDisplayDiagnostics.record(display.generation, "preview.host_attached")
        android.util.Log.i("HelixDisplay", "generation=${display.generation} preview=host_attached")
        onDispose {
            BackgroundDisplayDiagnostics.record(display.generation, "preview.host_detached")
            android.util.Log.i(
                "HelixDisplay",
                "generation=${display.generation} preview=host_detached floating=$floating",
            )
            if (floating) CrossAppPreviewHost.close()
        }
    }
    if (!floating) {
        BackgroundDisplayPreview(
            display,
            onFloat =
                if (CrossAppPreviewHost.supported) {
                    { if (CrossAppPreviewHost.available(context)) open() else requestPermission = true }
                } else {
                    null
                },
        )
    }
    if (requestPermission) {
        AlertDialog(
            onDismissRequest = { requestPermission = false },
            text = { Text(stringResource(R.string.background_preview_float_permission)) },
            confirmButton = {
                TextButton(onClick = {
                    requestPermission = false
                    try {
                        settings.launch(
                            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri()),
                        )
                    } catch (_: ActivityNotFoundException) {
                        failed()
                    } catch (_: SecurityException) {
                        failed()
                    }
                }) { Text(stringResource(R.string.permissions_system_settings)) }
            },
            dismissButton = {
                TextButton(onClick = { requestPermission = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}
