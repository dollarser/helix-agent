package com.hilex.app.deviceaccess

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.hilex.app.tool.PermissionRecovery
import com.hilex.app.tool.PermissionRequestStatus
import com.hilex.app.ui.PermissionFlow
import com.hilex.app.ui.permissionGranted
import com.hilex.app.ui.unsupportedPermission
import com.hilex.tools.deviceaccess.DeviceAccess
import com.hilex.tools.deviceaccess.ShizukuGrant
import com.hilex.tools.deviceaccess.ShizukuPermissionActivity
import com.hilex.tools.deviceaccess.readShizukuGrant

/** Host system permissions only; independent of plugin registration and configuration. */
internal object DeviceAccessModule {
    const val AVAILABLE: Boolean = true

    fun permissionFlow(
        context: Context,
        name: String,
        requireAccessibilityConnection: Boolean = true,
    ): PermissionFlow =
        when (name) {
            "accessibility" -> {
                val services = accessibilityComponents(context)
                if (services.isEmpty()) {
                    unsupportedPermission
                } else {
                    accessibilityPermissionFlow(
                        enabled = services.all { DeviceAccess.accessibilityEnabled(context, it) },
                        connected = { services.all { DeviceAccess.accessibilityConnected(context, it) } },
                        requireConnection = requireAccessibilityConnection,
                    ) {
                        DeviceAccess.accessibilitySettingsIntent(services.singleOrNull()).apply {
                            removeFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }
                }
            }

            "shizuku" -> {
                shizukuPermissionFlow(readShizukuGrant()) { Intent(context, ShizukuPermissionActivity::class.java) }
            }

            else -> {
                unsupportedPermission
            }
        }

    internal fun accessibilityPermissionFlow(
        enabled: Boolean,
        connected: () -> Boolean,
        requireConnection: Boolean,
        settings: () -> Intent,
    ): PermissionFlow =
        when {
            !enabled -> PermissionFlow.SettingsPage(settings(), recovery = PermissionRecovery.DISABLED)
            !requireConnection || connected() -> permissionGranted
            else -> PermissionFlow.SettingsPage(settings(), recovery = PermissionRecovery.DISCONNECTED)
        }

    internal fun shizukuPermissionFlow(
        grant: ShizukuGrant,
        requestIntent: () -> Intent,
    ): PermissionFlow =
        when (grant) {
            ShizukuGrant.NO_BINDER -> {
                unavailable(PermissionRecovery.NO_BINDER)
            }

            ShizukuGrant.OLD_SERVICE -> {
                unavailable(PermissionRecovery.OLD_SERVICE)
            }

            ShizukuGrant.BINDER_CHANGED -> {
                unavailable(PermissionRecovery.BINDER_CHANGED)
            }

            ShizukuGrant.UNREADABLE -> {
                unavailable(PermissionRecovery.UNREADABLE)
            }

            ShizukuGrant.GRANTED -> {
                permissionGranted
            }

            ShizukuGrant.DENIED -> {
                PermissionFlow.SettingsPage(
                    requestIntent(),
                    observePermission = ShizukuPermissionActivity.Companion::observe,
                )
            }
        }

    private fun unavailable(recovery: PermissionRecovery) =
        PermissionFlow.NoLaunch(PermissionRequestStatus.UNAVAILABLE, recovery)

    @Composable
    @Suppress("FunctionName")
    fun Permissions() {
        val context = LocalContext.current
        AccessibilityAuthorization(context)
        ShizukuAuthorization(context)
        RootAuthorization(context)
    }
}
