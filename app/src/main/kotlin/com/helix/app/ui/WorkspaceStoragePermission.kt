package com.helix.app.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import com.helix.app.R
import com.helix.app.tool.PermissionRequestStatus

@RequiresApi(30)
internal fun allFilesPermissionFlow(
    packageName: String,
    granted: Boolean,
): PermissionFlow = if (granted) permissionGranted else allFilesSettingsPage(packageName)

@RequiresApi(30)
internal fun allFilesSettingsPage(packageName: String): PermissionFlow.SettingsPage =
    PermissionFlow.SettingsPage(
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:$packageName".toUri()),
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
    )

/** User action only. No automatic request/grant when entering or resuming the directory picker. */
@Composable
@Suppress("FunctionName")
internal fun rememberWorkspaceStoragePermission(onReturn: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { onReturn() }
    val legacy = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onReturn() }
    return {
        if (Build.VERSION.SDK_INT >= 30) {
            val flow = allFilesPermissionFlow(context.packageName, Environment.isExternalStorageManager())
            if (flow is PermissionFlow.SettingsPage) {
                val status = flow.launch { settings.launch(it) }
                if (status == PermissionRequestStatus.UNAVAILABLE) {
                    Toast.makeText(context, R.string.permissions_settings_unavailable, Toast.LENGTH_LONG).show()
                    onReturn()
                }
            } else {
                onReturn()
            }
        } else {
            legacy.launch(
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
            )
        }
    }
}
