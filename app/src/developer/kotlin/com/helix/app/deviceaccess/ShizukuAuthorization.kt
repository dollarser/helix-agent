package com.helix.app.deviceaccess

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.helix.app.R
import com.helix.tools.deviceaccess.ShizukuGrant
import com.helix.tools.deviceaccess.ShizukuPermissionActivity
import com.helix.tools.deviceaccess.readShizukuGrant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun readShizukuGrantState(): ShizukuGrantState =
    when (readShizukuGrant()) {
        ShizukuGrant.GRANTED -> ShizukuGrantState.GRANTED
        ShizukuGrant.DENIED -> ShizukuGrantState.REQUIRED
        else -> ShizukuGrantState.UNAVAILABLE
    }

@Composable
@Suppress("FunctionName")
internal fun ShizukuAuthorization(context: Context) {
    var state by remember { mutableStateOf(ShizukuGrantState.CHECKING) }
    com.helix.app.ui.ForegroundRefresh(context) {
        state = withContext(Dispatchers.IO) { readShizukuGrantState() }
    }
    ShizukuPermissionCard(context, state)
}

@Composable
@Suppress("FunctionName")
internal fun ShizukuPermissionCard(
    context: Context,
    state: ShizukuGrantState,
) {
    var failed by remember(state) { mutableStateOf(false) }
    Column(Modifier.testTag("permission-shizuku")) {
        com.helix.app.ui.SystemPermissionCard(
            title = stringResource(R.string.device_access_shizuku_title),
            description =
                stringResource(
                    if (state == ShizukuGrantState.UNAVAILABLE) {
                        R.string.shizuku_check_manager
                    } else {
                        R.string.device_access_shizuku_help
                    },
                ),
            status = stringResource(state.status),
            tag = "permission-shizuku-manage",
            actionLabel = stringResource(state.action),
            enabled = state != ShizukuGrantState.CHECKING,
        ) {
            try {
                val intent =
                    if (state == ShizukuGrantState.REQUIRED) {
                        Intent(context, ShizukuPermissionActivity::class.java)
                    } else {
                        requireNotNull(context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api"))
                    }
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                failed = false
            } catch (_: RuntimeException) {
                failed = true
            }
        }
        if (failed) Text(stringResource(R.string.permissions_settings_unavailable))
    }
}
