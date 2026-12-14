package com.hilex.app.ui

import android.Manifest.permission
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.net.toUri
import com.hilex.app.deviceaccess.DeviceAccessModule
import com.hilex.app.reminder.ReminderPlatform
import com.hilex.app.tool.PermissionRecovery
import com.hilex.app.tool.PermissionRequestStatus
import com.hilex.tools.android.HelixNotificationListenerService

internal sealed interface PermissionFlow {
    val recovery: PermissionRecovery?
        get() = null

    data class Runtime(
        val names: List<String>,
    ) : PermissionFlow

    data class SettingsPage(
        val intent: Intent,
        val fallback: Intent? = null,
        val observePermission: ((Intent, () -> Unit) -> (() -> Unit))? = null,
        override val recovery: PermissionRecovery? = null,
    ) : PermissionFlow {
        fun launch(start: (Intent) -> Unit): PermissionRequestStatus {
            val status = submitPermissionRequest { start(intent) }
            return if (status == PermissionRequestStatus.UNAVAILABLE && fallback != null) {
                submitPermissionRequest { start(fallback) }
            } else {
                status
            }
        }
    }

    data class NoLaunch(
        val status: PermissionRequestStatus,
        override val recovery: PermissionRecovery? = null,
    ) : PermissionFlow
}

internal val unsupportedPermission = PermissionFlow.NoLaunch(PermissionRequestStatus.UNSUPPORTED)
internal val permissionGranted = PermissionFlow.NoLaunch(PermissionRequestStatus.GRANTED)

/** Resolve on the tool worker against the installed APK and live platform facts, not a product label. */
internal class SystemPermissionRequest(
    private val context: Context,
) {
    private val pm = context.packageManager
    private val declared =
        pm
            .getPackageInfo(
                context.packageName,
                PackageManager.GET_PERMISSIONS,
            ).requestedPermissions
            .orEmpty()
            .toSet()
    private val packageUri = "package:${context.packageName}".toUri()

    fun resolve(name: String): PermissionFlow =
        when (name) {
            "accessibility", "shizuku" -> {
                DeviceAccessModule.permissionFlow(context, name)
            }

            "notifications", permission.POST_NOTIFICATIONS -> {
                notifications()
            }

            "notificationListener" -> {
                listener()
            }

            "calendar" -> {
                runtime(permission.WRITE_CALENDAR)
            }

            "overlay", permission.SYSTEM_ALERT_WINDOW -> {
                special(permission.SYSTEM_ALERT_WINDOW) {
                    settingsUnless(
                        Settings.canDrawOverlays(context),
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri),
                    )
                }
            }

            "allFiles" -> {
                sharedStoragePermissionFlow(context, declared)
            }

            permission.MANAGE_EXTERNAL_STORAGE -> {
                if (Build.VERSION.SDK_INT >= 30) {
                    sharedStoragePermissionFlow(context, declared)
                } else {
                    unsupportedPermission
                }
            }

            "batteryOptimization" -> {
                special(permission.FOREGROUND_SERVICE) {
                    val exempt =
                        context
                            .getSystemService(
                                PowerManager::class.java,
                            ).isIgnoringBatteryOptimizations(context.packageName)
                    settingsUnless(exempt, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }

            "exactAlarm", permission.SCHEDULE_EXACT_ALARM -> {
                exactAlarm()
            }

            else -> {
                runtime(name)
            }
        }

    private fun exactAlarm(): PermissionFlow =
        if (Build.VERSION.SDK_INT >= 31) {
            special(permission.SCHEDULE_EXACT_ALARM) {
                settingsUnless(
                    ReminderPlatform(context).exactAllowed(),
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri),
                )
            }
        } else {
            unsupportedPermission
        }

    private fun listener(): PermissionFlow {
        val component = ComponentName(context, HelixNotificationListenerService::class.java)
        val granted =
            context
                .getSystemService(
                    NotificationManager::class.java,
                ).isNotificationListenerAccessGranted(component)
        return settingsUnless(granted, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    private fun notifications(): PermissionFlow =
        when {
            Build.VERSION.SDK_INT >= 33 && permission.POST_NOTIFICATIONS !in declared -> {
                unsupportedPermission
            }

            Build.VERSION.SDK_INT >= 33 && !granted(permission.POST_NOTIFICATIONS) -> {
                runtime(permission.POST_NOTIFICATIONS)
            }

            else -> {
                settingsUnless(
                    context.getSystemService(NotificationManager::class.java).areNotificationsEnabled(),
                    Intent(
                        Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                    ).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            }
        }

    private inline fun special(
        name: String,
        flow: () -> PermissionFlow,
    ): PermissionFlow = if (name in declared) flow() else unsupportedPermission

    private fun granted(name: String): Boolean = context.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED

    private fun runtime(name: String): PermissionFlow {
        if (!requestableRuntimeName(name, declared, Build.VERSION.SDK_INT)) return unsupportedPermission
        val level =
            try {
                pm.getPermissionInfo(name, 0).protectionLevel and PermissionInfo.PROTECTION_MASK_BASE
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
        return when {
            level != PermissionInfo.PROTECTION_DANGEROUS -> unsupportedPermission
            granted(name) -> permissionGranted
            else -> PermissionFlow.Runtime(listOf(name))
        }
    }
}

internal fun requestableRuntimeName(
    name: String,
    declared: Set<String>,
    sdk: Int,
): Boolean =
    name.startsWith("android.permission.") && name in declared &&
        !(sdk > 29 && name in setOf(permission.READ_EXTERNAL_STORAGE, permission.WRITE_EXTERNAL_STORAGE))

internal fun settingsUnless(
    granted: Boolean,
    intent: Intent,
): PermissionFlow = if (granted) permissionGranted else PermissionFlow.SettingsPage(intent)
