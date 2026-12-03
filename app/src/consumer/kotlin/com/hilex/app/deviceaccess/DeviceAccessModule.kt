package com.hilex.app.deviceaccess

import androidx.compose.runtime.Composable

internal object DeviceAccessModule {
    const val AVAILABLE: Boolean = false

    @Suppress("UnusedParameter")
    fun permissionFlow(
        context: android.content.Context,
        name: String,
        requireAccessibilityConnection: Boolean = true,
    ): com.hilex.app.ui.PermissionFlow = com.hilex.app.ui.unsupportedPermission

    @Composable
    @Suppress("FunctionName")
    fun Permissions() = Unit
}
