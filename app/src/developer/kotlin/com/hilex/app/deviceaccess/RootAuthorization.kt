package com.hilex.app.deviceaccess

import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.hilex.app.R
import com.hilex.tools.deviceaccess.DeviceAccess
import com.hilex.tools.root.HelixRootService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
@Suppress("FunctionName")
internal fun RootAuthorization(context: Context) {
    val consumer = "helix-system-authorization"
    val access =
        remember(context) {
            DeviceAccess.configure(context, consumer, HelixRootService::class.java)
            requireNotNull(DeviceAccess.root(consumer))
        }
    var presentation by remember { mutableStateOf(rootGrantPresentation(access.status(), access.cachedAppGrant)) }
    var failed by remember { mutableStateOf(false) }
    var connectRequested by remember { mutableStateOf(false) }
    LaunchedEffect(access, connectRequested) {
        while (true) {
            presentation =
                withContext(Dispatchers.IO) { rootGrantPresentation(access.status(), access.cachedAppGrant) }
            if (connectRequested && access.status().grant != com.hilex.tools.root.RootGrantState.REQUESTING) {
                connectRequested = false
                if (access.status().grant == com.hilex.tools.root.RootGrantState.GRANTED) {
                    try {
                        DeviceAccess.connectEnabledRootConsumers()
                    } catch (_: IllegalStateException) {
                        failed = true
                    }
                } else {
                    failed = true
                }
            }
            delay(750)
        }
    }
    com.hilex.app.ui.SystemPermissionCard(
        title = stringResource(R.string.device_access_root_title),
        description = stringResource(R.string.device_access_root_help),
        status = stringResource(presentation.label),
        tag = "permission-root-authorize",
        actionLabel =
            stringResource(
                if (presentation.reuseGrant) {
                    R.string.device_access_root_reconnect
                } else {
                    R.string.device_access_root_authorize
                },
            ),
        enabled = presentation.canRequest && !connectRequested,
    ) {
        try {
            if (presentation.reuseGrant) {
                DeviceAccess.connectEnabledRootConsumers()
            } else {
                DeviceAccess.requestRootFromUser(consumer)
                connectRequested = true
            }
            failed = false
        } catch (_: RuntimeException) {
            failed = true
        }
    }
    if (failed) Text(stringResource(R.string.device_access_root_failed))
}
